package com.hometv.app.ui.overlay

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.hometv.app.HomeTvApplication
import com.hometv.app.R
import com.hometv.app.databinding.OverlayErrorBinding
import com.hometv.app.model.Channel
import com.hometv.app.model.FeatureFlags
import com.hometv.app.model.PlaybackLine
import com.hometv.app.model.ProgramGuideInfo
import com.hometv.app.model.RemoteConfig
import com.hometv.app.ui.ElderModePolicy
import com.hometv.app.ui.ErrorOverlayState
import com.hometv.app.ui.LiveUiState
import com.hometv.app.ui.OverlayLayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 票据 #27：各 UI 控制器长辈模式视觉大字、简化文案、入口精简及标准模式还原 Robolectric(API 23) 测试。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23], application = HomeTvApplication::class)
class ElderModeUiControllersTest {

    private val channels = listOf(
        channel("cctv1", 1, "CCTV-1 综合", "央视"),
        channel("sports", 5, "CCTV-5 体育", "体育"),
        channel("opera", 11, "CCTV-11 戏曲", "戏曲"),
    )

    @Test
    fun `主菜单在长辈模式放大字号并按开关精简入口，切回标准模式完全恢复`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val container = FrameLayout(context)
        val controller = MainMenuOverlayController(
            container = container,
            onItemSelected = {},
            onDismiss = {},
            clockFormatter = { "20:00" },
        )

        val standardConfig = sampleConfig(FeatureFlags())
        controller.render(
            LiveUiState(
                isLoadingConfig = false,
                config = standardConfig,
                activeOverlay = OverlayLayer.MAIN_MENU,
                elderMode = false,
            ),
        )

        val itemsContainer = container.findViewById<LinearLayout>(R.id.mainMenuItemsContainer)
        val liveLabel = itemsContainer.getChildAt(0).findViewById<TextView>(R.id.menuItemLabel)
        val footerHint = container.findViewById<TextView>(R.id.mainMenuFooterHint)
        val standardTextSize = liveLabel.textSize
        assertEquals(MainMenuItem.entries, controller.visibleItems())
        assertTrue(footerHint.text.toString().contains("回到直播"))

        // 切换至长辈模式（关闭影视与搜索）
        val elderFeatures = FeatureFlags(
            elder = true,
            favoritesOnly = true,
            movies = false,
            series = false,
            search = false,
        )
        controller.render(
            LiveUiState(
                isLoadingConfig = false,
                config = sampleConfig(elderFeatures),
                activeOverlay = OverlayLayer.MAIN_MENU,
                elderMode = true,
                favoritesOnly = true,
            ),
        )

        assertEquals(
            listOf(MainMenuItem.LIVE_TV, MainMenuItem.FAVORITES, MainMenuItem.SETTINGS),
            controller.visibleItems(),
        )
        assertEquals(
            standardTextSize * ElderModePolicy.ELDER_TEXT_SCALE,
            liveLabel.textSize,
            0.5f,
        )
        assertEquals("按返回看电视 · 20:00", footerHint.text.toString())

