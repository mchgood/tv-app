package com.hometv.app.movie

import android.content.Intent
import android.view.View
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23])
class MoviePlayerTest {
    @Test fun 不支持的媒体可返回() {
        val intent = Intent(ApplicationProvider.getApplicationContext(), MoviePlayerActivity::class.java)
            .putExtra("url", "https://demo.invalid/unsupported.mpd")
        val controller = Robolectric.buildActivity(MoviePlayerActivity::class.java, intent).setup()
        val activity = controller.get()
        val messages = arrayListOf<View>()
        activity.window.decorView.findViewsWithText(messages, "无法播放", View.FIND_VIEWS_WITH_TEXT)
        assertTrue(messages.any { it.visibility == View.VISIBLE })
        activity.onBackPressedDispatcher.onBackPressed()
        assertTrue(activity.isFinishing)
        controller.pause().stop().destroy()
    }
}
