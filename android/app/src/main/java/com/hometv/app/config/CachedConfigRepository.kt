package com.hometv.app.config

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 具备双版本原子持久化缓存、冷启动先播后静默刷新、首装定时自动重试与故障回退能力的远端配置仓库（票据 05）。
 *
 * 行为约定：
 * 1. 有本机有效缓存冷启动：立即发出缓存（ConfigSource.CACHE）供播放，同时在后台携带 If-None-Match 静默刷新；
 * 2. current 缓存损坏但 previous 有效：自动恢复 previous 为有效配置先播，再后台刷新；
 * 3. 首装无缓存拉取失败：进入 FirstInstallFailed 并按可配置间隔定时自动重试，网络恢复后自动发出有效配置；
 * 4. 后台刷新超时、断网、HTTP 错误或校验不通过：严格拒绝覆盖当前有效配置；
 * 5. 新配置校验通过：原子切换为新 current，原 current 保存为 previous，支持 rollbackToPrevious() 回退。
 */
class CachedConfigRepository(
    private val endpointProvider: ConfigEndpointProvider,
    private val fetcher: RemoteConfigFetcher,
    private val cacheStore: ConfigCacheStore,
    private val backgroundScope: CoroutineScope,
    private val validator: RemoteConfigValidator = RemoteConfigValidator(),
    private val firstInstallRetryIntervalMs: Long = DEFAULT_FIRST_INSTALL_RETRY_INTERVAL_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) : ConfigRepository {

    init {
        require(firstInstallRetryIntervalMs > 0L) {
            "首装重试间隔必须大于 0"
        }
    }

    private val stateMutex = Mutex()
    private val refreshMutex = Mutex()

    private val _configState = MutableStateFlow<ConfigState>(ConfigState.Loading)
    override val configState: StateFlow<ConfigState> = _configState.asStateFlow()

    private var currentRecord: CachedConfigRecord? = null
    private var autoRetryJob: Job? = null

    override suspend fun initialize() {
        val cached = stateMutex.withLock {
            val existing = currentRecord
            if (existing != null) {
                existing
            } else {
                val snapshot = cacheStore.readSnapshot()
                val usable = snapshot.current ?: if (snapshot.previous != null) {
                    cacheStore.rollbackToPrevious() ?: snapshot.previous
                } else {
                    null
                }
                if (usable != null) {
                    currentRecord = usable
                    cancelAutoRetryLocked()
                    _configState.value = ConfigState.Ready(
                        config = usable.config,
                        source = ConfigSource.CACHE,
                        refreshedAtMs = usable.updatedAtMs,
                    )
                }
                usable
            }
        }

        if (cached != null) {
            // 有缓存冷启动：已立即发出有效缓存先播，后台异步静默刷新不阻塞启动
            backgroundScope.launch {
                refreshNow(RefreshTrigger.BACKGROUND)
            }
        } else {
            // 首装无缓存：直接拉取，失败则自动进入定时重试
            refreshNow(RefreshTrigger.COLD_START)
        }
    }

    override suspend fun refreshNow(trigger: RefreshTrigger): RefreshResult = refreshMutex.withLock {
        val (etagToSend, hasCached) = stateMutex.withLock {
            val existing = currentRecord
            if (existing == null &&
                (trigger == RefreshTrigger.COLD_START || trigger == RefreshTrigger.MANUAL)
            ) {
                _configState.value = ConfigState.Loading
            }
            Pair(existing?.etag, existing != null)
        }

        val url = endpointProvider.getConfigUrl()
        val fetchResult = fetcher.fetch(url = url, etag = if (hasCached) etagToSend else null)

        when (fetchResult) {
            is FetchResult.Success -> handleFetchSuccess(fetchResult)
            FetchResult.NotModified -> handleNotModified()
            is FetchResult.Failure -> handleFetchFailure(fetchResult)
        }
    }

    override suspend fun rollbackToPrevious(): Boolean = stateMutex.withLock {
        val fallback = cacheStore.rollbackToPrevious() ?: return@withLock false
        currentRecord = fallback
        cancelAutoRetryLocked()
        _configState.value = ConfigState.Ready(
            config = fallback.config,
            source = ConfigSource.CACHE,
            refreshedAtMs = fallback.updatedAtMs,
        )
        true
    }

    /**
     * 取消首装后台定时重试任务（供测试清理或应用销毁时调用）。
     */
    fun cancelAutoRetry() {
        autoRetryJob?.cancel()
        autoRetryJob = null
    }

    private suspend fun handleFetchSuccess(result: FetchResult.Success): RefreshResult {
        val validation = validator.validate(result.config)
        if (validation is ConfigValidationResult.Invalid) {
            return stateMutex.withLock {
                if (currentRecord == null) {
                    markFirstInstallFailedLocked(validation.code)
                }
                RefreshResult.Rejected(validation.code)
            }
        }

        val newRecord = CachedConfigRecord(
            config = result.config,
            etag = result.etag,
            updatedAtMs = clockMs(),
        )

        return stateMutex.withLock {
            try {
                cacheStore.saveNewCurrent(newRecord)
            } catch (_: Exception) {
                // 即使磁盘写入异常，仍不破坏原有持久化文件；若无缓存则仍可将有效配置投入内存使用
            }
            currentRecord = newRecord
            cancelAutoRetryLocked()
            _configState.value = ConfigState.Ready(
                config = newRecord.config,
                source = ConfigSource.NETWORK,
                refreshedAtMs = newRecord.updatedAtMs,
            )
            RefreshResult.Updated(newRecord.config.revision)
        }
    }

    private suspend fun handleNotModified(): RefreshResult = stateMutex.withLock {
        if (currentRecord != null) {
            RefreshResult.NotModified
        } else {
            markFirstInstallFailedLocked("UNEXPECTED_304")
            RefreshResult.Failed("UNEXPECTED_304")
        }
    }

    private suspend fun handleFetchFailure(failure: FetchResult.Failure): RefreshResult = stateMutex.withLock {
        if (currentRecord == null) {
            markFirstInstallFailedLocked(failure.safeCode)
        }
        if (failure.reason == ConfigFailureReason.INVALID_CONFIG ||
            failure.reason == ConfigFailureReason.INVALID_JSON
        ) {
            RefreshResult.Rejected(failure.safeCode)
        } else {
            RefreshResult.Failed(failure.safeCode)
        }
    }

    private fun markFirstInstallFailedLocked(safeCode: String) {
        val nextRetryAt = clockMs() + firstInstallRetryIntervalMs
        _configState.value = ConfigState.FirstInstallFailed(
            safeCode = safeCode,
            nextRetryAtMs = nextRetryAt,
        )
        ensureAutoRetryScheduledLocked()
    }

    private fun ensureAutoRetryScheduledLocked() {
        if (autoRetryJob?.isActive == true) return
        autoRetryJob = backgroundScope.launch {
            while (true) {
                delay(firstInstallRetryIntervalMs)
                val alreadyReady = stateMutex.withLock { currentRecord != null }
                if (alreadyReady) {
                    break
                }
                val result = refreshNow(RefreshTrigger.BACKGROUND)
                if (result is RefreshResult.Updated) {
                    break
                }
            }
        }
    }

    private fun cancelAutoRetryLocked() {
        autoRetryJob?.cancel()
        autoRetryJob = null
    }

    companion object {
        const val DEFAULT_FIRST_INSTALL_RETRY_INTERVAL_MS = 5_000L
    }
}
