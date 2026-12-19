package com.hometv.app.movie

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import androidx.core.content.ContextCompat
import com.hometv.app.R

/**
 * 遥控器友好的片库筛选与排序栏（电影、电视剧海报墙共用）。
 * 风格沿用深色底、白色大字、蓝色焦点边框，支持方向键平滑穿梭与一键重置。
 */
class CatalogFilterBar(
    context: Context,
    private val onStateChanged: (CatalogFilterState) -> Unit,
) : HorizontalScrollView(context) {

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).toInt()

    private val primaryTextColor = ContextCompat.getColor(context, R.color.text_primary)
    private val activeTextColor = ContextCompat.getColor(context, R.color.accent_active)
    private val secondaryTextColor = ContextCompat.getColor(context, R.color.text_secondary)

    private var options: CatalogFilterOptions = CatalogFilterOptions()
    private var currentState: CatalogFilterState = CatalogFilterState()
    private var lastFocusedIndex: Int = 0

    val state: CatalogFilterState
        get() = currentState

    private val categoryButton = createFilterButton { cycleCategory() }
    private val areaButton = createFilterButton { cycleArea() }
    private val yearButton = createFilterButton { cycleYear() }
    private val sortButton = createFilterButton { toggleSortOrder() }
    private val resetButton = createFilterButton { resetFilters() }

    private val buttons: List<Button> = listOf(
        categoryButton,
        areaButton,
        yearButton,
        sortButton,
        resetButton,
    )

    private val row = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(4), 0, dp(8))
    }

    init {
        isFocusable = false
        isHorizontalScrollBarEnabled = false
        isFillViewport = false
        descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS

        buttons.forEachIndexed { index, button ->
            val params = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                if (index > 0) marginStart = dp(10)
            }
            row.addView(button, params)
            button.onFocusChangeListener = OnFocusChangeListener { v, hasFocus ->
                if (hasFocus) {
                    lastFocusedIndex = index
                    ensureVisible(v)
                }
                refreshButtonStyles()
            }
        }
        wireHorizontalFocusIds()
        addView(
            row,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT),
        )
        refreshLabelsAndStyles()
    }

    /** 更新动态汇总出的筛选项并刷新按钮文案。 */
    fun setOptions(newOptions: CatalogFilterOptions) {
        options = newOptions
        refreshLabelsAndStyles()
    }

    /** 外部更新筛选状态（默认不重复触发回调）。 */
    fun setState(newState: CatalogFilterState, notify: Boolean = false) {
        currentState = newState
        refreshLabelsAndStyles()
        if (notify) {
            onStateChanged(currentState)
        }
    }

    /** 将焦点平滑移回筛选栏上次聚焦项（默认为“类型”按钮）。 */
    fun focusLastOrFirst(): Boolean {
        val target = buttons[lastFocusedIndex.coerceIn(0, buttons.lastIndex)]
        ensureVisible(target)
        return target.requestFocus()
    }

    /** 将焦点定位到“重置筛选”按钮，确保空态时可一键恢复。 */
    fun focusResetButton(): Boolean {
        lastFocusedIndex = buttons.lastIndex
        ensureVisible(resetButton)
        return resetButton.requestFocus()
    }

    /** 判断指定视图是否位于本筛选栏内。 */
    fun containsFocus(focused: View?): Boolean {
        if (focused == null) return false
        return buttons.any { it === focused }
    }

    /**
     * 拦截筛选栏内的方向键，保证左右在 5 项内平滑移动、上键不逃逸、下键可控进入海报墙或重置按钮。
     */
    fun handleDpadKey(event: KeyEvent, focused: View?, onMoveDown: () -> Boolean): Boolean {
        val currentIndex = buttons.indexOfFirst { it === focused }
        if (currentIndex < 0) return false
        if (event.action != KeyEvent.ACTION_DOWN) {
            return event.keyCode in setOf(
                KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_DPAD_DOWN,
            )
        }

        return when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                val target = buttons[(currentIndex - 1).coerceAtLeast(0)]
                target.requestFocus()
                ensureVisible(target)
                true
            }

            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                val target = buttons[(currentIndex + 1).coerceAtMost(buttons.lastIndex)]
                target.requestFocus()
                ensureVisible(target)
                true
            }

            KeyEvent.KEYCODE_DPAD_UP -> true

            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (!onMoveDown()) {
                    focusResetButton()
                }
                true
            }

            else -> false
        }
    }

    private fun createFilterButton(onClick: () -> Unit): Button {
        return Button(context).apply {
            id = View.generateViewId()
            isFocusable = true
            isFocusableInTouchMode = true
            isAllCaps = false
            textSize = 16f
            minHeight = dp(44)
            minimumHeight = dp(44)
            minWidth = 0
            minimumWidth = 0
            setPadding(dp(14), dp(8), dp(14), dp(8))
            setBackgroundResource(R.drawable.bg_focus_button)
            setTextColor(Color.WHITE)
            setOnClickListener { onClick() }
        }
    }

    private fun wireHorizontalFocusIds() {
        buttons.forEachIndexed { index, button ->
            button.nextFocusUpId = button.id
            button.nextFocusLeftId = buttons[(index - 1).coerceAtLeast(0)].id
            button.nextFocusRightId = buttons[(index + 1).coerceAtMost(buttons.lastIndex)].id
        }
    }

    private fun cycleCategory() {
        val next = cycleValue(options.categories, currentState.category)
        updateState(currentState.copy(category = next))
    }

    private fun cycleArea() {
        val next = cycleValue(options.areas, currentState.area)
        updateState(currentState.copy(area = next))
    }

    private fun cycleYear() {
        val next = cycleValue(options.years, currentState.year)
        updateState(currentState.copy(year = next))
    }

    private fun toggleSortOrder() {
        val nextSort = if (currentState.sortOrder == CatalogSortOrder.RECENT_UPDATE) {
            CatalogSortOrder.POPULARITY
        } else {
            CatalogSortOrder.RECENT_UPDATE
        }
        updateState(currentState.copy(sortOrder = nextSort))
    }

    private fun resetFilters() {
        updateState(currentState.resetFilters())
    }

    private fun updateState(next: CatalogFilterState) {
        currentState = next
        refreshLabelsAndStyles()
        onStateChanged(currentState)
    }

    private fun <T> cycleValue(values: List<T>, current: T?): T? {
        if (values.isEmpty()) return null
        if (current == null) return values.first()
        val index = values.indexOf(current)
        return if (index in 0 until values.lastIndex) values[index + 1] else null
    }

    private fun refreshLabelsAndStyles() {
        categoryButton.text = "类型：${currentState.category ?: "全部"}"
        areaButton.text = "地区：${currentState.area ?: "全部"}"
        yearButton.text = "年份：${currentState.year?.toString() ?: "全部"}"
        sortButton.text = if (currentState.sortOrder == CatalogSortOrder.RECENT_UPDATE) "排序：豆瓣推荐" else "排序：评分"
        resetButton.text = "重置筛选"
        refreshButtonStyles()
    }

    private fun refreshButtonStyles() {
        applyButtonColor(categoryButton, active = currentState.category != null)
        applyButtonColor(areaButton, active = currentState.area != null)
        applyButtonColor(yearButton, active = currentState.year != null)
        applyButtonColor(sortButton, active = currentState.sortOrder == CatalogSortOrder.POPULARITY)
        resetButton.setTextColor(
            when {
                resetButton.isFocused -> primaryTextColor
                currentState.hasActiveFilters -> primaryTextColor
                else -> secondaryTextColor
            },
        )
    }

    private fun applyButtonColor(button: Button, active: Boolean) {
        button.setTextColor(
            when {
                button.isFocused -> primaryTextColor
                active -> activeTextColor
                else -> primaryTextColor
            },
        )
    }

    private fun ensureVisible(view: View) {
        if (width <= 0) return
        val left = view.left
        val right = view.right
        if (left < scrollX) {
            smoothScrollTo(left, 0)
        } else if (right > scrollX + width) {
            smoothScrollTo(right - width, 0)
        }
    }
}
