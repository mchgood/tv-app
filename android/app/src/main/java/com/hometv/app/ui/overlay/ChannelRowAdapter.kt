package com.hometv.app.ui.overlay

import android.content.res.ColorStateList
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.widget.ImageViewCompat
import androidx.recyclerview.widget.RecyclerView
import com.hometv.app.R
import com.hometv.app.ui.ElderModePolicy

/**
 * 频道行共用 RecyclerView Adapter：
 * 同时服务于双栏频道列表右栏与“我的收藏”面板，统一展示补零频道号、频道名称、
 * 当前播放图标与收藏星标，且聚焦不缩放防列表抖动。
 */
internal class ChannelRowAdapter(
    private val onChannelClick: (Int) -> Unit,
) : RecyclerView.Adapter<ChannelRowAdapter.ViewHolder>() {

    private var items: List<ChannelRowItem> = emptyList()
    private var elderMode: Boolean = false

    fun submit(newItems: List<ChannelRowItem>) {
        items = newItems
        notifyDataSetChanged()
    }

    fun setElderMode(enabled: Boolean) {
        if (elderMode == enabled) return
        elderMode = enabled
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
        val res = context.resources
        holder.itemView.minimumHeight = res.getDimensionPixelSize(
            if (elderMode) R.dimen.side_item_min_height_elder else R.dimen.side_item_min_height,
        )
        holder.numberView.setTextSize(
            TypedValue.COMPLEX_UNIT_PX,
            ElderModePolicy.scaledSizePx(res.getDimension(R.dimen.text_secondary), elderMode),
        )
        holder.nameView.setTextSize(
            TypedValue.COMPLEX_UNIT_PX,
            ElderModePolicy.scaledSizePx(res.getDimension(R.dimen.text_body), elderMode),
        )
        holder.favoriteBadge.setTextSize(
            TypedValue.COMPLEX_UNIT_PX,
            ElderModePolicy.scaledSizePx(res.getDimension(R.dimen.text_body), elderMode),
        )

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
