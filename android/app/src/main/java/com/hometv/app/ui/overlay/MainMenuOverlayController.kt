package com.hometv.app.ui.overlay

import android.util.TypedValue
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.DrawableRes
import com.hometv.app.R
import com.hometv.app.databinding.OverlayMainMenuBinding
import com.hometv.app.ui.ElderModePolicy
import com.hometv.app.ui.LiveUiState
import com.hometv.app.ui.OverlayLayer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 左侧主菜单独立浮层控制器：
 * - 悬浮于正在播放的直播画面左侧，不暂停、不中断直播；
 * - 按原型顺序展示固定 7 项：电视直播、电影、电视剧、搜索、我的收藏、观看历史、设置；
 * - 上下键在 7 项内移动焦点且首尾无死角，确定键触发，右键/左键或返回键关闭回到直播。
 */
class MainMenuOverlayController(
    private val container: FrameLayout,
    private val onItemSelected: (MainMenuItem) -> Unit,
    private val onDismiss: () -> Unit,
    private val clockFormatter: () -> String = {
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
    },
) {
    private val binding: OverlayMainMenuBinding
    private val itemViews: List<View>
    private val itemLabelViews: List<TextView>
    private val baseItemTextPx: Float
    private val baseFooterTextPx: Float
    private val basePanelWidthPx: Int
    private val elderPanelWidthPx: Int
    private val baseItemMinHeightPx: Int
    private val elderItemMinHeightPx: Int
    private var visibleIndices: List<Int> = MainMenuItem.entries.indices.toList()
    private var focusedIndex: Int = 0
    private var visible: Boolean = false
    private var elderModeApplied: Boolean? = null
    private var updateBadgeAvailable: Boolean = false

    init {
        val inflater = LayoutInflater.from(container.context)
        binding = OverlayMainMenuBinding.inflate(inflater, container, true)
        binding.mainMenuOverlayRoot.setOnClickListener { onDismiss() }
        binding.mainMenuPanel.setOnClickListener { /* 点击面板内部不透传关闭 */ }

        val res = container.resources
        baseItemTextPx = res.getDimension(R.dimen.text_body)
        baseFooterTextPx = res.getDimension(R.dimen.text_hint)
        basePanelWidthPx = res.getDimensionPixelSize(R.dimen.side_panel_width)
        elderPanelWidthPx = res.getDimensionPixelSize(R.dimen.side_panel_width_elder)
        baseItemMinHeightPx = res.getDimensionPixelSize(R.dimen.side_item_min_height)
        elderItemMinHeightPx = res.getDimensionPixelSize(R.dimen.side_item_min_height_elder)

        val labels = mutableListOf<TextView>()
        itemViews = MainMenuItem.entries.mapIndexed { index, item ->
            val row = inflater.inflate(R.layout.item_main_menu, binding.mainMenuItemsContainer, false)
            row.findViewById<ImageView>(R.id.menuItemIcon).setImageResource(iconResFor(item))
            val labelView = row.findViewById<TextView>(R.id.menuItemLabel)
            labelView.text = item.title
            labels.add(labelView)
            row.setOnClickListener {
                updateFocus(index)
                onItemSelected(item)
            }
            row.setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus && visible && focusedIndex != index) {
                    updateFocus(index, requestViewFocus = false)
                }
            }
            binding.mainMenuItemsContainer.addView(row)
            row
        }
        itemLabelViews = labels
        container.visibility = View.GONE
    }

    fun render(state: LiveUiState) {
        val elderMode = state.elderMode
        applyElderStyleIfNeeded(elderMode)

        val visibleMenuItems = ElderModePolicy.visibleMainMenuItems(state.config?.features)
        val nextVisibleIndices = visibleMenuItems.map { it.ordinal }
        visibleIndices = nextVisibleIndices.ifEmpty { listOf(0) }
        itemViews.forEachIndexed { idx, view ->
            view.visibility = if (idx in visibleIndices) View.VISIBLE else View.GONE
        }
        if (focusedIndex !in visibleIndices) {
            focusedIndex = visibleIndices.first()
        }

        val shouldShow = state.activeOverlay == OverlayLayer.MAIN_MENU
        if (shouldShow) {
            binding.mainMenuFooterHint.text = ElderModePolicy.mainMenuFooterHint(
                elderMode = elderMode,
                clockText = clockFormatter(),
            )
            if (!visible) {
                visible = true
                container.visibility = View.VISIBLE
                updateFocus(visibleIndices.first())
            } else {
                updateFocus(focusedIndex, requestViewFocus = false)
            }
        } else if (visible) {
            visible = false
            container.visibility = View.GONE
        }
    }

    fun showUpdate(available: Boolean) {
        updateBadgeAvailable = available
        updateSettingsBadgeLabel(elderMode = elderModeApplied == true)
    }

    private fun applyElderStyleIfNeeded(elderMode: Boolean) {
        if (elderModeApplied == elderMode) return
        elderModeApplied = elderMode

        val itemTextPx = ElderModePolicy.scaledSizePx(baseItemTextPx, elderMode)
        val footerTextPx = ElderModePolicy.scaledSizePx(baseFooterTextPx, elderMode)
        val itemMinHeight = if (elderMode) elderItemMinHeightPx else baseItemMinHeightPx
        val panelWidth = if (elderMode) elderPanelWidthPx else basePanelWidthPx

        binding.mainMenuPanel.layoutParams?.let { params ->
            if (params.width != panelWidth) {
                params.width = panelWidth
                binding.mainMenuPanel.layoutParams = params
            }
        }
        itemViews.forEach { row ->
            row.minimumHeight = itemMinHeight
        }
        itemLabelViews.forEach { label ->
            label.setTextSize(TypedValue.COMPLEX_UNIT_PX, itemTextPx)
        }
        binding.mainMenuFooterHint.setTextSize(TypedValue.COMPLEX_UNIT_PX, footerTextPx)
        updateSettingsBadgeLabel(elderMode)
    }

    private fun updateSettingsBadgeLabel(elderMode: Boolean) {
        val showBadge = updateBadgeAvailable && !ElderModePolicy.shouldHideAdvancedSettings(elderMode)
        itemLabelViews[MainMenuItem.SETTINGS.ordinal].text =
            if (showBadge) "设置 · 有新版" else MainMenuItem.SETTINGS.title
    }

    fun isVisible(): Boolean = visible

    fun visibleItems(): List<MainMenuItem> = visibleIndices.map { MainMenuItem.entries[it] }

    fun getFocusedItem(): MainMenuItem = MainMenuItem.entries[focusedIndex]

    fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!visible) return false
        val keyCode = event.keyCode
        return when (event.action) {
            KeyEvent.ACTION_DOWN -> handleKeyDown(keyCode, event.repeatCount)
            KeyEvent.ACTION_UP -> handleKeyUp(keyCode)
            else -> false
        }
    }

    private fun handleKeyDown(keyCode: Int, repeatCount: Int): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_UP -> {
            val pos = visibleIndices.indexOf(focusedIndex).coerceAtLeast(0)
            updateFocus(visibleIndices[(pos - 1).coerceAtLeast(0)])
            true
        }

        KeyEvent.KEYCODE_DPAD_DOWN -> {
            val pos = visibleIndices.indexOf(focusedIndex).coerceAtLeast(0)
            updateFocus(visibleIndices[(pos + 1).coerceAtMost(visibleIndices.lastIndex)])
            true
        }

        KeyEvent.KEYCODE_DPAD_RIGHT,
        KeyEvent.KEYCODE_DPAD_LEFT -> {
            if (repeatCount == 0) {
                onDismiss()
            }
            true
        }

        KeyEvent.KEYCODE_DPAD_CENTER,
        KeyEvent.KEYCODE_ENTER -> {
            if (repeatCount == 0) {
                onItemSelected(MainMenuItem.entries[focusedIndex])
            }
            true
        }

        else -> false
    }

    private fun handleKeyUp(keyCode: Int): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_UP,
        KeyEvent.KEYCODE_DPAD_DOWN,
        KeyEvent.KEYCODE_DPAD_LEFT,
        KeyEvent.KEYCODE_DPAD_RIGHT,
        KeyEvent.KEYCODE_DPAD_CENTER,
        KeyEvent.KEYCODE_ENTER -> true

        else -> false
    }

    private fun updateFocus(targetIndex: Int, requestViewFocus: Boolean = true) {
        if (itemViews.isEmpty()) return
        focusedIndex = targetIndex.coerceIn(0, itemViews.lastIndex)
        itemViews.forEachIndexed { idx, view ->
            val selected = idx == focusedIndex
            view.isSelected = selected
            // 侧栏滚动列表项聚焦不缩放，防止裁切与抖动
            view.scaleX = 1f
            view.scaleY = 1f
        }
        val targetView = itemViews[focusedIndex]
        if (requestViewFocus) {
            targetView.requestFocus()
        }
        binding.mainMenuScrollView.post {
            val top = targetView.top
            val bottom = targetView.bottom
            val scrollY = binding.mainMenuScrollView.scrollY
            val height = binding.mainMenuScrollView.height
            if (height > 0) {
                if (top < scrollY) {
                    binding.mainMenuScrollView.scrollTo(0, top)
                } else if (bottom > scrollY + height) {
                    binding.mainMenuScrollView.scrollTo(0, bottom - height)
                }
            }
        }
    }

    @DrawableRes
    private fun iconResFor(item: MainMenuItem): Int = when (item) {
        MainMenuItem.LIVE_TV -> R.drawable.ic_menu_tv
        MainMenuItem.MOVIES -> R.drawable.ic_menu_film
        MainMenuItem.SERIES -> R.drawable.ic_menu_clapperboard
        MainMenuItem.SEARCH -> R.drawable.ic_menu_search
        MainMenuItem.FAVORITES -> R.drawable.ic_menu_star
        MainMenuItem.HISTORY -> R.drawable.ic_menu_history
        MainMenuItem.SETTINGS -> R.drawable.ic_menu_settings
    }
}
