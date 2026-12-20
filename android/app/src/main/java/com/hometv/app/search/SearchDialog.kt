package com.hometv.app.search

import android.app.Dialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.hometv.app.search.lan.LanSearchHttpServer
import com.hometv.app.search.lan.LanSearchStartResult
import com.hometv.app.search.lan.PhoneSearchSessionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import coil.load
import com.hometv.app.R
import com.hometv.app.model.CatalogSource
import com.hometv.app.movie.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * 电视端全屏多源影视搜索浮层（票据 #21 / Q12 / Q17 / Q44 / Q45 / A07 / A08）：
 * - 浏览与检索期间保留底层全屏直播不停止，仅在用户确认播放某条线路/剧集时启动点播播放页；
 * - 支持普通遥控器屏上 36 键字母数字软键盘（如 ZHZ）、文本直接输入中文/英文/数字、本机搜索历史重搜与一键清空；
 * - 展示经严格身份合并后的结果列表（标明年份、类型、季数/集数与可用线路数），确认后进入详情选线播放；
 * - 手机扫码仅向当前搜索页提交关键词，退出、进入详情或退到后台时撤销。
 */
class SearchDialog(
    private val host: ComponentActivity,
    sources: List<CatalogSource>,
    searchEngine: MultiSourceSearchEngine,
    historyStore: SearchHistoryStore,
    blockedKeywords: List<String> = emptyList(),
    blockedCategories: List<String> = emptyList(),
    debounceMs: Long = SearchOverlayController.DEFAULT_DEBOUNCE_MS,
    private val onDialogDismissed: (() -> Unit)? = null,
    private val onPlayUrl: ((String) -> Unit)? = null,
) : Dialog(host, android.R.style.Theme_Material_NoActionBar_Fullscreen) {

    val controller = SearchOverlayController(
        scope = host.lifecycleScope,
        sources = sources,
        searchEngine = searchEngine,
        historyStore = historyStore,
        blockedKeywords = blockedKeywords,
        blockedCategories = blockedCategories,
        debounceMs = debounceMs,
    )

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).toInt()

    private fun label(
        value: String,
        size: Float = 16f,
        color: Int = Color.WHITE,
        bold: Boolean = false,
    ): TextView = TextView(context).apply {
        text = value
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun focusButton(labelText: String, minW: Int = 0, textSp: Float = 15f): Button =
        Button(context).apply {
            text = labelText
            textSize = textSp
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = ContextCompat.getDrawable(context, R.drawable.bg_focus_button)
            isFocusable = true
            isFocusableInTouchMode = true
            setPadding(dp(10), dp(6), dp(10), dp(6))
            minHeight = dp(36)
            minimumHeight = dp(36)
            if (minW > 0) {
                minWidth = dp(minW)
                minimumWidth = dp(minW)
            }
        }

    private var suppressTextWatcher: Boolean = false
    private var lastRenderedDetail: MergedVodResult? = null
    private var lastRenderedLineIndex: Int = -1
    private var lastRenderedHistory: List<String> = emptyList()
    private var stateCollectorJob: Job? = null

    private val statusView = label(SearchUiState.DEFAULT_IDLE_STATUS, size = 15f, color = 0xFFCAD5E6.toInt())
    private val keywordInput = EditText(context).apply {
        id = R.id.searchKeywordInput
        hint = "输入片名、英文、数字或拼音首字母"
        setHintTextColor(0xFF8DA2BE.toInt())
        setTextColor(Color.WHITE)
        textSize = 18f
        isSingleLine = true
        inputType = InputType.TYPE_CLASS_TEXT
        imeOptions = EditorInfo.IME_ACTION_SEARCH
        background = ContextCompat.getDrawable(context, R.drawable.bg_focus_button)
        setPadding(dp(12), dp(8), dp(12), dp(8))
        addTextChangedListener(
            object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    if (suppressTextWatcher) return
                    val current = s?.toString().orEmpty()
                    if (current != controller.uiState.value.keyword) {
                        controller.updateKeyword(current, recordHistory = false)
                    }
                }
            },
        )
        setOnEditorActionListener { _, actionId, event ->
            val isConfirm = actionId == EditorInfo.IME_ACTION_SEARCH ||
                actionId == EditorInfo.IME_ACTION_DONE ||
                (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            if (isConfirm) {
                controller.submitSearch()
                true
            } else {
                false
            }
        }
    }

    private val historyRow = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
    }
    private val historyEmptyView = label("暂无搜索历史", size = 14f, color = 0xFF8DA2BE.toInt())
    private val clearHistoryButton = focusButton("清空历史", textSp = 13f).apply {
        setOnClickListener { controller.clearHistory() }
    }

    private var currentResults: List<MergedVodResult> = emptyList()
    private val resultsAdapter = object : BaseAdapter() {
        override fun getCount(): Int = currentResults.size
        override fun getItem(position: Int): MergedVodResult = currentResults[position]
        override fun getItemId(position: Int): Long = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val item = getItem(position)
            val row = convertView as? LinearLayout ?: LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(10), dp(14), dp(10))
                addView(label("", size = 18f, bold = true).apply { maxLines = 1 })
                addView(
                    label("", size = 14f, color = 0xFFCAD5E6.toInt()).apply {
                        setPadding(0, dp(4), 0, 0)
                        maxLines = 1
                    },
                )
                addView(
                    label("", size = 13f, color = 0xFF75BCFF.toInt()).apply {
                        setPadding(0, dp(2), 0, 0)
                        maxLines = 1
                    },
                )
            }
            (row.getChildAt(0) as TextView).text = item.title
            (row.getChildAt(1) as TextView).text = formatMetaLine(item)
            (row.getChildAt(2) as TextView).text = "来源：${item.sourceNames.joinToString("、")}"
            return row
        }
    }

    private val resultsListView = ListView(context).apply {
        id = R.id.searchResultsList
        adapter = resultsAdapter
        divider = ColorDrawable(0x33FFFFFF)
        dividerHeight = dp(1)
        selector = ColorDrawable(0xFF1166DC.toInt())
        isFocusable = true
        setOnItemClickListener { _, _, position, _ ->
            controller.openDetail(position)
        }
    }

    private val emptyResultsView = label("输入片名或拼音首字母（如 ZHZ）开始搜索", size = 16f, color = 0xFFBCCDE1.toInt()).apply {
        gravity = Gravity.CENTER
        setPadding(dp(16), dp(36), dp(16), dp(36))
    }

    private var phoneJob: Job? = null
    private var phoneServer: LanSearchHttpServer? = null
    private val phoneCode = ImageView(context).apply {
        contentDescription = "手机搜索二维码"
        visibility = View.GONE
    }
    private val phoneNotice = label("", size = 15f).apply {
        gravity = Gravity.CENTER
        visibility = View.GONE
    }
    private val phoneButton = focusButton("手机扫码", textSp = 14f).apply {
        setOnClickListener { startPhoneInput() }
    }

    private fun stopPhoneInput() {
        phoneJob?.cancel()
        phoneJob = null
        phoneServer?.stop()
        phoneServer = null
        phoneCode.setImageDrawable(null)
        phoneCode.visibility = View.GONE
        phoneNotice.visibility = View.GONE
        phoneButton.text = "手机扫码"
    }

    private fun startPhoneInput() {
        stopPhoneInput()
        phoneNotice.text = "正在准备二维码…"
        phoneNotice.visibility = View.VISIBLE
        val manager = PhoneSearchSessionManager(clockMs = SystemClock::elapsedRealtime)
        lateinit var server: LanSearchHttpServer
        server = LanSearchHttpServer(manager, onKeywordSubmitted = { keyword ->
            host.lifecycleScope.launch(Dispatchers.Main.immediate) {
                // 回调排队期间可能已经换码、切到详情或退到后台。
                if (phoneServer === server && manager.activeSession() != null && isShowing &&
                    host.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
                    controller.uiState.value.selectedResult == null
                ) {
                    onExternalKeywordSubmitted(keyword)
                }
            }
        })
        phoneServer = server
        phoneJob = host.lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { server.start() }
                if (phoneServer !== server) return@launch
                when (result) {
                    is LanSearchStartResult.Started -> {
                        val bitmap = withContext(Dispatchers.Default) {
                            val matrix = QRCodeWriter().encode(result.url, BarcodeFormat.QR_CODE, 384, 384)
                            val pixels = IntArray(matrix.width * matrix.height) { i ->
                                if (matrix[i % matrix.width, i / matrix.width]) Color.BLACK else Color.WHITE
                            }
                            Bitmap.createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
                        }
                        phoneCode.setImageBitmap(bitmap)
                        phoneCode.visibility = View.VISIBLE
                        phoneButton.text = "换二维码"
                        phoneNotice.text = "请用同一局域网内的手机扫码，5 分钟内有效。\n网络隔离或打不开时，请用遥控器搜索。"
                        delay((result.session.expiresAtMs - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
                        phoneNotice.text = "二维码已过期，请重新扫码或用遥控器搜索。"
                    }
                    is LanSearchStartResult.LanUnavailable -> phoneNotice.text = result.message
                    is LanSearchStartResult.BindFailed -> phoneNotice.text = result.message
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                phoneNotice.text = "手机输入暂不可用，请用遥控器搜索。"
            } finally {
                server.stop()
                if (phoneServer === server) {
                    phoneServer = null
                    phoneCode.setImageDrawable(null)
                    phoneCode.visibility = View.GONE
                    phoneButton.text = "手机扫码"
                }
            }
        }
    }

    override fun onStop() {
        stopPhoneInput()
        super.onStop()
    }

    private lateinit var firstKeyButton: Button
    private val searchRootView: View = buildSearchView()
    private val detailContainer = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(0xFF0B111C.toInt())
        setPadding(dp(32), dp(24), dp(32), dp(24))
    }

    init {
        setContentView(searchRootView)
        firstKeyButton.requestFocus()

        stateCollectorJob = host.lifecycleScope.launch {
            controller.uiState.collect { state ->
                renderState(state)
            }
        }

        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) stopPhoneInput()
            if (event == Lifecycle.Event.ON_DESTROY) {
                dismiss()
            }
        }
        host.lifecycle.addObserver(observer)
        setOnDismissListener {
            stateCollectorJob?.cancel()
            stateCollectorJob = null
            controller.cancel()
            host.lifecycle.removeObserver(observer)
            onDialogDismissed?.invoke()
        }
    }

    /**
     * 手机关键词沿用遥控器搜索的过滤与历史策略。
     */
    fun onExternalKeywordSubmitted(keyword: String) {
        controller.onExternalKeywordSubmitted(keyword)
    }

    @Deprecated("兼容 Android 6 遥控器返回键")
    override fun onBackPressed() {
        if (controller.closeDetail()) {
            return
        }
        dismiss()
    }

    private fun buildSearchView(): View {
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF0B111C.toInt())
            setPadding(dp(24), dp(16), dp(24), dp(16))
        }

        // 顶部标题与状态栏
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(label("影视搜索", size = 24f, bold = true))
            addView(
                statusView.apply {
                    setPadding(dp(16), 0, dp(16), 0)
                },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
            )
            addView(phoneButton)
            addView(label("返回键退出", size = 14f, color = 0xFFE4EBF5.toInt()))
        }
        root.addView(
            header,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )

        // 主体双栏：左侧遥控器输入与历史，右侧合并结果列表
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(12), 0, 0)
        }

        val leftColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, dp(18), 0)
        }
        leftColumn.addView(
            keywordInput,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )

        // 快捷操作行：退格 / 清空输入 / 搜索
        val actionRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, dp(8))
        }
        val backspaceBtn = focusButton("退格", textSp = 14f).apply {
            setOnClickListener { controller.backspace() }
        }
        val clearBtn = focusButton("清空", textSp = 14f).apply {
            setOnClickListener { controller.clearInput() }
        }
        val searchBtn = focusButton("搜索", textSp = 14f).apply {
            setOnClickListener { controller.submitSearch() }
        }
        listOf(backspaceBtn, clearBtn, searchBtn).forEachIndexed { idx, btn ->
            val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (idx > 0) leftMargin = dp(8)
            }
            actionRow.addView(btn, lp)
        }
        leftColumn.addView(actionRow)

        // 遥控器 36 键字母数字软键盘（6 列 x 6 行）
        val keyboardGrid = GridLayout(context).apply {
            columnCount = 6
            rowCount = 6
        }
        val keys = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
        keys.forEachIndexed { index, ch ->
            val keyStr = ch.toString()
            val keyButton = focusButton(keyStr, minW = 42, textSp = 15f).apply {
                setOnClickListener { controller.appendCharacter(keyStr) }
            }
            if (index == 0) {
                firstKeyButton = keyButton
            }
            val glp = GridLayout.LayoutParams().apply {
                width = 0
                height = dp(38)
                columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                setMargins(dp(3), dp(3), dp(3), dp(3))
            }
            keyboardGrid.addView(keyButton, glp)
        }
        leftColumn.addView(
            keyboardGrid,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )

        // 本机搜索历史区
        val historyHeader = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, dp(4))
            addView(
                label("搜索历史（仅存本机）", size = 14f, color = 0xFFCAD5E6.toInt(), bold = true),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
            )
            addView(clearHistoryButton)
        }
        leftColumn.addView(historyHeader)
        leftColumn.addView(historyEmptyView)
        leftColumn.addView(
            HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                addView(historyRow)
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )

        val leftScroll = ScrollView(context).apply {
            addView(leftColumn)
        }
        body.addView(leftScroll, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.44f))

        // 右侧结果列表区
        val rightColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF121F32.toInt())
            setPadding(dp(12), dp(10), dp(12), dp(10))
            addView(phoneCode, LinearLayout.LayoutParams(dp(168), dp(168)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            })
            addView(phoneNotice, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(emptyResultsView)
            addView(
                resultsListView,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
            )
        }
        body.addView(rightColumn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.56f))

        root.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        return root
    }

    private fun renderState(state: SearchUiState) {
        statusView.text = state.statusMessage

        // 同步输入框文本（避免打断用户光标或循环触发 TextWatcher）
        if (keywordInput.text.toString() != state.keyword) {
            suppressTextWatcher = true
            keywordInput.setText(state.keyword)
            keywordInput.setSelection(state.keyword.length)
            suppressTextWatcher = false
        }

        // 更新本机搜索历史区
        if (state.history != lastRenderedHistory) {
            lastRenderedHistory = state.history
            renderHistory(state.history)
        }

        // 切换搜索列表视图与详情选线视图
        val detail = state.selectedResult
        if (detail != null) {
            if (phoneServer != null) stopPhoneInput()
            if (detail != lastRenderedDetail || state.selectedLineIndex != lastRenderedLineIndex) {
                lastRenderedDetail = detail
                lastRenderedLineIndex = state.selectedLineIndex
                renderDetailView(detail, state.selectedLineIndex)
                setContentView(detailContainer)
            }
            return
        }

        if (lastRenderedDetail != null) {
            lastRenderedDetail = null
            lastRenderedLineIndex = -1
            setContentView(searchRootView)
        }

        currentResults = state.results
        resultsAdapter.notifyDataSetChanged()
        if (state.results.isEmpty()) {
            resultsListView.visibility = View.GONE
            emptyResultsView.visibility = View.VISIBLE
            emptyResultsView.text = when {
                state.isSearching -> "正在并行搜索各片库…"
                state.hasSearched -> state.statusMessage
                else -> "输入片名或拼音首字母（如 ZHZ）开始搜索"
            }
        } else {
            emptyResultsView.visibility = View.GONE
            resultsListView.visibility = View.VISIBLE
        }
    }

    private fun renderHistory(history: List<String>) {
        historyRow.removeAllViews()
        if (history.isEmpty()) {
            historyEmptyView.visibility = View.VISIBLE
            clearHistoryButton.visibility = View.GONE
            return
        }
        historyEmptyView.visibility = View.GONE
        clearHistoryButton.visibility = View.VISIBLE
        history.forEachIndexed { idx, word ->
            val chip = focusButton(word, textSp = 14f).apply {
                setOnClickListener { controller.selectHistoryKeyword(word) }
            }
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                if (idx > 0) leftMargin = dp(8)
            }
            historyRow.addView(chip, lp)
        }
    }

    private fun playSelection(item: MergedVodResult, line: VodSourceLine, episode: VodEpisode? = null) {
        val url = episode?.url ?: line.url
        onPlayUrl?.let { it(url); return }
        val lines = listOf(line) + item.lines.filterNot { it == line }
        val season = item.season?.takeIf { it > 0 }
        val number = (episode ?: line.episodes.firstOrNull { it.url == url })?.number
        val intent = when {
            item.type == VodType.MOVIE && episode == null -> {
                val identity = VodContentIdentity(item.title, item.year, VodMediaKind.MOVIE)
                val candidates = lines.distinctBy { it.url }.mapIndexed { index, src ->
                    VodCandidateLine("m$index", src.sourceId, src.sourceName, src.lineLabel, src.url, identity)
                }
                MoviePlayerActivity.createMovieIntent(host, Movie(item.title, item.poster, item.actors,
                    item.summary, url, year = item.year, lines = candidates))
            }
            item.type == VodType.SERIES && season != null && number != null && number > 0 -> {
                val episodes = line.episodes.mapNotNull { it.number }.filter { it > 0 }.distinct().sorted().mapNotNull { n ->
                    val options = lines.mapIndexedNotNull { index, src ->
                        val ep = if (index == 0 && n == number) episode ?: src.episodes.first { it.url == url }
                            else src.episodes.singleOrNull { it.number == n } ?: return@mapIndexedNotNull null
                        EpisodeLine("s$index", src.sourceId, "${src.sourceName} · ${src.lineLabel}", ep.url)
                    }.distinctBy { it.url }
                    if (options.isEmpty()) null else SeriesEpisode(season, n, lines = options)
                }
                val series = Series(item.identityKey ?: "${line.sourceId}:${item.title}:${item.year}:$season",
                    item.title, item.year, item.poster, item.actors, item.summary,
                    listOf(SeriesSeason(season, episodes = episodes)), line.sourceId)
                MoviePlayerActivity.createSeriesIntent(host, series, season, number)
            }
            else -> Intent(host, MoviePlayerActivity::class.java).putExtra("url", url)
        }
        host.startActivity(intent)
    }

    private fun renderDetailView(item: MergedVodResult, selectedLineIndex: Int) {
        detailContainer.removeAllViews()
        val safeLineIdx = selectedLineIndex.coerceIn(0, (item.lines.size - 1).coerceAtLeast(0))
        val activeLine = item.lines.getOrNull(safeLineIdx)

        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val backBtn = focusButton("← 返回结果", textSp = 15f).apply {
            setOnClickListener { controller.closeDetail() }
        }
        topRow.addView(backBtn)
        topRow.addView(
            label("作品详情与线路选择", size = 20f, bold = true).apply {
                setPadding(dp(16), 0, 0, 0)
            },
        )
        detailContainer.addView(topRow)

        val contentRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(20), 0, 0)
        }
        val posterView = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(0xFF121F32.toInt())
            load(item.poster)
        }
        contentRow.addView(posterView, LinearLayout.LayoutParams(dp(180), dp(260)))

        val infoColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), 0, 0, 0)
        }
        infoColumn.addView(label(item.title, size = 26f, bold = true).apply { maxLines = 2 })
        infoColumn.addView(
            label(formatMetaLine(item), size = 16f, color = 0xFF75BCFF.toInt()).apply {
                setPadding(0, dp(6), 0, dp(12))
            },
        )

        val playBtn = focusButton("立即播放", minW = 140, textSp = 17f).apply {
            setOnClickListener {
                activeLine?.let { playSelection(item, it) }
            }
        }
        infoColumn.addView(
            playBtn,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )

        // 可选播放线路区（完整保留合并后的多源线路）
        infoColumn.addView(
            label("可选播放线路（${item.lines.size} 条）", size = 16f, color = 0xFFCAD5E6.toInt(), bold = true).apply {
                setPadding(0, dp(14), 0, dp(8))
            },
        )
        val linesRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        item.lines.forEachIndexed { idx, line ->
            val prefix = if (idx == safeLineIdx) "✓ " else ""
            val lineBtn = focusButton("$prefix${line.sourceName} · ${line.lineLabel}", textSp = 14f).apply {
                setOnClickListener {
                    if (line.episodes.size <= 1) {
                        controller.selectLine(idx)
                        playSelection(item, line)
                    } else {
                        controller.selectLine(idx)
                    }
                }
            }
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                if (idx > 0) leftMargin = dp(8)
            }
            linesRow.addView(lineBtn, lp)
        }
        infoColumn.addView(
            HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                addView(linesRow)
            },
        )

        // 如当前选中线路包含多集，展示剧集列表供直接选集播放
        if (activeLine != null && activeLine.episodes.isNotEmpty()) {
            infoColumn.addView(
                label("选集（${activeLine.sourceName} · 共 ${activeLine.episodes.size} 集）", size = 15f, color = 0xFFCAD5E6.toInt()).apply {
                    setPadding(0, dp(12), 0, dp(6))
                },
            )
            val episodesRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            activeLine.episodes.forEachIndexed { idx, ep ->
                val epBtn = focusButton(ep.title, textSp = 14f).apply {
                    setOnClickListener { playSelection(item, activeLine, ep) }
                }
                val lp = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    if (idx > 0) leftMargin = dp(8)
                }
                episodesRow.addView(epBtn, lp)
            }
            infoColumn.addView(
                HorizontalScrollView(context).apply {
                    isHorizontalScrollBarEnabled = false
                    addView(episodesRow)
                },
            )
        }

        // 演员与简介
        val metaScroll = ScrollView(context).apply {
            isFocusable = true
            setPadding(0, dp(14), 0, 0)
            addView(
                label(
                    "主演 · ${item.actors.ifBlank { "暂无" }}\n\n${item.summary.ifBlank { "暂无简介" }}",
                    size = 15f,
                    color = 0xFFE4EBF5.toInt(),
                ),
            )
        }
        infoColumn.addView(metaScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        contentRow.addView(infoColumn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        detailContainer.addView(contentRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        playBtn.requestFocus()
    }

    private fun formatMetaLine(item: MergedVodResult): String = buildList {
        add(item.year?.toString() ?: "年份未知")
        add(item.type.displayName)
        item.season?.let { add("第${it}季") }
        item.episodeCount?.let { add("共${it}集") }
        add("${item.lineCount} 条线路")
    }.joinToString(" · ")
}
