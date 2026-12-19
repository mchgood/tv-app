package com.hometv.app.ui.overlay

import android.graphics.Color
import android.view.Gravity
import android.view.KeyEvent
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.hometv.app.model.Programme
import com.hometv.app.model.ProgrammeGuide

/** 右侧节目单独占导航键，浏览时不更换播放请求。 */
class GuidePanel(private val root: FrameLayout, private val play: (Programme) -> Unit) {
    private val context = root.context
    private val panel = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(0xED102033.toInt())
    }
    private val scroll = ScrollView(context)
    private val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private var rows = emptyList<Programme>()
    private var index = 0

    private fun label(value: String) = TextView(context).apply {
        text = value
        textSize = 21f
        setTextColor(Color.WHITE)
        val pad = (14 * resources.displayMetrics.density).toInt()
        setPadding(pad, pad, pad, pad)
    }

    fun open(name: String, entries: List<Programme>, now: Long) {
        close()
        rows = entries
        index = rows.indexOfFirst { it.end > now }.let { if (it < 0) rows.lastIndex else it }
        panel.addView(label("$name · 今日节目单"))
        for (row in rows) {
            val status = when {
                row.canReplay(now) -> "　确定回看"
                now >= row.start && now < row.end -> "　正在播出"
                else -> ""
            }
            list.addView(label("${ProgrammeGuide.time(row.start)}　${row.title}$status"))
        }
        scroll.addView(list)
        panel.addView(scroll)
        root.addView(panel, FrameLayout.LayoutParams(root.width.coerceAtLeast(context.resources.displayMetrics.widthPixels) / 2, -1, Gravity.END))
        highlight()
    }

    private fun highlight() {
        val view = list.getChildAt(index)
        view.setBackgroundColor(0xFF136DA6.toInt())
        view.post { scroll.scrollTo(0, view.top - scroll.height / 3) }
    }

    fun close() {
        root.removeView(panel)
        panel.removeAllViews()
        scroll.removeAllViews()
        list.removeAllViews()
        rows = emptyList()
    }

    fun dispatch(event: KeyEvent): Boolean {
        if (rows.isEmpty()) return false
        if (event.action != KeyEvent.ACTION_DOWN) return true
        when (event.keyCode) {
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_DPAD_LEFT -> close()
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                list.getChildAt(index).setBackgroundColor(Color.TRANSPARENT)
                val delta = if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP) -1 else 1
                index = (index + delta).coerceIn(rows.indices)
                highlight()
            }
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_DPAD_CENTER -> {
                val row = rows[index]
                if (event.repeatCount == 0 && row.canReplay(System.currentTimeMillis() / 1000)) {
                    close()
                    play(row)
                }
            }
        }
        return true
    }
}
