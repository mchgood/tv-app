package com.hometv.app.ui.overlay

import com.hometv.app.model.Channel

/**
 * 双栏频道列表当前焦点所在栏位。
 */
enum class ChannelListColumn {
    CATEGORIES,
    CHANNELS,
}

/**
 * 左侧分类项展示模型。
 */
data class ChannelCategoryItem(
    val id: String,
    val title: String,
    val isSelected: Boolean,
    val isFocused: Boolean,
)

/**
 * 右侧频道项展示模型（按远端顺序，含补零频道号、当前播放标记与收藏星标位）。
 */
data class ChannelRowItem(
    val channel: Channel,
    val formattedNumber: String,
    val isPlaying: Boolean,
    val isFavorite: Boolean,
    val isFocused: Boolean,
)

/**
 * 双栏频道列表不可变状态快照。
 */
data class ChannelListState(
    val categories: List<ChannelCategoryItem> = emptyList(),
    val visibleChannels: List<ChannelRowItem> = emptyList(),
    val selectedCategoryId: String = ChannelListModel.CATEGORY_ALL,
    val focusedColumn: ChannelListColumn = ChannelListColumn.CATEGORIES,
    val focusedCategoryIndex: Int = 0,
    val focusedChannelIndex: Int = -1,
) {
    val focusedChannel: Channel?
        get() = if (focusedColumn == ChannelListColumn.CHANNELS) {
            visibleChannels.getOrNull(focusedChannelIndex)?.channel
        } else {
            null
        }
}

/**
 * 确定键触发结果。
 */
sealed interface ChannelListConfirmResult {
    data class SwitchToChannel(val channel: Channel) : ChannelListConfirmResult
    data class AlreadyPlaying(val channel: Channel) : ChannelListConfirmResult
    data object CategorySelected : ChannelListConfirmResult
    data object NoOp : ChannelListConfirmResult
}

/**
 * 双栏频道列表纯逻辑状态器：
 * - 左侧分类：固定“我的收藏”、“全部频道”，随后按远端配置首次出现顺序排列各 group；
 * - 右侧频道：严格按远端配置原始顺序展示补零频道号、名称、当前播放标记与收藏星标；
 * - 焦点规则：方向键左右切栏、上下首尾钳制、空分类按右键不逃逸，彻底杜绝焦点死角。
 */
class ChannelListModel {

    private var allChannels: List<Channel> = emptyList()
    private var playingChannelId: String? = null
    private var favoriteChannelIds: Set<String> = emptySet()

    private var categorySpecs: List<CategorySpec> = emptyList()
    private var selectedCategoryIndex: Int = 0
    private var focusedColumn: ChannelListColumn = ChannelListColumn.CATEGORIES
    private var focusedChannelIndex: Int = -1

    var state: ChannelListState = ChannelListState()
        private set

    fun open(
        channels: List<Channel>,
        playingChannelId: String?,
        favoriteChannelIds: Set<String> = emptySet(),
        initialCategoryId: String = CATEGORY_ALL,
    ): ChannelListState {
        this.allChannels = channels
        this.playingChannelId = playingChannelId
        this.favoriteChannelIds = favoriteChannelIds
        this.categorySpecs = buildCategorySpecs(channels)

        val targetCatIndex = categorySpecs.indexOfFirst { it.id == initialCategoryId }
            .takeIf { it >= 0 }
            ?: categorySpecs.indexOfFirst { it.id == CATEGORY_ALL }.coerceAtLeast(0)

        selectedCategoryIndex = targetCatIndex
        val filtered = filterChannels(categorySpecs.getOrNull(selectedCategoryIndex))
        if (filtered.isNotEmpty()) {
            focusedColumn = ChannelListColumn.CHANNELS
            focusedChannelIndex = resolveDefaultChannelIndex(filtered, playingChannelId)
        } else {
            focusedColumn = ChannelListColumn.CATEGORIES
            focusedChannelIndex = -1
        }
        return rebuildState()
    }