        // 切回标准模式 -> 字号与 7 项入口完整还原
        controller.render(
            LiveUiState(
                isLoadingConfig = false,
                config = standardConfig,
                activeOverlay = OverlayLayer.MAIN_MENU,
                elderMode = false,
            ),
        )
        assertEquals(MainMenuItem.entries, controller.visibleItems())
        assertEquals(standardTextSize, liveLabel.textSize, 0.5f)
    }

    @Test
    fun `换台信息栏在长辈模式放大频道名与节目字号并使用简化提示，切回标准模式还原`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val container = FrameLayout(context)
        val controller = ChannelInfoBarController(container = container)
        val guide = ProgramGuideInfo(
            currentProgram = "晚间新闻",
            currentStartTime = "20:00",
            currentEndTime = "21:00",
            progressPercent = 50,
            nextProgram = "天气预报",
            nextStartTime = "21:00",
        )

        val standardState = LiveUiState(
            isLoadingConfig = false,
            config = sampleConfig(FeatureFlags()),
            currentChannel = channels[0],
            infoBarVisible = true,
            currentProgramGuide = guide,
            elderMode = false,
        )
        controller.render(standardState)

        val channelNameView = container.findViewById<TextView>(R.id.infoBarChannelName)
        val currentProgramView = container.findViewById<TextView>(R.id.infoBarCurrentProgram)
        val hintView = container.findViewById<TextView>(R.id.infoBarHintText)
        val baseNameSize = channelNameView.textSize
        val baseProgramSize = currentProgramView.textSize

        val elderState = standardState.copy(
            config = sampleConfig(FeatureFlags(elder = true, favoritesOnly = true)),
            favoriteChannelIds = setOf("cctv1"),
            elderMode = true,
            favoritesOnly = true,
            effectiveSwitchableChannels = listOf(channels[0]),
        )
        controller.render(elderState)

        assertEquals(baseNameSize * ElderModePolicy.ELDER_TEXT_SCALE, channelNameView.textSize, 0.5f)
        assertEquals(baseProgramSize * ElderModePolicy.ELDER_TEXT_SCALE, currentProgramView.textSize, 0.5f)
        assertEquals("按上下换常看台　·　按确定选台", hintView.text.toString())

        // 切回标准模式还原字号与提示
        controller.render(standardState)
        assertEquals(baseNameSize, channelNameView.textSize, 0.5f)
        assertEquals(baseProgramSize, currentProgramView.textSize, 0.5f)
        assertEquals("↑ ↓ 换台　·　确定 频道列表　·　← 主菜单", hintView.text.toString())
        controller.clear()
    }

    @Test
    fun `双栏频道列表在长辈模式放大分类与频道文字，只看收藏有收藏时默认进收藏，空收藏回退全部频道`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val container = FrameLayout(context)
        val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
        try {
            val controller = ChannelListOverlayController(
                container = container,
                scope = scope,
                onChannelSelected = {},
                onDismiss = {},
            )

            val categoryRecycler = container.findViewById<RecyclerView>(R.id.channelCategoryRecycler)
            val channelRecycler = container.findViewById<RecyclerView>(R.id.channelItemRecycler)
            val titleView = container.findViewById<TextView>(R.id.channelListTitle)

            // 1. 标准模式打开 -> 默认全量 3 台
            controller.render(
                LiveUiState(
                    isLoadingConfig = false,
                    config = sampleConfig(FeatureFlags()),
                    currentChannel = channels[0],
                    activeOverlay = OverlayLayer.CHANNEL_LIST,
                    favoriteChannelIds = setOf("opera"),
                    elderMode = false,
                    favoritesOnly = false,
                ),
            )
            layoutRecycler(categoryRecycler)
            layoutRecycler(channelRecycler)
            val baseTitleSize = titleView.textSize
            val baseRowNameSize = channelRecycler.getChildAt(0).findViewById<TextView>(R.id.channelName).textSize
            assertEquals(3, channelRecycler.adapter!!.itemCount)

            // 关闭后再以长辈+只看收藏打开（存在有效收藏 opera） -> 默认聚焦收藏分类（仅 1 台）且字号放大
            controller.render(LiveUiState(isLoadingConfig = false, activeOverlay = OverlayLayer.NONE))
            controller.render(
                LiveUiState(
                    isLoadingConfig = false,
                    config = sampleConfig(FeatureFlags(elder = true, favoritesOnly = true)),
                    currentChannel = channels[2],
                    activeOverlay = OverlayLayer.CHANNEL_LIST,
                    favoriteChannelIds = setOf("opera"),
                    elderMode = true,
                    favoritesOnly = true,
                    effectiveSwitchableChannels = listOf(channels[2]),
                ),
            )
            layoutRecycler(categoryRecycler)
            layoutRecycler(channelRecycler)
            assertEquals(1, channelRecycler.adapter!!.itemCount)
            assertEquals("CCTV-11 戏曲", channelRecycler.getChildAt(0).findViewById<TextView>(R.id.channelName).text.toString())
            assertEquals(baseTitleSize * ElderModePolicy.ELDER_TEXT_SCALE, titleView.textSize, 0.5f)
            assertEquals(
                baseRowNameSize * ElderModePolicy.ELDER_TEXT_SCALE,
                channelRecycler.getChildAt(0).findViewById<TextView>(R.id.channelName).textSize,
                0.5f,
            )

            // 2. 清空收藏再打开 -> 自动回退到“全部频道”（3 台），绝不困在空列表
            controller.render(LiveUiState(isLoadingConfig = false, activeOverlay = OverlayLayer.NONE))
            controller.render(
                LiveUiState(
                    isLoadingConfig = false,
                    config = sampleConfig(FeatureFlags(elder = true, favoritesOnly = true)),
                    currentChannel = channels[0],
                    activeOverlay = OverlayLayer.CHANNEL_LIST,
                    favoriteChannelIds = emptySet(),
                    elderMode = true,
                    favoritesOnly = true,
                    effectiveSwitchableChannels = channels,
                ),
            )
            layoutRecycler(channelRecycler)
            assertEquals(3, channelRecycler.adapter!!.itemCount)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `故障提示浮层在长辈模式展示简洁中文文案并放大字号，切回标准模式还原`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val loadingOverlay = View(context)
        val loadingMsg = TextView(context).apply { textSize = 18f }
        val errorBinding = OverlayErrorBinding.inflate(LayoutInflater.from(context))
        val controller = ErrorOverlayController(
            loadingOverlay = loadingOverlay,
            loadingMessageView = loadingMsg,
            errorBinding = errorBinding,
            onRetryClick = {},
        )

        val playbackError = ErrorOverlayState.ChannelPlaybackFailed(channel = channels[0])
        controller.render(
            LiveUiState(
                isLoadingConfig = false,
                activeOverlay = OverlayLayer.ERROR,
                errorOverlay = playbackError,
                elderMode = false,
            ),
        )
        val baseMsgSize = errorBinding.errorMessage.textSize
        assertEquals("当前频道暂时无法播放", errorBinding.errorTitle.text.toString())
        assertEquals("按确定键重试，按上下键切换频道", errorBinding.errorMessage.text.toString())

        // 切换长辈模式 -> 简洁中文提示 + 放大字号
        controller.render(
            LiveUiState(
                isLoadingConfig = false,
                activeOverlay = OverlayLayer.ERROR,
                errorOverlay = playbackError,
                elderMode = true,
            ),
        )
        assertEquals("这个台暂时看不了", errorBinding.errorTitle.text.toString())
        assertEquals("这个台暂时看不了，按确定重试，按上下换台", errorBinding.errorMessage.text.toString())
        assertEquals("按确定重试", errorBinding.errorRetryButton.text.toString())
        assertEquals(baseMsgSize * ElderModePolicy.ELDER_TEXT_SCALE, errorBinding.errorMessage.textSize, 0.5f)
    }

    @Test
    fun `设置面板在长辈模式隐藏检查更新等高级项、放大字号并保持焦点链不断裂，切回标准模式恢复`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val container = FrameLayout(context)
        val controller = SettingsOverlayController(
            container = container,
            onToggleAutoStart = {},
            onClose = {},
        )

        val autoStartItem = container.findViewById<View>(R.id.settingsAutoStartItem)
        val autoStartLabel = container.findViewById<TextView>(R.id.settingsAutoStartLabel)
        val updateButton = container.findViewById<Button>(R.id.settingsUpdate)
        val diagnostics = container.findViewById<View>(R.id.settingsDiagnosticsItem)
        val backButton = container.findViewById<Button>(R.id.settingsBackButton)

        // 标准模式：显示检查更新，焦点链经过 settingsUpdate
        controller.render(visible = true, autoStartEnabled = false, elderMode = false)
        val baseLabelSize = autoStartLabel.textSize
        assertEquals(View.VISIBLE, updateButton.visibility)
        assertEquals(R.id.settingsUpdate, autoStartItem.nextFocusDownId)
        assertEquals(View.VISIBLE, diagnostics.visibility)
        assertEquals(R.id.settingsDiagnosticsItem, updateButton.nextFocusDownId)
        assertEquals(R.id.settingsDiagnosticsItem, backButton.nextFocusUpId)

        // 长辈模式：隐藏检查更新，放大字号，焦点链直连开机自启与返回直播
        controller.render(visible = true, autoStartEnabled = true, elderMode = true)
        assertEquals(View.GONE, updateButton.visibility)
        assertEquals(View.GONE, diagnostics.visibility)
        assertEquals(View.GONE, container.findViewById<View>(R.id.settingsDiagnosticsHint).visibility)
        assertEquals(R.id.settingsBackButton, autoStartItem.nextFocusDownId)
        assertEquals(R.id.settingsAutoStartItem, backButton.nextFocusUpId)
        assertEquals(baseLabelSize * ElderModePolicy.ELDER_TEXT_SCALE, autoStartLabel.textSize, 0.5f)

        // 切回标准模式：恢复检查更新显示、原字号与原焦点链
        controller.render(visible = true, autoStartEnabled = true, elderMode = false)
        assertEquals(View.VISIBLE, updateButton.visibility)
        assertEquals(R.id.settingsUpdate, autoStartItem.nextFocusDownId)
        assertEquals(View.VISIBLE, diagnostics.visibility)
        assertEquals(R.id.settingsDiagnosticsItem, updateButton.nextFocusDownId)
        assertEquals(R.id.settingsDiagnosticsItem, backButton.nextFocusUpId)
        assertEquals(baseLabelSize, autoStartLabel.textSize, 0.5f)
    }

    private fun layoutRecycler(recyclerView: RecyclerView) {
        val widthSpec = View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY)
        recyclerView.measure(widthSpec, heightSpec)
        recyclerView.layout(0, 0, 600, 800)
    }

    private fun sampleConfig(features: FeatureFlags): RemoteConfig = RemoteConfig(
        schemaVersion = 1,
        revision = 27,
        defaultChannelId = "cctv1",
        channels = channels,
        features = features,
    )

    private fun channel(id: String, number: Int, name: String, group: String): Channel = Channel(
        id = id,
        number = number,
        name = name,
        group = group,
        lines = listOf(PlaybackLine("l-$id", "https://demo.invalid/$id.m3u8", 1)),
    )
}
