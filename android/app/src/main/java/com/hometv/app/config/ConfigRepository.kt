package com.hometv.app.config

import com.hometv.app.model.RemoteConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class ConfigSource {
    CACHE,
    NETWORK,
}

sealed interface ConfigState {
    data object Loading : ConfigState

    data class Ready(
        val config: RemoteConfig,
        val source: ConfigSource,
    ) : ConfigState

    data class FirstInstallFailed(
        val safeCode: String,
        val nextRetryAtMs: Long? = null,
    ) : ConfigState
}

enum class RefreshTrigger {
    COLD_START,
    BACKGROUND,
    MANUAL,
    PLAYBACK_ERROR,
}

sealed interface RefreshResult {
    data class Updated(val revision: Int) : RefreshResult
    data object NotModified : RefreshResult
    data class Rejected(val safeReason: String) : RefreshResult
    data class Failed(val safeReason: String) : RefreshResult
}

/**
 * 远端配置仓库边界（票据 01 冻结契约，票据 05 在此接口上无缝增强双版本持久化缓存与定时重试）。
 */
interface ConfigRepository {
    val configState: StateFlow<ConfigState>

    suspend fun initialize()

    suspend fun refreshNow(trigger: RefreshTrigger = RefreshTrigger.MANUAL): RefreshResult

    suspend fun rollbackToPrevious(): Boolean
}

/**
 * 票据 01 最小在线配置仓库实现：
 * - 冷启动拉取公开静态 JSON，无需登录、激活或管理 API；
 * - 校验失败或网络错误时不覆盖已就绪的有效配置；
 * - 保留内存内上一有效版本以兼容 rollbackToPrevious() 契约（磁盘双版本由票据 05 增强）。
 */
class OnlineConfigRepository(
    private val endpointProvider: ConfigEndpointProvider,
    private val fetcher: RemoteConfigFetcher,
) : ConfigRepository {

    private val mutex = Mutex()
    private val _configState = MutableStateFlow<ConfigState>(ConfigState.Loading)
    override val configState: StateFlow<ConfigState> = _configState.asStateFlow()

    private var currentConfig: RemoteConfig? = null
    private var previousConfig: RemoteConfig? = null
    private var lastEtag: String? = null

    override suspend fun initialize() {
        refreshNow(RefreshTrigger.COLD_START)
    }

    override suspend fun refreshNow(trigger: RefreshTrigger): RefreshResult = mutex.withLock {
        if (currentConfig == null) {
            _configState.value = ConfigState.Loading
        }
        val url = endpointProvider.getConfigUrl()
        when (val result = fetcher.fetch(url = url, etag = if (currentConfig != null) lastEtag else null)) {
            is FetchResult.Success -> {
                val previous = currentConfig
                if (previous != null && previous.revision != result.config.revision) {
                    previousConfig = previous
                }
                currentConfig = result.config
                lastEtag = result.etag
                _configState.value = ConfigState.Ready(
                    config = result.config,
                    source = ConfigSource.NETWORK,
                )
                RefreshResult.Updated(result.config.revision)
            }

            FetchResult.NotModified -> {
                if (currentConfig != null) {
                    RefreshResult.NotModified
                } else {
                    _configState.value = ConfigState.FirstInstallFailed(safeCode = "UNEXPECTED_304")
                    RefreshResult.Failed("UNEXPECTED_304")
                }
            }

            is FetchResult.Failure -> {
                if (currentConfig == null) {
                    _configState.value = ConfigState.FirstInstallFailed(safeCode = result.safeCode)
                }
                if (result.reason == ConfigFailureReason.INVALID_CONFIG ||
                    result.reason == ConfigFailureReason.INVALID_JSON
                ) {
                    RefreshResult.Rejected(result.safeCode)
                } else {
                    RefreshResult.Failed(result.safeCode)
                }
            }
        }
    }

    override suspend fun rollbackToPrevious(): Boolean = mutex.withLock {
        val fallback = previousConfig ?: return@withLock false
        currentConfig = fallback
        previousConfig = null
        _configState.value = ConfigState.Ready(
            config = fallback,
            source = ConfigSource.CACHE,
        )
        true
    }
}
