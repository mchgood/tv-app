package com.hometv.app.update

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Button
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.hometv.app.BuildConfig
import com.hometv.app.R
import com.hometv.app.ui.OverlayLayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** 只有家人主动进入菜单或设置时才检查。离开后即使网络返回也不能启动安装器。 */
class UpdateController(
    private val host: AppCompatActivity,
    private val service: UpdateService,
    private val badge: (Boolean) -> Unit,
) {
    private val button = host.findViewById<Button>(R.id.settingsUpdate)
    private var surface = Surface.LIVE
    private var job: Job? = null
    private var dialog: AlertDialog? = null
    private var available: Release? = null

    init {
        button.setOnClickListener {
            if (job?.isActive != true) available?.let { offer(it) } ?: checkLatest()
        }
    }

    fun leave() {
        surface = Surface.LIVE
        job?.cancel()
        dialog?.dismiss()
        dialog = null
        available = null
        badge(false)
    }

    fun render(layer: OverlayLayer) {
        val next = when (layer) {
            OverlayLayer.MAIN_MENU -> Surface.MENU
            OverlayLayer.SETTINGS -> Surface.SETTINGS
            else -> Surface.LIVE
        }
        if (next == surface) return
        leave()
        surface = next
        if (next != Surface.LIVE) checkLatest()
    }

    private fun checkLatest() {
        button.text = "正在检查应用更新…"
        job = host.lifecycleScope.launch {
            val release = withContext(Dispatchers.IO) { service.latest() }
            val prompt = release?.prompt(BuildConfig.VERSION_CODE, surface)
            if (release == null || prompt == Prompt.NONE) {
                button.text = if (release == null) "暂无更新信息 · 重试" else "已是最新版本 · 重新检查"
                return@launch
            }
            available = release
            button.text = "更新至 ${release.versionName} · 查看说明"
            if (surface == Surface.MENU) badge(true)
            if (prompt == Prompt.REQUIRED) offer(release)
        }
    }

    private fun offer(release: Release) {
        val required = release.prompt(BuildConfig.VERSION_CODE, surface) == Prompt.REQUIRED
        dialog = AlertDialog.Builder(host)
            .setTitle((if (required) "必须更新" else "应用更新") + " · " + release.versionName)
            .setMessage(release.notes + "\n\n请按系统提示允许安装。授权后返回，再次选择更新。")
            .setCancelable(!required)
            .setNegativeButton(if (required) "退出家视" else "稍后") { _, _ ->
                if (required) host.finish()
            }
            .setPositiveButton("立即更新") { _, _ -> install(release, required) }
            .show()
    }

    private fun install(release: Release, required: Boolean) {
        dialog = AlertDialog.Builder(host)
            .setMessage("正在下载并校验安装包…")
            .setCancelable(!required)
            .setOnCancelListener { job?.cancel() }
            .setNegativeButton(if (required) "退出家视" else "取消") { _, _ ->
                job?.cancel()
                if (required) host.finish()
            }
            .show()
        job = host.lifecycleScope.launch {
            try {
                val file = withContext(Dispatchers.IO) {
                    val dir = File(host.cacheDir, "updates").apply { mkdirs() }
                    // 不复用已授权给系统安装器的文件名。
                    dir.listFiles()?.filter { it.lastModified() < System.currentTimeMillis() - 86400000L }
                        ?.forEach { it.delete() }
                    val apk = File.createTempFile("update", ".apk", dir)
                    try {
                        service.download(release, apk)
                        release.verify(host.packageManager, host.packageName, apk)
                        apk
                    } catch (e: Exception) {
                        apk.delete()
                        throw e
                    }
                }
                dialog?.dismiss()
                if (Build.VERSION.SDK_INT >= 26 && !host.packageManager.canRequestPackageInstalls()) {
                    file.delete()
                    host.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${host.packageName}")))
                } else {
                    val uri = FileProvider.getUriForFile(host, "${host.packageName}.updates", file)
                    host.startActivity(Intent(Intent.ACTION_VIEW)
                        .setDataAndType(uri, "application/vnd.android.package-archive")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ensureActive()
                dialog?.dismiss()
                dialog = AlertDialog.Builder(host)
                    .setMessage("无法下载、验证或打开安装包，请联系维护者。")
                    .setPositiveButton("返回", null).show()
            }
        }
    }
}
