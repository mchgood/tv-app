package com.hometv.app.movie

import android.os.Build
import okhttp3.OkHttpClient
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/** Android 6 / 7.0 的部分系统缺少 ISRG Root X1，仅为点播补充公开根证书。 */
internal object VodNetwork {
    val playback by lazy {
        val builder = OkHttpClient.Builder()
        if (Build.VERSION.SDK_INT in 23..24) {
            try {
                val manager = legacyTrustManager()
                val tls = SSLContext.getInstance("TLS")
                tls.init(null, arrayOf(manager), null)
                builder.sslSocketFactory(tls.socketFactory, manager)
            } catch (_: Exception) {
                // 证书资源或旧系统提供者异常时沿用系统信任策略。
            }
        }
        builder.build()
    }
    val catalog by lazy {
        playback.newBuilder().callTimeout(8, TimeUnit.SECONDS).followRedirects(false).build()
    }

    private fun manager(store: KeyStore?): X509TrustManager =
        TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).run {
            init(store)
            trustManagers.filterIsInstance<X509TrustManager>().single()
        }

    internal fun legacyTrustManager(): X509TrustManager {
        val root = requireNotNull(javaClass.getResourceAsStream("/hometv-isrg-root-x1.pem")).use {
            CertificateFactory.getInstance("X.509").generateCertificate(it)
        }
        val original = manager(null)
        if (original.acceptedIssuers.contains(root)) return original
        val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            original.acceptedIssuers.forEachIndexed { i, cert -> setCertificateEntry("system-$i", cert) }
            setCertificateEntry("isrg-root-x1", root)
        }
        return manager(store)
    }
}