    /**
     * 当远端配置、当前播放频道或收藏集合发生变化时同步列表并保障焦点不悬空。
     */
    fun updateData(
        channels: List<Channel>,
        playingChannelId: String?,
        favoriteChannelIds: Set<String>,
    ): ChannelListState {
        val currentCategoryId = categorySpecs.getOrNull(selectedCategoryIndex)?.id ?: CATEGORY_ALL
        val previousFocusedChannelId = state.focusedChannel?.id

        this.allChannels = channels
        this.playingChannelId = playingChannelId
        this.favoriteChannelIds = favoriteChannelIds
        this.categorySpecs = buildCategorySpecs(channels)

        selectedCategoryIndex = categorySpecs.indexOfFirst { it.id == currentCategoryId }
            .takeIf { it >= 0 }
            ?: categorySpecs.indexOfFirst { it.id == CATEGORY_ALL }.coerceAtLeast(0)

        val filtered = filterChannels(categorySpecs.getOrNull(selectedCategoryIndex))
        if (filtered.isEmpty()) {
            focusedColumn = ChannelListColumn.CATEGORIES
            focusedChannelIndex = -1
        } else if (focusedColumn == ChannelListColumn.CHANNELS) {
            val retained = previousFocusedChannelId?.let { id ->
                filtered.indexOfFirst { it.id == id }
            } ?: -1
            focusedChannelIndex = when {
                retained >= 0 -> retained
                focusedChannelIndex in filtered.indices -> focusedChannelIndex
                else -> filtered.lastIndex
            }
        } else {
            focusedChannelIndex = resolveDefaultChannelIndex(filtered, playingChannelId)
        }
        return rebuildState()
    }

    fun moveUp(): ChannelListState {
        if (categorySpecs.isEmpty()) return state
        when (focusedColumn) {
            ChannelListColumn.CATEGORIES -> {
                val nextIndex = (selectedCategoryIndex - 1).coerceAtLeast(0)
                if (nextIndex != selectedCategoryIndex) {
                    selectCategoryInternal(nextIndex)
                }
            }

            ChannelListColumn.CHANNELS -> {
                val filtered = filterChannels(categorySpecs.getOrNull(selectedCategoryIndex))
                if (filtered.isEmpty()) {
                    focusedColumn = ChannelListColumn.CATEGORIES
                    focusedChannelIndex = -1
                } else {
                    focusedChannelIndex = (focusedChannelIndex - 1).coerceAtLeast(0)
                }
            }
        }
        return rebuildState()
    }

    fun moveDown(): ChannelListState {
        if (categorySpecs.isEmpty()) return state
        when (focusedColumn) {
            ChannelListColumn.CATEGORIES -> {
                val nextIndex = (selectedCategoryIndex + 1).coerceAtMost(categorySpecs.lastIndex)
                if (nextIndex != selectedCategoryIndex) {
                    selectCategoryInternal(nextIndex)
                }
            }

            ChannelListColumn.CHANNELS -> {
                val filtered = filterChannels(categorySpecs.getOrNull(selectedCategoryIndex))
                if (filtered.isEmpty()) {
                    focusedColumn = ChannelListColumn.CATEGORIES
                    focusedChannelIndex = -1
                } else {
                    focusedChannelIndex = (focusedChannelIndex + 1).coerceAtMost(filtered.lastIndex)
                }
            }
        }
        return rebuildState()
    }

    fun moveLeft(): ChannelListState {
        if (categorySpecs.isEmpty()) return state
        focusedColumn = ChannelListColumn.CATEGORIES
        return rebuildState()
    }

    fun moveRight(): ChannelListState {
        if (categorySpecs.isEmpty()) return state
        val filtered = filterChannels(categorySpecs.getOrNull(selectedCategoryIndex))
        if (filtered.isEmpty()) {
            // 空分类按右键保持焦点在左栏，避免焦点死角
            focusedColumn = ChannelListColumn.CATEGORIES
            focusedChannelIndex = -1
            return rebuildState()
        }
        if (focusedColumn == ChannelListColumn.CATEGORIES) {
            focusedColumn = ChannelListColumn.CHANNELS
            focusedChannelIndex = if (focusedChannelIndex in filtered.indices) {
                focusedChannelIndex
            } else {
                resolveDefaultChannelIndex(filtered, playingChannelId)
            }
        }
        return rebuildState()
    }

    fun selectCategoryAt(index: Int): ChannelListState {
        if (index !in categorySpecs.indices) return state
        focusedColumn = ChannelListColumn.CATEGORIES
        selectCategoryInternal(index)
        return rebuildState()
    }

    fun selectChannelAt(index: Int): ChannelListConfirmResult {
        val filtered = filterChannels(categorySpecs.getOrNull(selectedCategoryIndex))
        val target = filtered.getOrNull(index) ?: return ChannelListConfirmResult.NoOp
        focusedColumn = ChannelListColumn.CHANNELS
        focusedChannelIndex = index
        rebuildState()
        return buildChannelConfirmResult(target)
    }

