package com.hometv.app.movie

import com.hometv.app.model.allowsVod

import android.app.Dialog
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 影视海报墙弹窗（电影、电视剧共用筛选排序与详情浏览）。
 * 浏览期间保留直播，只有明确选择播放时才交给全屏点播。
 */
class MovieDialog(
    private val host: ComponentActivity,
    private val sources: List<CatalogSource>,
    private val mediaType: CatalogMediaType = CatalogMediaType.MOVIE,
    private val reader: (CatalogSource) -> List<Movie> = { MovieReader.read(it, mediaType) },
    private val family: com.hometv.app.model.FamilyRules = com.hometv.app.model.FamilyRules(),
) : Dialog(host, android.R.style.Theme_Material_NoActionBar_Fullscreen) {

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()
    private fun label(value: String, size: Float = 17f, color: Int = Color.WHITE) = TextView(context).apply {
        text = value
        textSize = size
        setTextColor(color)
        setPadding(dp(8), dp(6), dp(8), dp(6))
    }

    private val emptyItemNoun = if (mediaType == CatalogMediaType.SERIES) "剧集" else "影片"
    private val allMovies = mutableListOf<Movie>()
    private val displayedMovies = mutableListOf<Movie>()
    private var pendingCount = sources.size
    private val failedSources = mutableListOf<String>()

    private val status = label("${mediaType.label} · 正在读取片库")
    private var userInteractedWithFilter = false
    private val filterBar = CatalogFilterBar(context) {
        userInteractedWithFilter = true
        applyFiltersAndRender()
    }

    private val covers = object : BaseAdapter() {
        override fun getCount() = displayedMovies.size
        override fun getItem(position: Int) = displayedMovies[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
            val movie = getItem(position)
            val card = recycled as? LinearLayout ?: LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(5), dp(5), dp(5), dp(5))
                addView(ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }, -1, dp(169))
                addView(label("").apply { maxLines = 1 })
                addView(
                    label("", size = 13f, color = ContextCompat.getColor(context, R.color.text_secondary)).apply {
                        maxLines = 1
                        setPadding(dp(8), 0, dp(8), dp(4))
                    },
                )
            }
            (card.getChildAt(0) as ImageView).load(movie.poster)
            (card.getChildAt(1) as TextView).text = movie.title
            val metaView = card.getChildAt(2) as TextView
            val metaText = formatBriefMetadata(movie)
            metaView.text = metaText
            metaView.visibility = if (metaText.isEmpty()) View.GONE else View.VISIBLE
            return card
        }
    }

    private val grid = GridView(context).apply {
        isFocusable = true
        isFocusableInTouchMode = true
        numColumns = GridView.AUTO_FIT
        columnWidth = dp(125)
        horizontalSpacing = dp(12)
        verticalSpacing = dp(12)
        selector = ColorDrawable(0xff1768bf.toInt())
        adapter = covers
        setOnItemClickListener { _, _, index, _ -> details(index) }
    }

    private val emptyTitle = label("没有符合条件的$emptyItemNoun", size = 22f).apply {
        gravity = Gravity.CENTER
    }
    private val emptyHint = label(
        "可切换上方筛选条件，或按「重置筛选」恢复全部列表",
        size = 16f,
        color = ContextCompat.getColor(context, R.color.text_empty),
    ).apply {
        gravity = Gravity.CENTER
    }
    private val emptyContainer = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        visibility = View.GONE
        addView(emptyTitle)
        addView(emptyHint)
    }

    private val contentFrame = FrameLayout(context).apply {
        addView(grid, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        addView(emptyContainer, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
    }

    private val wall = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(0xff081322.toInt())
        setPadding(dp(24), dp(16), dp(24), dp(16))
        addView(status)
        addView(
            filterBar,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        addView(
            contentFrame,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f,
            ),
        )
    }

    private var selected: Int? = null

    init {
        setContentView(wall)
        if (sources.isEmpty()) {
            applyFiltersAndRender()
        }
        val job = host.lifecycleScope.launch {
            sources.forEach { source ->
                launch {
                    val items = withContext(Dispatchers.IO) {
                        try {
                            reader(source).filter { family.allowsVod(it.title, it.categories.joinToString(" ")) }
                        } catch (_: Exception) {
                            emptyList()
                        }
                    }
                    pendingCount--
                    if (items.isEmpty()) failedSources.add(source.name.ifBlank { source.id })
                    val hadNoMovies = allMovies.isEmpty()
                    allMovies.addAll(items)
                    filterBar.setOptions(CatalogFilterEngine.extractOptions(allMovies))
                    applyFiltersAndRender(initialLoad = hadNoMovies)
                }
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_DESTROY) dismiss()
        }
        host.lifecycle.addObserver(observer)
        setOnDismissListener {
            job.cancel()
            host.lifecycle.removeObserver(observer)
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (selected == null) {
            val focused = currentFocus
            if (filterBar.containsFocus(focused)) {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    userInteractedWithFilter = true
                }
                if (filterBar.handleDpadKey(event, focused) { focusGridFromFilterBar() }) {
                    return true
                }
            } else if (event.action == KeyEvent.ACTION_DOWN) {
                if (displayedMovies.isEmpty() && isDpadDirectionKey(event.keyCode)) {
                    userInteractedWithFilter = true
                    filterBar.focusResetButton()
                    return true
                }
                if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP && isGridAtTopRow()) {
                    userInteractedWithFilter = true
                    filterBar.focusLastOrFirst()
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun applyFiltersAndRender(initialLoad: Boolean = false) {
        val filtered = CatalogFilterEngine.apply(allMovies, filterBar.state)
        displayedMovies.clear()
        displayedMovies.addAll(filtered)
        covers.notifyDataSetChanged()

        if (displayedMovies.isNotEmpty()) {
            emptyContainer.visibility = View.GONE
            grid.visibility = View.VISIBLE
            if (initialLoad && !userInteractedWithFilter) {
                grid.requestFocus()
                grid.setSelection(0)
            }
        } else if (allMovies.isEmpty() && pendingCount > 0) {
            emptyContainer.visibility = View.GONE
            grid.visibility = View.VISIBLE
        } else {
            grid.visibility = View.GONE
            emptyContainer.visibility = View.VISIBLE
            if (allMovies.isEmpty()) {
                emptyTitle.text = "暂无可浏览的${mediaType.label}"
                emptyHint.text = "请稍后重试或按返回键回到直播"
            } else {
                emptyTitle.text = "没有符合条件的$emptyItemNoun"
                emptyHint.text = "可切换上方筛选条件，或按「重置筛选」恢复全部列表"
            }
            if (!filterBar.containsFocus(currentFocus)) {
                filterBar.focusResetButton()
            }
        }

        status.text = buildString {
            append(mediaType.label)
            append(" · ")
            if (filterBar.state.hasActiveFilters) {
                append("${displayedMovies.size}/${allMovies.size} 部（已筛选）")
            } else {
                append("${displayedMovies.size} 部")
            }
            if (pendingCount > 0) append("  正在读取…")
            if (failedSources.isNotEmpty()) append("  片库不可用或暂无影片 · ${failedSources.joinToString("、")}")
            append("  返回键退出")
        }
    }

    private fun focusGridFromFilterBar(): Boolean {
        if (displayedMovies.isEmpty()) return false
        grid.visibility = View.VISIBLE
        val focused = grid.requestFocus()
        grid.setSelection(0)
        return focused
    }

    private fun isGridAtTopRow(): Boolean {
        if (displayedMovies.isEmpty()) return true
        val columns = grid.numColumns.takeIf { it > 0 } ?: 1
        val pos = grid.selectedItemPosition
        return pos < columns
    }

    private fun isDpadDirectionKey(keyCode: Int): Boolean = keyCode in setOf(
        KeyEvent.KEYCODE_DPAD_UP,
        KeyEvent.KEYCODE_DPAD_DOWN,
        KeyEvent.KEYCODE_DPAD_LEFT,
        KeyEvent.KEYCODE_DPAD_RIGHT,
    )

    private fun formatBriefMetadata(movie: Movie): String {
        val parts = mutableListOf<String>()
        movie.year?.let { parts.add(it.toString()) }
        movie.categories.firstOrNull()?.let { parts.add(it) }
        return parts.joinToString(" · ")
    }

    private fun formatDetailMetadata(movie: Movie): String {
        val parts = mutableListOf<String>()
        movie.year?.let { parts.add(it.toString()) }
        if (movie.area.isNotBlank()) parts.add(movie.area)
        if (movie.categories.isNotEmpty()) parts.add(movie.categories.joinToString(" / "))
        return parts.joinToString(" · ")
    }

    private fun details(index: Int) {
        val movie = displayedMovies.getOrNull(index) ?: return
        selected = index
        val play = Button(context).apply {
            text = "播放"
            isAllCaps = false
            textSize = 18f
            setTextColor(Color.WHITE)
            setBackgroundResource(R.drawable.bg_focus_button)
            setPadding(dp(22), dp(10), dp(22), dp(10))
            setOnClickListener {
                host.startActivity(MoviePlayerActivity.createMovieIntent(host, movie))
            }
        }
        val metaLine = formatDetailMetadata(movie)
        val panel = LinearLayout(context).apply {
            setPadding(dp(36), dp(32), dp(36), dp(32))
            setBackgroundColor(0xff081322.toInt())
            addView(ImageView(context).apply { load(movie.poster) }, dp(180), dp(270))
            addView(
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(24), 0, 0, 0)
                    addView(label(movie.title, 26f).apply { maxLines = 2 })
                    if (metaLine.isNotEmpty()) {
                        addView(label(metaLine, 15f, ContextCompat.getColor(context, R.color.text_secondary)))
                    }
                    addView(play)
                    addView(com.hometv.app.ui.overlay.favoriteButton(host, com.hometv.app.history.VodFavoriteItem.fromMovie(movie)))
                    addView(
                        ScrollView(context).apply {
                            isFocusable = true
                            addView(label("演员 · ${movie.actors.ifBlank { "暂无" }}\n\n${movie.summary.ifBlank { "暂无简介" }}"))
                        },
                    )
                },
                -1,
                -1,
            )
        }
        setContentView(panel)
        play.requestFocus()
    }

    @Deprecated("兼容 Android 6 遥控器返回键")
    override fun onBackPressed() {
        val index = selected ?: return dismiss()
        selected = null
        setContentView(wall)
        if (displayedMovies.isNotEmpty()) {
            grid.requestFocus()
            grid.setSelection(index.coerceIn(0, displayedMovies.lastIndex))
        } else {
            filterBar.focusResetButton()
        }
    }
}
