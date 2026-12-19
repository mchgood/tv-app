package com.hometv.app.movie

import android.view.KeyEvent
import android.view.View
import android.widget.GridView
import androidx.activity.ComponentActivity
import com.hometv.app.model.CatalogSource
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Android 6.0 (API 23) 电影与电视剧海报墙筛选、排序、空态焦保与遥控器导航 Robolectric 接缝测试（票据 #20 / A07）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23])
class MovieDialogFilterTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `电影海报墙支持遥控器多条件组合筛选、切换排序并打开排序后的对应详情`() {
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "movies": [
                    {
                      "title": "深海回声",
                      "actors": "王海",
                      "summary": "深海纪录片",
                      "url": "/ocean.mp4",
                      "categories": ["纪录"],
                      "area": "中国大陆",
                      "year": 2025,
                      "updatedAt": "2025-03-10 10:00:00",
                      "popularity": 5000
                    },
                    {
                      "title": "星际漫游",
                      "actors": "林晓",
                      "summary": "宇宙探索",
                      "url": "/space.mp4",
                      "categories": ["剧情", "科幻"],
                      "area": "美国",
                      "year": 2024,
                      "updatedAt": "2025-03-18 12:00:00",
                      "popularity": 8000
                    },
                    {
                      "title": "山海之间",
                      "actors": "周远",
                      "summary": "山海故事",
                      "url": "/mountain.mp4",
                      "categories": ["剧情"],
                      "area": "中国大陆",
                      "year": 2024,
                      "updatedAt": "2025-03-01 08:00:00",
                      "popularity": 15000
                    }
                  ]
                }
                """.trimIndent(),
            ),
        )

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val loop = shadowOf(activity.mainLooper)
        val dialog = MovieDialog(
            host = activity,
            sources = emptyList(),
            reader = { MovieReader.read(CatalogSource("m1", "json", server.url("/movies").toString()), it) },
        )
        dialog.show()
        loop.idle()

        awaitText(dialog, loop, "山海之间")

        // 默认按最近更新排序：星际漫游(3/18) > 深海回声(3/10) > 山海之间(3/1)
        val grid = findGrid(dialog)
        assertEquals(listOf("星际漫游", "深海回声", "山海之间"), gridTitles(grid))
        assertTrue("首批加载后焦点应默认落在海报墙", grid.isFocused)

        // 从海报墙首行按上键平滑进入筛选栏（类型按钮）
        pressKey(dialog, loop, KeyEvent.KEYCODE_DPAD_UP)
        assertTrue(findByText(dialog, "类型：全部")!!.isFocused)

        // 向右移动到排序按钮（类型 -> 地区 -> 年份 -> 排序），按确定切换为“热度”排序
        pressKey(dialog, loop, KeyEvent.KEYCODE_DPAD_RIGHT)
        pressKey(dialog, loop, KeyEvent.KEYCODE_DPAD_RIGHT)
        pressKey(dialog, loop, KeyEvent.KEYCODE_DPAD_RIGHT)
        assertTrue(findByText(dialog, "排序：豆瓣推荐")!!.isFocused)
        pressKey(dialog, loop, KeyEvent.KEYCODE_DPAD_CENTER)
        assertNotNull(findByText(dialog, "排序：评分"))

        // 热度排序即时生效：山海之间(15000) > 星际漫游(8000) > 深海回声(5000)
        assertEquals(listOf("山海之间", "星际漫游", "深海回声"), gridTitles(grid))

        // 按下键回到海报墙并按确定，进入热度第一名“山海之间”详情
        pressKey(dialog, loop, KeyEvent.KEYCODE_DPAD_DOWN)
        assertTrue(grid.isFocused)
        pressKey(dialog, loop, KeyEvent.KEYCODE_DPAD_CENTER)
        assertNotNull(findByText(dialog, "周远"))
        assertNotNull(findByText(dialog, "山海故事"))
        assertTrue(findByText(dialog, "播放")!!.isFocused)

        // 返回海报墙后，热度排序状态保持不变
        @Suppress("DEPRECATION")
        dialog.onBackPressed()
        loop.idle()
        assertEquals(listOf("山海之间", "星际漫游", "深海回声"), gridTitles(findGrid(dialog)))

        // 再次按上键进入筛选栏，组合筛选：类型=剧情（选项顺序：剧情、科幻、纪录）+ 地区=中国大陆（选项顺序：中国大陆、美国）
        pressKey(dialog, loop, KeyEvent.KEYCODE_DPAD_UP)
        // 回到最左侧类型按钮
        repeat(4) { pressKey(dialog, loop, KeyEvent.KEYCODE_DPAD_LEFT) }
        assertTrue(findByText(dialog, "类型：全部")!!.isFocused)
        pressKey(dialog, loop, KeyEvent.KEYCODE_DPAD_CENTER)
        assertNotNull(findByText(dialog, "类型：剧情"))
        assertEquals(listOf("山海之间", "星际漫游"), gridTitles(grid))

        pressKey(dialog, loop, KeyEvent.KEYCODE_DPAD_RIGHT)
        pressKey(dialog, loop, KeyEvent.KEYCODE_DPAD_CENTER)
        assertNotNull(findByText(dialog, "地区：中国大陆"))
        assertEquals(listOf("山海之间"), gridTitles(grid))

        dialog.dismiss()
        controller.pause().stop().destroy()
    }

    @Test
    fun `筛选组合无匹配时展示中文空态并保持焦点可操作，一键重置恢复全部列表`() {
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "movies": [
                    {
                      "title": "深海回声",
                      "url": "/ocean.mp4",
                      "categories": ["纪录"],
                      "area": "中国大陆",
                      "year": 2025,
                      "updatedAt": "2025-03-10 10:00:00",
                      "popularity": 5000
                    },
                    {
                      "title": "星际漫游",
                      "url": "/space.mp4",
                      "categories": ["科幻"],
                      "area": "美国",
                      "year": 2024,
                      "updatedAt": "2025-03-18 12:00:00",
                      "popularity": 8000
                    }
                  ]
                }
                """.trimIndent(),
            ),
        )

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val loop = shadowOf(activity.mainLooper)
        val dialog = MovieDialog(
            host = activity,
            sources = emptyList(),
            reader = { MovieReader.read(CatalogSource("m2", "json", server.url("/movies").toString()), it) },
        )
        dialog.show()
        loop.idle()
        awaitText(dialog, loop, "深海回声")

        val grid = findGrid(dialog)
        // 上键进筛选栏，选类型=科幻（顺序：科幻、纪录），选地区=中国大陆（顺序：中国大陆、美国） -> 无匹配
        pressKey(dialog, loop, KeyEvent.KEYCODE_DPAD_UP)
        pressKey(dialog, loop, KeyEvent.KEYCODE_DPAD_CENTER)
        assertNotNull(findByText(dialog, "类型：科幻"))

        pressKey(dialog, loop, KeyEvent.KEYCODE_DPAD_RIGHT)
        pressKey(dialog, loop, KeyEvent.KEYCODE_DPAD_CENTER)
        assertNotNull(findByText(dialog, "地区：中国大陆"))

        // 校验空态可见且海报墙隐藏，焦点仍停留在筛选栏绝不丢失
        assertEquals(0, grid.adapter.count)
        assertEquals(View.GONE, grid.visibility)
        val emptyHint = findByText(dialog, "没有符合条件的影片")
        assertNotNull(emptyHint)
        assertTrue(emptyHint!!.isShown)
        assertNotNull("空态下当前窗口必须保留有效焦点", dialog.currentFocus)

        // 空态按下键直达“重置筛选”按钮，按确定一键恢复全部影片
        pressKey(dialog, loop, KeyEvent.KEYCODE_DPAD_DOWN)
        val resetButton = findByText(dialog, "重置筛选")!!
        assertTrue(resetButton.isFocused)
        pressKey(dialog, loop, KeyEvent.KEYCODE_DPAD_CENTER)

        assertEquals(View.VISIBLE, grid.visibility)
        assertEquals(2, grid.adapter.count)
        assertFalse(emptyHint.isShown)
        assertNotNull(findByText(dialog, "类型：全部"))
        assertNotNull(findByText(dialog, "地区：全部"))

        // 重置后按下键可重新进入海报墙浏览并打开详情
        pressKey(dialog, loop, KeyEvent.KEYCODE_DPAD_DOWN)
        assertTrue(grid.isFocused)
        assertFalse(gridTitles(grid).isEmpty())

        dialog.dismiss()
        controller.pause().stop().destroy()
    }

    @Test
    fun `电视剧海报墙复用筛选排序组件并容错缺失元数据`() {
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "list": [
                    {
                      "vod_name": "甄嬛传",
                      "vod_actor": "孙俪",
                      "vod_content": "后宫风云",
                      "vod_play_url": "第1集$/zhz1.m3u8#第2集$/zhz2.m3u8",
                      "type_name": "国产剧",
                      "vod_class": "古装,剧情",
                      "vod_area": "中国大陆",
                      "vod_year": "2011",
                      "vod_time": "2025-02-01 08:00:00",
                      "vod_hits": "99000"
                    },
                    {
                      "vod_name": "繁花岁月",
                      "vod_actor": "胡歌",
                      "vod_content": "时代变迁",
                      "vod_play_url": "第1集$/fh1.m3u8#第2集$/fh2.m3u8",
                      "type_name": "国产剧",
                      "vod_class": "剧情",
                      "vod_area": "中国大陆",
                      "vod_year": "2024",
                      "vod_time": "2025-03-19 20:00:00",
                      "vod_hits": "42000"
                    },
                    {
                      "vod_name": "无元数据剧集",
                      "vod_play_url": "第1集$/plain1.m3u8#第2集$/plain2.m3u8",
                      "type_name": "连续剧"
                    }
                  ]
                }
                """.trimIndent(),
            ),
        )

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val loop = shadowOf(activity.mainLooper)
        val dialog = MovieDialog(
            host = activity,
            sources = emptyList(),
            reader = { MovieReader.read(CatalogSource("s1", "cms", server.url("/cms").toString()), it) },
            mediaType = CatalogMediaType.SERIES,
        )
        dialog.show()
        loop.idle()
        awaitText(dialog, loop, "甄嬛传")

        val grid = findGrid(dialog)
        // 默认最近更新：繁花岁月(3/19) > 甄嬛传(2/1) > 无元数据剧集(0)
        assertEquals(listOf("繁花岁月", "甄嬛传", "无元数据剧集"), gridTitles(grid))
        assertNotNull(findByText(dialog, "电视剧 · 3 部"))

        // 按年份筛选 2011（顺序：2024、2011）
        pressKey(dialog, loop, KeyEvent.KEYCODE_DPAD_UP)
        pressKey(dialog, loop, KeyEvent.KEYCODE_DPAD_RIGHT)
        pressKey(dialog, loop, KeyEvent.KEYCODE_DPAD_RIGHT)
        assertTrue(findByText(dialog, "年份：全部")!!.isFocused)
        pressKey(dialog, loop, KeyEvent.KEYCODE_DPAD_CENTER)
        assertNotNull(findByText(dialog, "年份：2024"))
        assertEquals(listOf("繁花岁月"), gridTitles(grid))

        pressKey(dialog, loop, KeyEvent.KEYCODE_DPAD_CENTER)
        assertNotNull(findByText(dialog, "年份：2011"))
        assertEquals(listOf("甄嬛传"), gridTitles(grid))

        // 按下键选择筛选结果进入“甄嬛传”详情
        pressKey(dialog, loop, KeyEvent.KEYCODE_DPAD_DOWN)
        pressKey(dialog, loop, KeyEvent.KEYCODE_DPAD_CENTER)
        assertNotNull(findByText(dialog, "孙俪"))
        assertNull(findByText(dialog, "胡歌"))

        // 返回海报墙并制造电视剧空态（年份=2011 + 类型=连续剧 -> 无匹配），校验中文空态与一键重置
        @Suppress("DEPRECATION")
        dialog.onBackPressed()
        loop.idle()
        pressKey(dialog, loop, KeyEvent.KEYCODE_DPAD_UP)
        repeat(4) { pressKey(dialog, loop, KeyEvent.KEYCODE_DPAD_LEFT) }
        // 边界按左、按上均不丢焦点，保持停留在最左侧“类型”按钮
        pressKey(dialog, loop, KeyEvent.KEYCODE_DPAD_LEFT)
        pressKey(dialog, loop, KeyEvent.KEYCODE_DPAD_UP)
        assertTrue(findByText(dialog, "类型：全部")!!.isFocused)
        // 选项顺序：剧情、古装、连续剧 -> 连续按 3 次确定切到“连续剧”
        repeat(3) { pressKey(dialog, loop, KeyEvent.KEYCODE_DPAD_CENTER) }
        assertNotNull(findByText(dialog, "类型：连续剧"))
        val seriesEmpty = findByText(dialog, "没有符合条件的剧集")
        assertNotNull(seriesEmpty)
        assertTrue(seriesEmpty!!.isShown)
        assertNotNull(dialog.currentFocus)

        // 右键到“重置筛选”并越界按右仍停留无死角，确定后恢复 3 部剧集
        repeat(6) { pressKey(dialog, loop, KeyEvent.KEYCODE_DPAD_RIGHT) }
        assertTrue(findByText(dialog, "重置筛选")!!.isFocused)
        pressKey(dialog, loop, KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(3, grid.adapter.count)
        assertFalse(seriesEmpty.isShown)

        dialog.dismiss()
        controller.pause().stop().destroy()
    }

    @Test
    fun `全部作品缺失筛选元数据时操作筛选与排序安全降级不崩溃`() {
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "movies": [
                    {"title": "无元数据乙", "url": "/b.mp4"},
                    {"title": "无元数据甲", "url": "/a.mp4"}
                  ]
                }
                """.trimIndent(),
            ),
        )

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val loop = shadowOf(activity.mainLooper)
        val dialog = MovieDialog(
            host = activity,
            sources = emptyList(),
            reader = { MovieReader.read(CatalogSource("m3", "json", server.url("/movies").toString()), it) },
        )
        dialog.show()
        loop.idle()
        awaitText(dialog, loop, "无元数据甲")

        val grid = findGrid(dialog)
        assertEquals(listOf("无元数据乙", "无元数据甲"), gridTitles(grid))

        // 依次点击类型、地区、年份与排序，无可选值时安全保持“全部”且不丢失作品
        pressKey(dialog, loop, KeyEvent.KEYCODE_DPAD_UP)
        pressKey(dialog, loop, KeyEvent.KEYCODE_DPAD_CENTER)
        assertNotNull(findByText(dialog, "类型：全部"))

        pressKey(dialog, loop, KeyEvent.KEYCODE_DPAD_RIGHT)
        pressKey(dialog, loop, KeyEvent.KEYCODE_DPAD_CENTER)
        assertNotNull(findByText(dialog, "地区：全部"))

        pressKey(dialog, loop, KeyEvent.KEYCODE_DPAD_RIGHT)
        pressKey(dialog, loop, KeyEvent.KEYCODE_DPAD_CENTER)
        assertNotNull(findByText(dialog, "年份：全部"))

        pressKey(dialog, loop, KeyEvent.KEYCODE_DPAD_RIGHT)
        pressKey(dialog, loop, KeyEvent.KEYCODE_DPAD_CENTER)
        assertNotNull(findByText(dialog, "排序：评分"))
        assertEquals(2, grid.adapter.count)

        dialog.dismiss()
        controller.pause().stop().destroy()
    }

    private fun awaitText(dialog: MovieDialog, loop: org.robolectric.shadows.ShadowLooper, text: String) {
        val until = System.nanoTime() + 3_000_000_000L
        while (findByText(dialog, text) == null && System.nanoTime() < until) {
            Thread.sleep(10)
            loop.idle()
        }
        assertNotNull("等待界面出现「$text」超时", findByText(dialog, text))
    }

    private fun pressKey(dialog: MovieDialog, loop: org.robolectric.shadows.ShadowLooper, keyCode: Int) {
        dialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        dialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        loop.idle()
    }

    private fun findByText(dialog: MovieDialog, text: String): View? {
        val result = ArrayList<View>()
        dialog.window!!.decorView.findViewsWithText(result, text, View.FIND_VIEWS_WITH_TEXT)
        return result.firstOrNull()
    }

    private fun findGrid(dialog: MovieDialog): GridView {
        val root = dialog.window!!.decorView
        val queue = ArrayDeque<View>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val view = queue.removeFirst()
            if (view is GridView) return view
            if (view is android.view.ViewGroup) {
                for (i in 0 until view.childCount) {
                    queue.add(view.getChildAt(i))
                }
            }
        }
        error("未在海报墙弹窗中找到 GridView")
    }

    private fun gridTitles(grid: GridView): List<String> {
        return (0 until grid.adapter.count).map { (grid.adapter.getItem(it) as Movie).title }
    }
}
