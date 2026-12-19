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
import com.hometv.app.databinding.OverlayChannelListBinding
import com.hometv.app.model.Channel
import com.hometv.app.ui.LiveUiState
import com.hometv.app.ui.OverlayLayer
import com.hometv.app.ui.input.CenterKeyLongPressDetector
import kotlinx.coroutines.CoroutineScope

/**
 * 左分类右频道的双栏频道列表独立浮层控制器：
 * - 悬浮于正在播放的直播画面左侧，浏览时原直播持续播放不中断；
 * - 左侧分类：我的收藏、全部频道 + 远端配置原始出现顺序；
 * - 右侧频道：按远端顺序展示补零频道号、名称、当前播放标记及预留收藏星标位；
 * - 方向键左右切栏、上下首尾钳制、焦点清晰且不缩放防抖动；短按确定切台（同台仅关闭），
 *   右栏长按确定（650ms）通过回调预留给票据 04 接入收藏切换。
 */
class ChannelListOverlayController(
    private val container: FrameLayout,
    scope: CoroutineScope,
    private val onChannelSelected: (Channel) -> Unit,
    private val onDismiss: () -> Unit,
    private val onChannelLongPress: ((Channel) -> Unit)? = null,
    private val model: ChannelListModel = ChannelListModel(),
) {
    private val binding: OverlayChannelListBinding
    private val categoryAdapter: CategoryAdapter
    private val channelAdapter: ChannelAdapter
    private val centerKeyDetector = CenterKeyLongPressDetector(scope = scope)

    private var visible: Boolean = false

    init {
        val inflater = LayoutInflater.from(container.context)
        binding = OverlayChannelListBinding.inflate(inflater, container, true)
        binding.channelListOverlayRoot.setOnClickListener { onDismiss() }
        binding.channelListPanel.setOnClickListener { /* 点击面板内部不透传关闭 */ }

        categoryAdapter = CategoryAdapter(
            onCategoryClick = { position ->
                applyState(model.selectCategoryAt(position))
            },
        )
        channelAdapter = ChannelAdapter(
            onChannelClick = { position ->
                handleConfirmResult(model.selectChannelAt(position))
            },
        )

        binding.channelCategoryRecycler.apply {
            layoutManager = LinearLayoutManager(container.context, RecyclerView.VERTICAL, false)
            adapter = categoryAdapter
            itemAnimator = null
        }
        binding.channelItemRecycler.apply {
            layoutManager = LinearLayoutManager(container.context, RecyclerView.VERTICAL, false)
            adapter = channelAdapter
            itemAnimator = null
        }

        container.visibility = View.GONE
    }

    fun render(state: LiveUiState) {
        val shouldShow = state.activeOverlay == OverlayLayer.CHANNEL_LIST
        val channels = state.config?.channels.orEmpty()
        val playingId = state.currentChannel?.id
        val favoriteIds = state.favoriteChannelIds

        if (shouldShow) {
            if (!visible) {
                visible = true
                container.visibility = View.VISIBLE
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
            container.visibility = View.GONE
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

        KeyEvent.KEYCODE_DPAD_LEFT -> {
            centerKeyDetector.cancel()
            applyState(model.moveLeft())
            true
        }

        KeyEvent.KEYCODE_DPAD_RIGHT -> {
            centerKeyDetector.cancel()
            applyState(model.moveRight())
            true
        }

        KeyEvent.KEYCODE_DPAD_CENTER,
        KeyEvent.KEYCODE_ENTER -> {
            if (model.state.focusedColumn == ChannelListColumn.CHANNELS) {
                val targetChannel = model.state.focusedChannel
                centerKeyDetector.onKeyDown(repeatCount = repeatCount) {
                    if (targetChannel != null) {
                        onChannelLongPress?.invoke(targetChannel)
                    }
                }
            } else if (repeatCount == 0) {
                handleConfirmResult(model.confirmFocused())
            }
            true
        }

        else -> false
    }

    private fun handleKeyUp(keyCode: Int): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_CENTER,
        KeyEvent.KEYCODE_ENTER -> {
            if (model.state.focusedColumn == ChannelListColumn.CHANNELS) {
                centerKeyDetector.onKeyUp {
                    handleConfirmResult(model.confirmFocused())
                }
            }
            true
        }

        KeyEvent.KEYCODE_DPAD_UP,
        KeyEvent.KEYCODE_DPAD_DOWN,
        KeyEvent.KEYCODE_DPAD_LEFT,
        KeyEvent.KEYCODE_DPAD_RIGHT -> true

        else -> false
    }

    private fun handleConfirmResult(result: ChannelListConfirmResult) {
        when (result) {
            is ChannelListConfirmResult.SwitchToChannel -> onChannelSelected(result.channel)
            is ChannelListConfirmResult.AlreadyPlaying -> onChannelSelected(result.channel)
            ChannelListConfirmResult.CategorySelected -> applyState(model.state)
            ChannelListConfirmResult.NoOp -> Unit
        }
    }

    private fun applyState(listState: ChannelListState) {
        categoryAdapter.submit(listState.categories)
        channelAdapter.submit(listState.visibleChannels)

        if (listState.visibleChannels.isEmpty()) {
            binding.channelItemRecycler.visibility = View.GONE
            binding.channelEmptyView.visibility = View.VISIBLE
            binding.channelEmptyView.setText(
                if (listState.selectedCategoryId == ChannelListModel.CATEGORY_FAVORITES) {
                    R.string.channel_list_empty_favorites
                } else {
                    R.string.channel_list_empty_channels
                },
            )
        } else {
            binding.channelEmptyView.visibility = View.GONE
            binding.channelItemRecycler.visibility = View.VISIBLE
        }

        if (listState.focusedCategoryIndex in listState.categories.indices) {
            binding.channelCategoryRecycler.scrollToPosition(listState.focusedCategoryIndex)
        }
        if (listState.focusedColumn == ChannelListColumn.CHANNELS &&
            listState.focusedChannelIndex in listState.visibleChannels.indices
        ) {
            binding.channelItemRecycler.scrollToPosition(listState.focusedChannelIndex)
        }
    }

    private class CategoryAdapter(
        private val onCategoryClick: (Int) -> Unit,
    ) : RecyclerView.Adapter<CategoryAdapter.ViewHolder>() {

        private var items: List<ChannelCategoryItem> = emptyList()

        fun submit(newItems: List<ChannelCategoryItem>) {
            items = newItems
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_channel_category, parent, false)
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val item = items[position]
            val context = holder.itemView.context
            holder.titleView.text = item.title
            holder.itemView.isSelected = item.isFocused
            // 滚动列表聚焦不缩放防抖动
            holder.itemView.scaleX = 1f
            holder.itemView.scaleY = 1f

            val textColorRes = when {
                item.isFocused -> R.color.text_primary
                item.isSelected -> R.color.accent_active
                else -> R.color.text_primary
            }
            holder.titleView.setTextColor(ContextCompat.getColor(context, textColorRes))
            holder.itemView.setOnClickListener { onCategoryClick(position) }
        }

        override fun getItemCount(): Int = items.size

        class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val titleView: TextView = view.findViewById(R.id.categoryTitle)
        }
    }

    private class ChannelAdapter(
        private val onChannelClick: (Int) -> Unit,
    ) : RecyclerView.Adapter<ChannelAdapter.ViewHolder>() {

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
