package com.hometv.app.movie

import android.app.Dialog
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.*
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import coil.load
import com.hometv.app.model.CatalogSource
import kotlinx.coroutines.*

/** 浏览期间保留直播，只有明确选择播放时才交给全屏点播。 */
class MovieDialog(
    private val host: ComponentActivity,
    private val sources: List<CatalogSource>,
) : Dialog(host, android.R.style.Theme_Material_NoActionBar_Fullscreen) {
    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()
    private fun label(value: String, size: Float = 17f) = TextView(context).apply {
        text = value
        textSize = size
        setTextColor(Color.WHITE)
        setPadding(dp(8), dp(6), dp(8), dp(6))
    }

    private val movies = mutableListOf<Movie>()
    private val status = label("电影 · 正在读取片库")
    private val wall = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(0xff081322.toInt())
        setPadding(dp(24), dp(16), dp(24), dp(16))
        addView(status)
    }
    private val covers = object : BaseAdapter() {
        override fun getCount() = movies.size
        override fun getItem(position: Int) = movies[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
            val movie = getItem(position)
            val card = recycled as? LinearLayout ?: LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(5), dp(5), dp(5), dp(5))
                addView(ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }, -1, dp(169))
                addView(label("").apply { maxLines = 1 })
            }
            (card.getChildAt(0) as ImageView).load(movie.poster)
            (card.getChildAt(1) as TextView).text = movie.title
            return card
        }
    }
    private val grid = GridView(context).apply {
        numColumns = GridView.AUTO_FIT
        columnWidth = dp(125)
        horizontalSpacing = dp(12)
        verticalSpacing = dp(12)
        selector = ColorDrawable(0xff1768bf.toInt())
        adapter = covers
        setOnItemClickListener { _, _, index, _ -> details(index) }
    }
    private var selected: Int? = null

    init {
        wall.addView(grid, -1, -1)
        setContentView(wall)
        val job = host.lifecycleScope.launch {
            var pending = sources.size
            val failed = mutableListOf<String>()
            sources.forEach { source ->
                launch {
                    val items = withContext(Dispatchers.IO) {
                        try { MovieReader.read(source) } catch (_: Exception) { emptyList() }
                    }
                    pending--
                    if (items.isEmpty()) failed.add(source.name.ifBlank { source.id })
                    val first = movies.isEmpty()
                    movies.addAll(items)
                    covers.notifyDataSetChanged()
                    if (first && movies.isNotEmpty()) {
                        grid.requestFocus()
                        grid.setSelection(0)
                    }
                    status.text = buildString {
                        append("电影 · ${movies.size} 部")
                        if (pending > 0) append("  正在读取…")
                        if (failed.isNotEmpty()) append("  片库不可用或暂无影片 · ${failed.joinToString("、")}")
                        append("  返回键退出")
                    }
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

    private fun details(index: Int) {
        selected = index
        val movie = movies[index]
        val play = Button(context).apply {
            text = "播放"
            setOnClickListener {
                host.startActivity(Intent(host, MoviePlayerActivity::class.java).putExtra("url", movie.url))
            }
        }
        val panel = LinearLayout(context).apply {
            setPadding(dp(36), dp(32), dp(36), dp(32))
            setBackgroundColor(0xff081322.toInt())
            addView(ImageView(context).apply { load(movie.poster) }, dp(180), dp(270))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(24), 0, 0, 0)
                addView(label(movie.title, 26f).apply { maxLines = 2 })
                addView(play)
                addView(ScrollView(context).apply {
                    isFocusable = true
                    addView(label("演员 · ${movie.actors.ifBlank { "暂无" }}\n\n${movie.summary.ifBlank { "暂无简介" }}"))
                })
            }, -1, -1)
        }
        setContentView(panel)
        play.requestFocus()
    }

    @Deprecated("兼容 Android 6 遥控器返回键")
    override fun onBackPressed() {
        val index = selected ?: return dismiss()
        selected = null
        setContentView(wall)
        grid.requestFocus()
        grid.setSelection(index)
    }
}
