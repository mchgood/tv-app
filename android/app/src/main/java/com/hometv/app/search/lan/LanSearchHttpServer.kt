package com.hometv.app.search.lan

import java.io.BufferedInputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal data class LanAddressCandidate(
    val name: String, val address: String, val isUp: Boolean, val isLoopback: Boolean, val isVirtual: Boolean,
)

internal fun interface LanAddressProvider { fun address(): String? }

internal object LanAddressResolver : LanAddressProvider {
    override fun address(): String? = selectBestIpv4(
        NetworkInterface.getNetworkInterfaces().toList().flatMap { nic ->
            nic.inetAddresses.toList().filterIsInstance<Inet4Address>().map { ip ->
                LanAddressCandidate(nic.name, ip.hostAddress ?: "", nic.isUp, nic.isLoopback, nic.isVirtual)
            }
        },
    )

    fun selectBestIpv4(candidates: List<LanAddressCandidate>): String? = candidates.asSequence()
        .filter { it.isUp && !it.isLoopback && !it.isVirtual }
        .filter { it.name.startsWith("wlan") || it.name.startsWith("eth") || it.name.startsWith("en") }
        .filter { Regex("[0-9]{1,3}(\\.[0-9]{1,3}){3}").matches(it.address) }
        .filter { runCatching { InetAddress.getByName(it.address).isSiteLocalAddress }.getOrDefault(false) }
        .minByOrNull { if (it.name.startsWith("wlan")) 0 else 1 }?.address
}

internal sealed interface LanSearchStartResult {
    class Started(val port: Int, val session: PhoneSearchSession, val url: String) : LanSearchStartResult
    class LanUnavailable(val message: String = "局域网不可用，请使用遥控器搜索") : LanSearchStartResult
    class BindFailed(val message: String = "手机输入暂不可用，请使用遥控器搜索") : LanSearchStartResult
}

