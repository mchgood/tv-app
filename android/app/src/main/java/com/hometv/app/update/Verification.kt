package com.hometv.app.update

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

data class Identity(val name: String, val version: Long, val signers: Set<String>)

fun Release.accepts(bytes: InputStream, installed: Identity, candidate: Identity): Boolean {
    if (candidate.name != installed.name || candidate.version != versionCode.toLong() ||
        candidate.version <= installed.version || installed.signers.isEmpty() ||
        candidate.signers != installed.signers
    ) return false
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(65536)
    var count = 0L
    while (true) {
        val n = bytes.read(buffer)
        if (n < 0) break
        count += n
        if (count > size) return false
        digest.update(buffer, 0, n)
    }
    return count == size && digest.digest().joinToString("") { "%02x".format(it) } == sha256
}

@Suppress("DEPRECATION")
fun Release.verify(pm: PackageManager, packageName: String, file: File) {
    val modern = Build.VERSION.SDK_INT >= 28
    val flags = if (modern) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
    fun PackageInfo.identity(): Identity {
        val certs = if (modern) signingInfo?.apkContentsSigners else signatures
        val code = if (modern) longVersionCode else versionCode.toLong()
        return Identity(this.packageName, code, certs.orEmpty().map { it.toCharsString() }.toSet())
    }
    val current = pm.getPackageInfo(packageName, flags).identity()
    val candidate = requireNotNull(pm.getPackageArchiveInfo(file.path, flags)).identity()
    require(file.inputStream().use { accepts(it, current, candidate) })
}
