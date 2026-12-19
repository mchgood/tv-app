package com.hometv.app.config

import com.hometv.app.BuildConfig

/**
 * 远端公开配置入口提供器。
 * 默认返回 BuildConfig.DEFAULT_CONFIG_URL（无害占位地址），支持测试与显式覆盖。
 */
interface ConfigEndpointProvider {
    fun getConfigUrl(): String
}

class DefaultConfigEndpointProvider(
    private val defaultUrl: String = BuildConfig.DEFAULT_CONFIG_URL,
    private val overrideUrl: String? = null,
) : ConfigEndpointProvider {

    override fun getConfigUrl(): String {
        val candidate = overrideUrl?.trim().orEmpty()
        return candidate.ifEmpty { defaultUrl }
    }
}
