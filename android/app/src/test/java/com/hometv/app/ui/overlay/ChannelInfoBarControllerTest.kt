package com.hometv.app.ui.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import coil.ComponentRegistry
import coil.ImageLoader
import coil.decode.DataSource
import coil.disk.DiskCache
import coil.memory.MemoryCache
import coil.request.DefaultRequestOptions
import coil.request.Disposable
import coil.request.ErrorResult
import coil.request.ImageRequest
import coil.request.ImageResult
import coil.request.SuccessResult
import com.hometv.app.HomeTvApplication
import com.hometv.app.R
import com.hometv.app.model.Channel
import com.hometv.app.model.PlaybackLine
import com.hometv.app.model.ProgramGuideInfo
import com.hometv.app.ui.LiveUiState
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.Calendar
import java.util.TimeZone

/**
 * Android 6.0 (API 23) 换台信息栏控制器视觉与降级接缝测试（票据 08 / A03、A06）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23], application = HomeTvApplication::class)
class ChannelInfoBarControllerTest {

    private val shanghaiZone: TimeZone = TimeZone.getTimeZone("Asia/Shanghai")

    @Test
    fun `渲染完整频道与节目单信息并异步加载台标成功，且不抢焦点不拦截按键`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val container = FrameLayout(context)
        val fakeLoader = FakeImageLoader(mode = FakeImageLoader.Mode.SUCCESS)
        val fixedNow = timestamp(2026, Calendar.DECEMBER, 19, 20, 35)
        val controller = ChannelInfoBarController(
            container = container,
            imageLoader = fakeLoader,
            clockMillisProvider = { fixedNow },
            timeZoneProvider = { shanghaiZone },
        )

        val channel = Channel(
            id = "cctv9",
            number = 9,
            name = "CCTV-9 纪录",
            group = "纪录",
            logo = "https://demo.invalid/logo/cctv9.png",
            lines = listOf(PlaybackLine("l1", "https://demo.invalid/cctv9.m3u8")),
        )
        val guide = ProgramGuideInfo(
            currentProgram = "航拍世界 · 湖畔之境",
            currentStartTime = "20:00",
            currentEndTime = "21:00",
            progressPercent = 58,
            nextProgram = "蔚蓝星球",
            nextStartTime = "21:00",
        )

        controller.render(
            LiveUiState(
                isLoadingConfig = false,
                currentChannel = channel,
                infoBarVisible = true,
                currentProgramGuide = guide,
            ),
        )

        assertTrue(controller.isVisible())
        assertEquals(View.VISIBLE, container.visibility)
        assertEquals("009", container.findViewById<TextView>(R.id.infoBarChannelNumber).text.toString())
        assertEquals("CCTV-9 纪录", container.findViewById<TextView>(R.id.infoBarChannelName).text.toString())
        assertEquals("纪录", container.findViewById<TextView>(R.id.infoBarChannelGroup).text.toString())
        assertEquals("20:35", container.findViewById<TextView>(R.id.infoBarCurrentTime).text.toString())

        // 台标加载成功：显示台标图片、隐藏降级占位
        assertEquals(listOf("https://demo.invalid/logo/cctv9.png"), fakeLoader.requestedData)
        assertEquals(View.VISIBLE, container.findViewById<ImageView>(R.id.infoBarLogoImage).visibility)
        assertEquals(View.GONE, container.findViewById<View>(R.id.infoBarLogoFallback).visibility)

        // 节目单、进度条与下一节目完整展示
        assertEquals(View.VISIBLE, container.findViewById<View>(R.id.infoBarCurrentProgramContainer).visibility)
        assertEquals("航拍世界 · 湖畔之境", container.findViewById<TextView>(R.id.infoBarCurrentProgram).text.toString())
        assertEquals("20:00 - 21:00", container.findViewById<TextView>(R.id.infoBarProgramTimeRange).text.toString())
        val progressBar = container.findViewById<ProgressBar>(R.id.infoBarProgress)
        assertEquals(View.VISIBLE, progressBar.visibility)
        assertEquals(58, progressBar.progress)

        assertEquals(View.VISIBLE, container.findViewById<View>(R.id.infoBarNextProgramContainer).visibility)
        assertEquals("接下来 21:00", container.findViewById<TextView>(R.id.infoBarNextLabel).text.toString())
        assertEquals("蔚蓝星球", container.findViewById<TextView>(R.id.infoBarNextProgram).text.toString())

        // 信息栏及其所有子 View 不抢焦点、不拦截点击
        assertNotFocusableOrClickableTree(container)

        controller.clear()
    }

    @Test
    fun `缺台标与缺节目单时仅展示已有信息，不发图片请求且节目单区域完全隐藏不留空白`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val container = FrameLayout(context)
        val fakeLoader = FakeImageLoader(mode = FakeImageLoader.Mode.SUCCESS)
        val fixedNow = timestamp(2026, Calendar.DECEMBER, 19, 9, 5)
        val controller = ChannelInfoBarController(
            container = container,
            imageLoader = fakeLoader,
            clockMillisProvider = { fixedNow },
            timeZoneProvider = { shanghaiZone },
        )

        val channel = Channel(
            id = "nature",
            number = 1,
            name = "自然",
            group = "",
            logo = null,
            lines = listOf(PlaybackLine("l1", "https://demo.invalid/nature.m3u8")),
        )

        controller.render(
            LiveUiState(
                isLoadingConfig = false,
                currentChannel = channel,
                infoBarVisible = true,
                currentProgramGuide = null,
            ),
        )

        assertTrue(controller.isVisible())
        assertTrue("缺台标时不应发起无效图片请求", fakeLoader.requestedData.isEmpty())
        assertEquals(View.GONE, container.findViewById<ImageView>(R.id.infoBarLogoImage).visibility)
        assertEquals(View.VISIBLE, container.findViewById<View>(R.id.infoBarLogoFallback).visibility)
        assertEquals("自然", container.findViewById<TextView>(R.id.infoBarLogoFallbackText).text.toString())
        assertEquals("001", container.findViewById<TextView>(R.id.infoBarChannelNumber).text.toString())
        assertEquals("自然", container.findViewById<TextView>(R.id.infoBarChannelName).text.toString())
        assertEquals("09:05", container.findViewById<TextView>(R.id.infoBarCurrentTime).text.toString())
        assertEquals(View.GONE, container.findViewById<View>(R.id.infoBarChannelGroup).visibility)
        assertEquals(View.GONE, container.findViewById<View>(R.id.infoBarCurrentProgramContainer).visibility)
        assertEquals(View.GONE, container.findViewById<View>(R.id.infoBarNextProgramContainer).visibility)

        controller.clear()
    }

    @Test
    fun `台标加载失败时平滑回退到清晰缩写占位，绝不显示破图`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val container = FrameLayout(context)
        val fakeLoader = FakeImageLoader(mode = FakeImageLoader.Mode.ERROR)
        val controller = ChannelInfoBarController(
            container = container,
            imageLoader = fakeLoader,
            clockMillisProvider = { timestamp(2026, Calendar.DECEMBER, 19, 14, 20) },
            timeZoneProvider = { shanghaiZone },
        )

        val channel = Channel(
            id = "sports",
            number = 15,
            name = "CCTV-5 体育",
            group = "体育",
            logo = "https://demo.invalid/logo/broken.png",
            lines = listOf(PlaybackLine("l1", "https://demo.invalid/sports.m3u8")),
        )

        controller.render(
            LiveUiState(
                isLoadingConfig = false,
                currentChannel = channel,
                infoBarVisible = true,
            ),
        )

        val logoImage = container.findViewById<ImageView>(R.id.infoBarLogoImage)
        val logoFallback = container.findViewById<View>(R.id.infoBarLogoFallback)
        val fallbackText = container.findViewById<TextView>(R.id.infoBarLogoFallbackText)

        assertEquals(listOf("https://demo.invalid/logo/broken.png"), fakeLoader.requestedData)
        assertEquals(View.GONE, logoImage.visibility)
        assertNull(logoImage.drawable)
        assertEquals(View.VISIBLE, logoFallback.visibility)
        assertEquals("CCTV-5", fallbackText.text.toString())

        controller.clear()
    }

    @Test
    fun `连续换台时取消旧台标请求并切换隐藏状态`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val container = FrameLayout(context)
        val fakeLoader = FakeImageLoader(mode = FakeImageLoader.Mode.MANUAL)
        val controller = ChannelInfoBarController(
            container = container,
            imageLoader = fakeLoader,
            clockMillisProvider = { timestamp(2026, Calendar.DECEMBER, 19, 18, 0) },
            timeZoneProvider = { shanghaiZone },
        )

        val ch1 = Channel(
            id = "c1",
            number = 1,
            name = "CCTV-1 综合",
            group = "央视",
            logo = "https://demo.invalid/logo/c1.png",
            lines = listOf(PlaybackLine("l1", "https://demo.invalid/c1.m3u8")),
        )
        val ch2 = Channel(
            id = "c2",
            number = 2,
            name = "东方卫视",
            group = "卫视",
            logo = null,
            lines = listOf(PlaybackLine("l2", "https://demo.invalid/c2.m3u8")),
        )

        controller.render(LiveUiState(isLoadingConfig = false, currentChannel = ch1, infoBarVisible = true))
        assertEquals(1, fakeLoader.disposables.size)
        assertFalse(fakeLoader.disposables.first().isDisposed)

        // 切至无台标的 ch2：旧请求必须被取消，展示 ch2 的缩写占位
        controller.render(LiveUiState(isLoadingConfig = false, currentChannel = ch2, infoBarVisible = true))
        assertTrue("切换频道时应取消旧台标异步请求", fakeLoader.disposables.first().isDisposed)
        assertEquals("002", container.findViewById<TextView>(R.id.infoBarChannelNumber).text.toString())
        assertEquals("东方卫视", container.findViewById<TextView>(R.id.infoBarChannelName).text.toString())
        assertEquals(View.GONE, container.findViewById<ImageView>(R.id.infoBarLogoImage).visibility)
        assertEquals(View.VISIBLE, container.findViewById<View>(R.id.infoBarLogoFallback).visibility)

        // 隐藏信息栏
        controller.render(LiveUiState(isLoadingConfig = false, currentChannel = ch2, infoBarVisible = false))
        assertFalse(controller.isVisible())
        assertEquals(View.GONE, container.visibility)

        controller.clear()
    }

    private fun assertNotFocusableOrClickableTree(view: View) {
        assertFalse("信息栏视图不应抢焦点: ${view.javaClass.simpleName}", view.isFocusable)
        assertFalse("信息栏视图不应拦截点击: ${view.javaClass.simpleName}", view.isClickable)
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                assertNotFocusableOrClickableTree(view.getChildAt(i))
            }
        }
    }

    private fun timestamp(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        Calendar.getInstance(shanghaiZone).apply {
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, month)
            set(Calendar.DAY_OF_MONTH, day)
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    private class FakeImageLoader(
        private val mode: Mode,
    ) : ImageLoader {
        enum class Mode { SUCCESS, ERROR, MANUAL }

        val requestedData = mutableListOf<Any?>()
        val disposables = mutableListOf<FakeDisposable>()

        override val defaults: DefaultRequestOptions = DefaultRequestOptions()
        override val components: ComponentRegistry = ComponentRegistry()
        override val memoryCache: MemoryCache? = null
        override val diskCache: DiskCache? = null

        override fun enqueue(request: ImageRequest): Disposable {
            requestedData.add(request.data)
            val disposable = FakeDisposable()
            disposables.add(disposable)

            request.target?.onStart(placeholder = null)
            when (mode) {
                Mode.SUCCESS -> {
                    val drawable = ColorDrawable(Color.WHITE)
                    request.target?.onSuccess(drawable)
                    request.listener?.onSuccess(
                        request,
                        SuccessResult(drawable, request, DataSource.NETWORK),
                    )
                }

                Mode.ERROR -> {
                    request.target?.onError(error = null)
                    request.listener?.onError(
                        request,
                        ErrorResult(null, request, IOException("mock load failed")),
                    )
                }

                Mode.MANUAL -> Unit
            }
            return disposable
        }

        override suspend fun execute(request: ImageRequest): ImageResult {
            val drawable = ColorDrawable(Color.WHITE)
            return SuccessResult(drawable, request, DataSource.NETWORK)
        }

        override fun newBuilder(): ImageLoader.Builder {
            throw UnsupportedOperationException("not needed in fake loader")
        }

        override fun shutdown() = Unit

        class FakeDisposable : Disposable {
            override var isDisposed: Boolean = false
                private set
            override val job = CompletableDeferred<ImageResult>()

            override fun dispose() {
                isDisposed = true
                job.cancel()
            }
        }
    }
}
