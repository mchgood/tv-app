package com.hometv.app.ui.overlay

import android.app.AlertDialog
import android.view.KeyEvent
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.hometv.app.AppContainer
import com.hometv.app.HomeTvApplication
import com.hometv.app.history.*
import com.hometv.app.movie.MoviePlayerActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal sealed interface WatchHistoryConfirmResult {
    data class ResumeRecord(val record: WatchHistoryRecord) : WatchHistoryConfirmResult
    object ClearAllHistory : WatchHistoryConfirmResult
    object BackToLive : WatchHistoryConfirmResult
}

internal data class HistoryFocus(
    val items: List<WatchHistoryRecord>,
    val focusedIndex: Int = 0,
    val isClearButtonFocused: Boolean = false,
) {
    val focusedRecord get() = items.getOrNull(focusedIndex)
    val isEmptyActionFocused get() = items.isEmpty()
}

internal class WatchHistoryPanelModel {
    var state = HistoryFocus(emptyList())
        private set
    fun open(items: List<WatchHistoryRecord>) = HistoryFocus(items).also { state = it }
    fun updateData(items: List<WatchHistoryRecord>) = open(items)
    fun moveRight() = state.copy(isClearButtonFocused = state.items.isNotEmpty()).also { state = it }
    fun moveLeft() = state.copy(isClearButtonFocused = false).also { state = it }
    fun moveUp() = if (state.focusedIndex == 0) moveRight() else
        state.copy(focusedIndex = state.focusedIndex - 1).also { state = it }
    fun moveDown() = if (state.isClearButtonFocused || state.focusedIndex >= state.items.lastIndex) moveLeft() else
        state.copy(focusedIndex = state.focusedIndex + 1).also { state = it }
    fun confirmFocused() = when {
        state.isClearButtonFocused -> WatchHistoryConfirmResult.ClearAllHistory
        state.isEmptyActionFocused -> WatchHistoryConfirmResult.BackToLive
        else -> WatchHistoryConfirmResult.ResumeRecord(state.items[state.focusedIndex])
    }
}

internal fun favoriteButton(host: ComponentActivity, item: VodFavoriteItem) = Button(host).apply {
    val store = (host.application as? HomeTvApplication)?.appContainer?.vodFavoritesStore
    fun render(saved: Boolean) { text = if (saved) "取消收藏" else "收藏" }
    render(false)
    if (store != null) {
        host.lifecycleScope.launch { render(store.isFavorite(item.workId)) }
        setOnClickListener {
            host.lifecycleScope.launch {
                try { render(store.toggleFavorite(item)) } catch (_: java.io.IOException) {
                    Toast.makeText(host, "收藏保存失败", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}

internal fun showLibrary(host: ComponentActivity, stores: AppContainer, allowed: (VodMediaType, String) -> Boolean) {
    val list = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
    val dialog = AlertDialog.Builder(host).setTitle("观看历史 · 仅存本机")
        .setView(ScrollView(host).apply { addView(list) }).create()
    val model = WatchHistoryPanelModel()
    fun action(label: String, run: () -> Unit) = Button(host).apply {
        text = label
        setOnClickListener { run() }
        list.addView(this)
    }
    fun play(record: WatchHistoryRecord) {
        val intent = if (allowed(record.mediaType, record.title)) MoviePlayerActivity.createResumeIntent(host, record) else null
        if (intent == null) Toast.makeText(host, "当前作品不可用", Toast.LENGTH_SHORT).show()
        else {
            dialog.dismiss()
            host.startActivity(intent)
        }
    }
    fun render(favorites: Boolean) {
        host.lifecycleScope.launch {
            val records = stores.watchHistoryStore.getRecords()
            val saved = stores.vodFavoritesStore.getFavorites()
            if (!dialog.isShowing) return@launch
            list.removeAllViews()
            dialog.setTitle(if (favorites) "影视收藏" else "观看历史 · 仅存本机")
            action(if (favorites) "观看历史" else "影视收藏") { render(!favorites) }
            action("清理缓存") {
                host.lifecycleScope.launch {
                    withContext(Dispatchers.IO) { LocalCacheCleaner.clearAppCache(host) }
                    Toast.makeText(host, "已清理缓存", Toast.LENGTH_SHORT).show()
                }
            }
            if (favorites) {
                saved.forEach { item ->
                    action("${item.title} · ${item.formatMetadata()}") {
                        play(records.firstOrNull { it.workId == item.workId } ?: WatchHistoryRecord(
                            workId = item.workId, mediaType = item.mediaType, title = item.title,
                            year = item.year, poster = item.poster, actors = item.actors, summary = item.summary,
                            playUrl = item.playUrl, seriesSnapshot = item.seriesSnapshot,
                        ))
                    }
                    list.addView(favoriteButton(host, item))
                }
                action(if (saved.isEmpty()) "暂无影视收藏 · 返回直播" else "返回直播") { dialog.dismiss() }
                return@launch
            }
            model.open(records)
            if (records.isEmpty()) {
                action("暂无观看历史 · 返回直播") { dialog.dismiss() }.requestFocus()
                return@launch
            }
            val clear = action("清空观看历史") {
                AlertDialog.Builder(host).setMessage("清空本机观看历史？")
                    .setNegativeButton("取消", null).setPositiveButton("清空") { _, _ ->
                        host.lifecycleScope.launch {
                            stores.watchHistoryStore.clearAll()
                            render(false)
                        }
                    }.show()
            }
            val rows = records.map { record -> action("${record.title} · ${record.formatSubtitle()}") { play(record) } }
            rows.forEachIndexed { i, row ->
                row.setOnKeyListener { _, key, event ->
                    if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                    when (key) {
                        KeyEvent.KEYCODE_DPAD_RIGHT -> model.moveRight()
                        KeyEvent.KEYCODE_DPAD_UP -> model.moveUp()
                        KeyEvent.KEYCODE_DPAD_DOWN -> model.moveDown()
                        else -> return@setOnKeyListener false
                    }
                    if (model.state.isClearButtonFocused) clear.requestFocus() else rows[model.state.focusedIndex].requestFocus()
                    true
                }
                row.setOnFocusChangeListener { _, focused ->
                    if (focused && model.state.focusedIndex != i) {
                        model.open(records)
                        repeat(i) { model.moveDown() }
                    }
                    if (focused) model.moveLeft()
                }
            }
            clear.setOnKeyListener { _, key, event ->
                event.action == KeyEvent.ACTION_DOWN && (key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_DOWN) &&
                    rows[model.moveLeft().focusedIndex].requestFocus()
            }
            rows.first().requestFocus()
        }
    }
    dialog.show()
    render(false)
}
