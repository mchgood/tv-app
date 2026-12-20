package com.hometv.app.search

import com.hometv.app.model.allowsText
import com.hometv.app.model.CatalogSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 影视搜索浮层不可变 UI 状态快照。
 */
data class SearchUiState(
    val keyword: String = "",
    val isSearching: Boolean = false,
    val hasSearched: Boolean = false,
    val results: List<MergedVodResult> = emptyList(),
    val degradedSources: List<String> = emptyList(),
    val allSourcesFailed: Boolean = false,
    val history: List<String> = emptyList(),
    val selectedResult: MergedVodResult? = null,
    val selectedLineIndex: Int = 0,
    val statusMessage: String = DEFAULT_IDLE_STATUS,
) {
    companion object {
        const val DEFAULT_IDLE_STATUS = "影视搜索 · 支持拼音首字母、中文、英文或数字"
    }
}

/**
 * 影视搜索会话状态控制器（票据 #21 / 预留 #26 外部扫码接入点）：
 * - 管理遥控器软键盘与文本输入、并发多源检索、旧请求防覆盖取消、本机搜索历史与清空、作品详情与线路切换；
 * - 公开 [onExternalKeywordSubmitted] 供局域网手机扫码搜索直接向当前会话推送关键词。
 */
class SearchOverlayController(
    private val scope: CoroutineScope,
    private val sources: List<CatalogSource>,
    private val searchEngine: MultiSourceSearchEngine,
    private val historyStore: SearchHistoryStore,
    private val blockedKeywords: List<String> = emptyList(),
    private val blockedCategories: List<String> = emptyList(),
    private val debounceMs: Long = DEFAULT_DEBOUNCE_MS,
) {
    private val _uiState = MutableStateFlow(
        SearchUiState(
            statusMessage = if (sources.isEmpty()) {
                NO_CATALOG_STATUS
            } else {
                SearchUiState.DEFAULT_IDLE_STATUS
            },
        ),
    )
    val uiState: StateFlow<SearchUiState> = _uiState.asStateFlow()

    private var searchJob: Job? = null
    private val rules = com.hometv.app.model.FamilyRules(blockedKeywords = blockedKeywords, blockedCategories = blockedCategories)
    private var historyCollectorJob: Job? = null
    private var requestToken: Long = 0L

    init {
        historyCollectorJob = scope.launch {
            runCatching {
                historyStore.history.collect { list ->
                    _uiState.update { it.copy(history = list.filter(rules::allowsText)) }
                }
            }
        }
    }

    /**
     * 遥控器屏上软键盘追加单个字母或数字并自动触发检索。
     */
    fun appendCharacter(char: String) {
        val cleaned = char.trim()
        if (cleaned.isEmpty()) return
        val next = (_uiState.value.keyword + cleaned).take(InMemorySearchHistoryStore.MAX_KEYWORD_LENGTH)
        updateKeyword(next, recordHistory = false)
    }

    /**
     * 退格删除最后一个字符。
     */
    fun backspace() {
        val current = _uiState.value.keyword
        if (current.isEmpty()) return
        val next = current.dropLast(1)
        updateKeyword(next, recordHistory = false)
    }

    /**
     * 清空当前输入词与结果（保留本机搜索历史）。
     */
    fun clearInput() {
        searchJob?.cancel()
        searchJob = null
        requestToken++
        _uiState.update {
            it.copy(
                keyword = "",
                isSearching = false,
                hasSearched = false,
                results = emptyList(),
                degradedSources = emptyList(),
                allSourcesFailed = false,
                selectedResult = null,
                selectedLineIndex = 0,
                statusMessage = if (sources.isEmpty()) NO_CATALOG_STATUS else SearchUiState.DEFAULT_IDLE_STATUS,
            )
        }
    }

    /**
     * 更新关键词（文本输入框直接输入中文/英文/数字时调用），自动防抖检索。
     */
    fun updateKeyword(keyword: String, recordHistory: Boolean = false) {
        val bounded = keyword.take(InMemorySearchHistoryStore.MAX_KEYWORD_LENGTH)
        if (bounded.isBlank()) {
            clearInput()
            return
        }
        _uiState.update {
            it.copy(
                keyword = bounded,
                selectedResult = null,
                selectedLineIndex = 0,
            )
        }
        triggerSearch(
            keyword = bounded,
            immediate = recordHistory,
            recordHistory = recordHistory,
        )
    }

    /**
     * 确认执行搜索并记录本机搜索历史。
     */
    fun submitSearch(keyword: String? = null) {
        val target = (keyword ?: _uiState.value.keyword).trim().take(InMemorySearchHistoryStore.MAX_KEYWORD_LENGTH)
        if (target.isEmpty()) return
        _uiState.update {
            it.copy(
                keyword = target,
                selectedResult = null,
                selectedLineIndex = 0,
            )
        }
        triggerSearch(keyword = target, immediate = true, recordHistory = true)
    }

    /**
     * 点击本机历史词条立即重新检索并置顶。
     */
    fun selectHistoryKeyword(keyword: String) {
        submitSearch(keyword)
    }

    /**
     * 一键清空本机搜索历史（仅影响当前设备，不影响其他设备）。
     */
    fun clearHistory() {
        scope.launch {
            runCatching { historyStore.clear() }
        }
    }

    /**
     * 预留给 #26（局域网手机扫码搜索）的公开接入点：
     * 收到手机端提交的关键词后，直接更新当前搜索会话、退出旧详情态、写入本机搜索历史并立即触发多源检索。
     */
    fun onExternalKeywordSubmitted(keyword: String) {
        submitSearch(keyword)
    }

    /**
     * 进入搜索结果详情页查看多源线路并准备播放。
     */
    fun openDetail(index: Int) {
        val item = _uiState.value.results.getOrNull(index) ?: return
        openDetail(item)
    }

    fun openDetail(item: MergedVodResult) {
        val currentKeyword = _uiState.value.keyword.trim()
        if (currentKeyword.isNotEmpty()) {
            scope.launch {
                runCatching { historyStore.record(currentKeyword) }
            }
        }
        _uiState.update {
            it.copy(
                selectedResult = item,
                selectedLineIndex = 0,
            )
        }
    }

    /**
     * 在详情页切换当前查看/选中的播放线路。
     */
    fun selectLine(index: Int) {
        val item = _uiState.value.selectedResult ?: return
        if (index !in item.lines.indices) return
        _uiState.update { it.copy(selectedLineIndex = index) }
    }

    /**
     * 从详情页返回搜索结果列表；若未在详情页返回 false 交由外层关闭搜索浮层。
     */
    fun closeDetail(): Boolean {
        if (_uiState.value.selectedResult == null) return false
        _uiState.update {
            it.copy(
                selectedResult = null,
                selectedLineIndex = 0,
            )
        }
        return true
    }

    /**
     * 取消所有在途检索与历史订阅协程。
     */
    fun cancel() {
        searchJob?.cancel()
        searchJob = null
        historyCollectorJob?.cancel()
        historyCollectorJob = null
    }

    private fun triggerSearch(
        keyword: String,
        immediate: Boolean,
        recordHistory: Boolean,
    ) {
        val trimmed = keyword.trim()
        if (!rules.allowsText(trimmed)) return clearInput()
        if (trimmed.isEmpty()) return

        if (recordHistory) {
            scope.launch {
                runCatching { historyStore.record(trimmed) }
            }
        }

        if (sources.isEmpty()) {
            _uiState.update {
                it.copy(
                    isSearching = false,
                    hasSearched = true,
                    results = emptyList(),
                    degradedSources = emptyList(),
                    allSourcesFailed = false,
                    statusMessage = NO_CATALOG_STATUS,
                )
            }
            return
        }

        searchJob?.cancel()
        val token = ++requestToken
        searchJob = scope.launch {
            if (!immediate && debounceMs > 0L) {
                delay(debounceMs)
            }
            if (token != requestToken) return@launch

            _uiState.update {
                it.copy(
                    isSearching = true,
                    statusMessage = "正在并行检索 ${sources.size} 个片库…",
                )
            }

            try {
                val result = searchEngine.search(
                    keyword = trimmed,
                    sources = sources,
                    blockedKeywords = blockedKeywords,
                    blockedCategories = blockedCategories,
                )
                if (token != requestToken) return@launch
                _uiState.update {
                    it.copy(
                        isSearching = false,
                        hasSearched = true,
                        results = result.results,
                        degradedSources = result.degradedSources,
                        allSourcesFailed = result.allSourcesFailed,
                        statusMessage = formatStatusMessage(result),
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                if (token != requestToken) return@launch
                _uiState.update {
                    it.copy(
                        isSearching = false,
                        hasSearched = true,
                        results = emptyList(),
                        allSourcesFailed = true,
                        statusMessage = "搜索服务暂时不可用，请稍后重试",
                    )
                }
            }
        }
    }

    private fun formatStatusMessage(result: MultiSourceSearchResult): String = buildString {
        when {
            result.allSourcesFailed -> {
                append("片库全部不可用或超时")
                if (result.degradedSources.isNotEmpty()) {
                    append("：${result.degradedSources.joinToString("、")}")
                }
            }

            result.results.isEmpty() -> {
                append("未找到「${result.keyword}」相关影视")
                if (result.degradedSources.isNotEmpty()) {
                    append(" · 部分片库不可用：${result.degradedSources.joinToString("、")}")
                }
            }

            else -> {
                append("找到 ${result.results.size} 条结果")
                if (result.degradedSources.isNotEmpty()) {
                    append(" · 部分片库不可用：${result.degradedSources.joinToString("、")}")
                }
            }
        }
    }

    companion object {
        const val DEFAULT_DEBOUNCE_MS = 120L
        const val NO_CATALOG_STATUS = "暂无可用影视片库，仍可管理本机搜索历史"
    }
}
