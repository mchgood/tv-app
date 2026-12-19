package com.hometv.app.ui.overlay

import android.content.res.ColorStateList
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.widget.ImageViewCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.hometv.app.R
import com.hometv.app.databinding.OverlayFavoritesBinding
import com.hometv.app.model.Channel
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
    private val adapter: FavoritesAdapter
    private val centerKeyDetector = CenterKeyLongPressDetector(scope = scope)

    private var visible: Boolean = false

    init {
        val inflater = LayoutInflater.from(container.context)
        binding = OverlayFavoritesBinding.inflate(inflater, container, true)
        binding.favoritesOverlayRoot.setOnClickListener { onDismiss() }
        binding.favoritesPanel.setOnClickListener { /* 点击面板内部不透传关闭 */ }
        binding.favoritesBrowseAllButton.setOnClickListener { onOpenAllChannels() }

        adapter = FavoritesAdapter(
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

    private class FavoritesAdapter(
        private val onChannelClick: (Int) -> Unit,
    ) : RecyclerView.Adapter<FavoritesAdapter.ViewHolder>() {

        private var items: List<ChannelRowItem> = emptyList()

        fun submit(newItems: List<ChannelRowItem>) {
            items = newItems
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_channel_row, parent, false)
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val item = items[position]
            val context = holder.itemView.context
            holder.numberView.text = item.formattedNumber
            holder.nameView.text = item.channel.name
            holder.itemView.isSelected = item.isFocused
            // 滚动列表聚焦不缩放防抖动
            holder.itemView.scaleX = 1f
            holder.itemView.scaleY = 1f

            val primaryColor = ContextCompat.getColor(context, R.color.text_primary)
            val secondaryColor = ContextCompat.getColor(context, R.color.text_secondary)
            val activeColor = ContextCompat.getColor(context, R.color.accent_active)

            holder.numberView.setTextColor(if (item.isFocused) primaryColor else secondaryColor)
            holder.nameView.setTextColor(
                when {
                    item.isFocused -> primaryColor
                    item.isPlaying -> activeColor
                    else -> primaryColor
                },
            )

            holder.playingIcon.visibility = if (item.isPlaying) View.VISIBLE else View.GONE
            ImageViewCompat.setImageTintList(
                holder.playingIcon,
                ColorStateList.valueOf(if (item.isFocused) primaryColor else activeColor),
            )

            holder.favoriteBadge.visibility = if (item.isFavorite) View.VISIBLE else View.GONE
            holder.favoriteBadge.setTextColor(if (item.isFocused) primaryColor else activeColor)

            holder.itemView.setOnClickListener { onChannelClick(position) }
        }

        override fun getItemCount(): Int = items.size

        class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val numberView: TextView = view.findViewById(R.id.channelNumber)
            val nameView: TextView = view.findViewById(R.id.channelName)
            val playingIcon: ImageView = view.findViewById(R.id.channelPlayingIcon)
            val favoriteBadge: TextView = view.findViewById(R.id.channelFavoriteBadge)
        }
    }
}