/** 每次扫码独立创建；只监听选定的本机私网地址，关闭时同时撤销会话和所有连接。 */
internal class LanSearchHttpServer(
    private val sessionManager: PhoneSearchSessionManager,
    private val onKeywordSubmitted: (String) -> Unit,
    private val bindHost: String? = null,
    private val addressProvider: LanAddressProvider = LanAddressResolver,
    private val port: Int = 0,
    private val maxBodyBytes: Int = 2048,
) {
    @Volatile private var listener: ServerSocket? = null
    private var stopped = false
    private val connections = mutableSetOf<Socket>()
    private val workers = ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS, ArrayBlockingQueue(4))
    val isRunning get() = listener != null

    fun start(): LanSearchStartResult {
        val host = runCatching { addressProvider.address() }.getOrNull()
            ?: return LanSearchStartResult.LanUnavailable()
        val socket = try { ServerSocket() } catch (_: Exception) { return LanSearchStartResult.BindFailed() }
        try {
            socket.bind(InetSocketAddress(bindHost ?: host, port), 6)
            synchronized(this) {
                check(!stopped && listener == null)
                val session = sessionManager.openSession()
                listener = socket
                thread(name = "HomeTV-phone-search", isDaemon = true) { acceptClients(socket) }
                return LanSearchStartResult.Started(socket.localPort, session, "http://$host:${socket.localPort}/search/${session.id}")
            }
        } catch (_: Exception) {
            runCatching { socket.close() }
            return LanSearchStartResult.BindFailed()
        }
    }

    @Synchronized fun stop() {
        stopped = true
        sessionManager.closeSession()
        runCatching { listener?.close() }
        listener = null
        connections.forEach { runCatching { it.close() } }
        connections.clear()
        workers.shutdownNow()
    }

    private fun acceptClients(socket: ServerSocket) {
        try {
            while (!socket.isClosed) {
                val client = socket.accept()
                synchronized(this) {
                    if (stopped || connections.size >= 6) {
                        client.close()
                    } else {
                        connections.add(client)
                        workers.execute {
                            try {
                                client.use { handle(it) }
                            } catch (_: Exception) {
                                // 手机取消或发送不完整的请求时，仅关闭该连接。
                            } finally {
                                synchronized(this) { connections.remove(client) }
                            }
                        }
                    }
                }
            }
        } catch (_: java.io.IOException) {
            // 退出页面关闭监听套接字也会唤醒 accept。
        } finally {
            stop()
        }
    }

    private fun handle(client: Socket) {
        client.soTimeout = 3000
        val input = BufferedInputStream(client.getInputStream())
        var remaining = 8192
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        fun line(): String {
            val text = StringBuilder()
            while (remaining-- > 0 && System.nanoTime() < deadline) {
                val c = input.read()
                require(c >= 0)
                if (c == 10) return text.toString().removeSuffix("\r")
                text.append(c.toChar())
            }
            error("请求头超过限制")
        }
        fun reply(code: Int, text: String = "") {
            val bytes = text.toByteArray()
            val reason = when (code) {
                200 -> "OK"
                204 -> "No Content"
                410 -> "Gone"
                else -> "Rejected"
            }
            val headers = "HTTP/1.1 $code $reason\r\nConnection: close\r\nCache-Control: no-store\r\n" +
                "Referrer-Policy: no-referrer\r\nX-Content-Type-Options: nosniff\r\n" +
                "Content-Security-Policy: default-src 'none'; form-action 'self'; frame-ancestors 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; connect-src 'self'\r\n" +
                "Content-Type: text/html; charset=utf-8\r\nContent-Length: ${bytes.size}\r\n\r\n"
            client.getOutputStream().apply { write(headers.toByteArray()); write(bytes); flush() }
        }
        val request = line().split(' ')
        if (request.size != 3) return reply(400)
        val (method, path) = request
        val headers = mutableMapOf<String, String>()
        while (true) {
            val header = line()
            if (header.isEmpty()) break
            val key = header.substringBefore(':').trim().lowercase()
            if (':' !in header || headers.put(key, header.substringAfter(':').trim()) != null) return reply(400)
        }
        val id = Regex("/search/([0-9a-f]{32})").matchEntire(path)?.groupValues?.get(1) ?: return reply(404)
        val authority = "${client.localAddress.hostAddress}:${client.localPort}"
        if (headers["host"] != authority || headers["origin"]?.let { it != "http://$authority" } == true) return reply(403)
        if (sessionManager.checkSession(id) !is SessionCheckResult.Active) return reply(410, "二维码已过期，请在电视上重新扫码")
        if (method == "GET") return reply(200, phonePage(path))
        if (method != "POST") return reply(405)
        if ("transfer-encoding" in headers) return reply(400)
        val size = headers["content-length"]?.toIntOrNull() ?: return reply(400)
        if (size > maxBodyBytes) return reply(413)
        if (size <= 0) return reply(400)
        val bytes = ByteArray(size)
        var offset = 0
        while (offset < size) {
            if (System.nanoTime() >= deadline) return reply(408)
            val n = input.read(bytes, offset, size - offset)
            if (n < 0) return reply(400)
            offset += n
        }
        val keyword = runCatching {
            val body = String(bytes, Charsets.UTF_8)
            when (headers["content-type"]?.substringBefore(';')?.trim()?.lowercase()) {
                "application/json" -> {
                    val value = (Json.parseToJsonElement(body) as? JsonObject)?.get("keyword") as? JsonPrimitive
                    value?.takeIf { it.isString }?.content
                }
                "application/x-www-form-urlencoded" -> body.split('&').singleOrNull { it.startsWith("keyword=") }
                    ?.let { URLDecoder.decode(it.substringAfter('='), "UTF-8") }
                else -> return reply(415)
            }
        }.getOrNull()
        when (val result = sessionManager.submitKeyword(id, keyword)) {
            is KeywordSubmissionResult.Accepted -> {
                onKeywordSubmitted(result.keyword)
                reply(204)
            }
            is KeywordSubmissionResult.InvalidKeyword -> reply(400, result.reason)
            KeywordSubmissionResult.SessionGone -> reply(410, "二维码已过期")
        }
    }

    private fun phonePage(path: String) = """<!doctype html><html lang="zh-CN"><meta charset="utf-8">
        <meta name="viewport" content="width=device-width,initial-scale=1"><title>家视 · 手机扫码搜索</title>
        <style>body{font:18px system-ui;background:#0b111c;color:white;max-width:28em;margin:10% auto;padding:20px}input,button{box-sizing:border-box;width:100%;font:inherit;padding:14px;margin:8px 0;border-radius:10px;border:0}button{background:#1166dc;color:white}</style>
        <h2>手机扫码搜索</h2><form method="post" action="$path" autocomplete="off">
        <label>片名或拼音首字母<input name="keyword" required maxlength="64" autofocus></label>
        <button>发送到电视</button></form><p role="status">请保持电视搜索页打开。</p>
        <script>const form=document.querySelector('form'),statusText=document.querySelector('p');
        form.onsubmit=async e=>{e.preventDefault();try{const r=await fetch(form.action,{method:'POST',body:new URLSearchParams(new FormData(form))});
        statusText.textContent=r.ok?'已发送，请看电视':r.status===410?'二维码已过期，请重新扫码':'请检查输入或重新扫码';}
        catch{statusText.textContent='连接失败，请检查同一局域网并重新扫码。'}}</script></html>""".trimIndent()
}
