package com.hometv.app.update

import kotlinx.serialization.Serializable

enum class Surface { LIVE, MENU, SETTINGS }
enum class Prompt { NONE, OPTIONAL, REQUIRED }

@Serializable
data class Release(
    val versionCode: Int,
    val versionName: String,
    val notes: String,
    val sha256: String,
    val size: Long,
    val mode: String = "recommended",
) {
    init {
        require(versionCode > 0 && versionName.isNotBlank() && notes.isNotBlank())
        require(mode in setOf("silent", "recommended", "required"))
        require(size in 1..104857600L && sha256.matches(Regex("[a-f0-9]{64}")))
    }

    fun prompt(installed: Int, surface: Surface): Prompt = when {
        installed >= versionCode || surface == Surface.LIVE -> Prompt.NONE
        mode == "silent" && surface != Surface.SETTINGS -> Prompt.NONE
        mode == "required" -> Prompt.REQUIRED
        else -> Prompt.OPTIONAL
    }
}
