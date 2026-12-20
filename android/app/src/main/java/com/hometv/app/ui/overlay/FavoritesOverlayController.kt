package com.hometv.app.ui.overlay

import android.util.TypedValue
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.hometv.app.R
import com.hometv.app.databinding.OverlayFavoritesBinding
import com.hometv.app.model.Channel
import com.hometv.app.ui.ElderModePolicy
import com.hometv.app.ui.LiveUiState
import com.hometv.app.ui.OverlayLayer
import com.hometv.app.ui.input.CenterKeyLongPressDetector
import kotlinx.coroutines.CoroutineScope

/**
 * 我的收藏独立浮层控制器：
 * - 悬浮于直播画面左侧，浏览与取消收藏期间原直播持续播放不中断；
 * - 展示顺序、补零频道号、播放图标与收藏星标 ★ 与双栏频道列表“我的收藏”分类保持一致；
 * - 支持短按确定选台播放、长按确定（650ms）取消收藏并拦截短按；
 * - 清空收藏进入空态时展示清晰中文提示，并将焦点自动落在“查看全部频道”按钮上，杜绝焦点丢失。
 */
class FavoritesOverlayController(
    private val container: FrameLayout,
    scope: CoroutineScope,
    private val onChannelSelected: (Channel) -> Unit,
    private val onChannelLongPress: (Channel) -> Unit,
    private val onOpenAllChannels: () -> Unit,
    private val onDismiss: () -> Unit,
    private val model: FavoritesPanelModel = FavoritesPanelModel(),
) {
    private val binding: OverlayFavoritesBinding
    private val adapter: ChannelRowAdapter
    private val centerKeyDetector = CenterKeyLongPressDetector(scope = scope)

    private val baseTitleTextPx: Float
    private val baseBodyTextPx: Float
    private val baseFooterTextPx: Float
    private val basePanelWidthPx: Int
    private val elderPanelWidthPx: Int

    private var visible: Boolean = false
    private var elderModeApplied: Boolean? = null

    init {
        val inflater = LayoutInflater.from(container.context)
        binding = OverlayFavoritesBinding.inflate(inflater, container, true)
        binding.favoritesOverlayRoot.setOnClickListener { onDismiss() }
        binding.favoritesPanel.setOnClickListener { /* 点击面板内部不透传关闭 */ }
        binding.favoritesBrowseAllButton.setOnClickListener { onOpenAllChannels() }

        val res = container.resources
        baseTitleTextPx = res.getDimension(R.dimen.text_panel_title)
        baseBodyTextPx = res.getDimension(R.dimen.text_body)
        baseFooterTextPx = res.getDimension(R.dimen.text_hint)
        basePanelWidthPx = res.getDimensionPixelSize(R.dimen.favorites_panel_width)
        elderPanelWidthPx = res.getDimensionPixelSize(R.dimen.favorites_panel_width_elder)

        adapter = ChannelRowAdapter(
            onChannelClick = { position ->
                handleConfirmResult(model.selectChannelAt(position))
            },
        )
        binding.favoritesRecycler.apply {
            layoutManager = LinearLayoutManager(container.context, RecyclerView.VERTICAL, false)
            adapter = this@FavoritesOverlayController.adapter
            itemAnimator = null
        }

        binding.favoritesOverlayRoot.visibility = View.GONE
    }

    fun render(state: LiveUiState) {
        val shouldShow = state.activeOverlay == OverlayLayer.FAVORITES
        val channels = state.config?.channels.orEmpty()
        val playingId = state.currentChannel?.id
        val favoriteIds = state.favoriteChannelIds
        applyElderStyleIfNeeded(state.elderMode)

        if (shouldShow) {
            if (!visible) {
                visible = true
                container.visibility = View.VISIBLE
                binding.favoritesOverlayRoot.visibility = View.VISIBLE
                applyState(
                    model.open(
                        channels = channels,
                        playingChannelId = playingId,
                        favoriteChannelIds = favoriteIds,
                    ),
                )
            } else {
                applyState(
                    model.updateData(
                        channels = channels,
                        playingChannelId = playingId,
                        favoriteChannelIds = favoriteIds,
                    ),
                )
            }
        } else if (visible) {
            visible = false
            centerKeyDetector.cancel()
            binding.favoritesOverlayRoot.visibility = View.GONE
            if (!hasVisibleSibling()) {
                container.visibility = View.GONE
            }
        }
    }

    fun isVisible(): Boolean = visible

    private fun applyElderStyleIfNeeded(elderMode: Boolean) {
        if (elderModeApplied == elderMode) return
        elderModeApplied = elderMode

        binding.favoritesPanelTitle.setTextSize(
            TypedValue.COMPLEX_UNIT_PX,
            ElderModePolicy.scaledSizePx(baseTitleTextPx, elderMode),
        )
        val bodyPx = ElderModePolicy.scaledSizePx(baseBodyTextPx, elderMode)
        binding.favoritesEmptyMessage.setTextSize(TypedValue.COMPLEX_UNIT_PX, bodyPx)
        binding.favoritesBrowseAllButton.setTextSize(TypedValue.COMPLEX_UNIT_PX, bodyPx)
        binding.favoritesFooterHint.setTextSize(
            TypedValue.COMPLEX_UNIT_PX,
            ElderModePolicy.scaledSizePx(baseFooterTextPx, elderMode),
        )
        binding.favoritesFooterHint.text = ElderModePolicy.favoritesFooterHint(elderMode)

        val panelWidth = if (elderMode) elderPanelWidthPx else basePanelWidthPx
        binding.favoritesPanel.layoutParams?.let { params ->
            if (params.width != panelWidth) {
                params.width = panelWidth
                binding.favoritesPanel.layoutParams = params
            }
        }
        adapter.setElderMode(elderMode)
    }

    fun cancelPendingGestures() {
        centerKeyDetector.cancel()
    }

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
            centerKeyDetector.cancel()
            applyState(model.moveUp())
            true
        }

        KeyEvent.KEYCODE_DPAD_DOWN -> {
            centerKeyDetector.cancel()
            applyState(model.moveDown())
            true
        }

        KeyEvent.KEYCODE_DPAD_LEFT,
        KeyEvent.KEYCODE_DPAD_RIGHT -> {
            centerKeyDetector.cancel()
            true
        }

        KeyEvent.KEYCODE_DPAD_CENTER,
        KeyEvent.KEYCODE_ENTER -> {
            val targetChannel = model.state.focusedChannel
            centerKeyDetector.onKeyDown(repeatCount = repeatCount) {
                if (targetChannel != null) {
                    onChannelLongPress(targetChannel)
                }
            }
            true
        }

        else -> false
    }

    private fun handleKeyUp(keyCode: Int): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_CENTER,
        KeyEvent.KEYCODE_ENTER -> {
            centerKeyDetector.onKeyUp {
                handleConfirmResult(model.confirmFocused())
            }
            true
        }

        KeyEvent.KEYCODE_DPAD_UP,
        KeyEvent.KEYCODE_DPAD_DOWN,
        KeyEvent.KEYCODE_DPAD_LEFT,
        KeyEvent.KEYCODE_DPAD_RIGHT -> true

        else -> false
    }

    private fun handleConfirmResult(result: FavoritesConfirmResult) {
        when (result) {
            is FavoritesConfirmResult.SwitchToChannel -> onChannelSelected(result.channel)
            is FavoritesConfirmResult.AlreadyPlaying -> onChannelSelected(result.channel)
            FavoritesConfirmResult.OpenAllChannels -> onOpenAllChannels()
            FavoritesConfirmResult.NoOp -> Unit
        }
    }

    private fun applyState(panelState: FavoritesPanelState) {
        adapter.submit(panelState.items)
        if (panelState.items.isEmpty()) {
            binding.favoritesRecycler.visibility = View.GONE
            binding.favoritesEmptyContainer.visibility = View.VISIBLE
            binding.favoritesBrowseAllButton.isSelected = panelState.isEmptyActionFocused
            if (panelState.isEmptyActionFocused) {
                binding.favoritesBrowseAllButton.requestFocus()
            }
        } else {
            binding.favoritesEmptyContainer.visibility = View.GONE
            binding.favoritesBrowseAllButton.isSelected = false
            binding.favoritesRecycler.visibility = View.VISIBLE
            if (panelState.focusedIndex in panelState.items.indices) {
                binding.favoritesRecycler.scrollToPosition(panelState.focusedIndex)
            }
        }
    }

    private fun hasVisibleSibling(): Boolean {
        for (idx in 0 until container.childCount) {
            val child = container.getChildAt(idx)
            if (child !== binding.favoritesOverlayRoot && child.visibility == View.VISIBLE) {
                return true
            }
        }
        return false
    }
}