    fun confirmFocused(): ChannelListConfirmResult {
        return when (focusedColumn) {
            ChannelListColumn.CATEGORIES -> {
                val filtered = filterChannels(categorySpecs.getOrNull(selectedCategoryIndex))
                if (filtered.isNotEmpty()) {
                    focusedColumn = ChannelListColumn.CHANNELS
                    focusedChannelIndex = resolveDefaultChannelIndex(filtered, playingChannelId)
                    rebuildState()
                }
                ChannelListConfirmResult.CategorySelected
            }

            ChannelListColumn.CHANNELS -> {
                val target = state.focusedChannel ?: return ChannelListConfirmResult.NoOp
                buildChannelConfirmResult(target)
            }
        }
    }

    private fun buildChannelConfirmResult(target: Channel): ChannelListConfirmResult =
        if (target.id == playingChannelId) {
            ChannelListConfirmResult.AlreadyPlaying(target)
        } else {
            ChannelListConfirmResult.SwitchToChannel(target)
        }

    private fun selectCategoryInternal(index: Int) {
        selectedCategoryIndex = index
        val filtered = filterChannels(categorySpecs.getOrNull(selectedCategoryIndex))
        focusedChannelIndex = if (filtered.isEmpty()) {
            -1
        } else {
            resolveDefaultChannelIndex(filtered, playingChannelId)
        }
    }

    private fun buildCategorySpecs(channels: List<Channel>): List<CategorySpec> {
        val result = mutableListOf(
            CategorySpec(id = CATEGORY_FAVORITES, title = TITLE_FAVORITES, groupName = null),
            CategorySpec(id = CATEGORY_ALL, title = TITLE_ALL, groupName = null),
        )
        val seenGroups = LinkedHashSet<String>()
        channels.forEach { channel ->
            val group = channel.group.trim()
            if (group.isNotEmpty() && seenGroups.add(group)) {
                result.add(
                    CategorySpec(
                        id = "$CATEGORY_GROUP_PREFIX$group",
                        title = group,
                        groupName = group,
                    ),
                )
            }
        }
        return result
    }

    private fun filterChannels(spec: CategorySpec?): List<Channel> {
        if (spec == null) return emptyList()
        return when (spec.id) {
            CATEGORY_FAVORITES -> allChannels.filter { it.id in favoriteChannelIds }
            CATEGORY_ALL -> allChannels
            else -> allChannels.filter { it.group.trim() == spec.groupName }
        }
    }

    private fun resolveDefaultChannelIndex(
        channels: List<Channel>,
        playingId: String?,
    ): Int {
        if (channels.isEmpty()) return -1
        if (playingId != null) {
            val playingIndex = channels.indexOfFirst { it.id == playingId }
            if (playingIndex >= 0) return playingIndex
        }
        return 0
    }

    private fun rebuildState(): ChannelListState {
        val selectedSpec = categorySpecs.getOrNull(selectedCategoryIndex)
        val filtered = filterChannels(selectedSpec)
        val categories = categorySpecs.mapIndexed { index, spec ->
            ChannelCategoryItem(
                id = spec.id,
                title = spec.title,
                isSelected = index == selectedCategoryIndex,
                isFocused = focusedColumn == ChannelListColumn.CATEGORIES && index == selectedCategoryIndex,
            )
        }
        val rows = filtered.mapIndexed { index, channel ->
            ChannelRowItem(
                channel = channel,
                formattedNumber = formatChannelNumber(channel.number),
                isPlaying = channel.id == playingChannelId,
                isFavorite = channel.id in favoriteChannelIds,
                isFocused = focusedColumn == ChannelListColumn.CHANNELS && index == focusedChannelIndex,
            )
        }
        state = ChannelListState(
            categories = categories,
            visibleChannels = rows,
            selectedCategoryId = selectedSpec?.id ?: CATEGORY_ALL,
            focusedColumn = focusedColumn,
            focusedCategoryIndex = selectedCategoryIndex,
            focusedChannelIndex = if (filtered.isEmpty()) -1 else focusedChannelIndex.coerceIn(0, filtered.lastIndex),
        )
        return state
    }

    private data class CategorySpec(
        val id: String,
        val title: String,
        val groupName: String?,
    )

    companion object {
        const val CATEGORY_FAVORITES = "favorites"
        const val CATEGORY_ALL = "all"
        const val CATEGORY_GROUP_PREFIX = "group:"

        const val TITLE_FAVORITES = "我的收藏"
        const val TITLE_ALL = "全部频道"

        fun formatChannelNumber(number: Int): String =
            number.coerceAtLeast(0).toString().padStart(2, '0')
    }
}
