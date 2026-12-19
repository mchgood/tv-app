package com.hometv.app.model

/**
 * 可选节目单展示信息（供票据 08 换台信息栏与 P5 节目单功能复用）。
 */
data class ProgramGuideInfo(
    val currentProgram: String? = null,
    val currentStartTime: String? = null,
    val currentEndTime: String? = null,
    val progressPercent: Int? = null,
    val nextProgram: String? = null,
    val nextStartTime: String? = null,
)
