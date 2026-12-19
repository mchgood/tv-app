package com.hometv.app.power

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.hometv.app.AppContainer
import com.hometv.app.HomeTvApplication
import com.hometv.app.config.DefaultConfigEndpointProvider
import com.hometv.app.config.OkHttpRemoteConfigFetcher
import com.hometv.app.config.OnlineConfigRepository
import com.hometv.app.player.FakeLivePlayer
import com.hometv.app.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/**
 * BootCompletedReceiver 接缝测试（Android 6.0 / API 23）：
 * 验证 Manifest 权限与默认禁用配置，以及开机广播仅在开关开启时拉起 MainActivity 进入直播。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23], application = HomeTvApplication::class)
class BootCompletedReceiverTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val dataStoreScopes = mutableListOf<CoroutineScope>()

    @After
    fun tearDown() {
        val app = ApplicationProvider.getApplicationContext<HomeTvApplication>()
        app.resetAppContainerForTest()
        dataStoreScopes.forEach { it.cancel() }
        dataStoreScopes.clear()
    }

    @Test
    @Suppress("DEPRECATION")
    fun `Manifest 声明 RECEIVE_BOOT_COMPLETED 权限且 BootCompletedReceiver 默认禁用`() {
        val app = ApplicationProvider.getApplicationContext<HomeTvApplication>()
        val pm = app.packageManager

        val pkgInfo = pm.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS)
        val permissions = pkgInfo.requestedPermissions?.toSet().orEmpty()
        assertTrue(
            "应声明 RECEIVE_BOOT_COMPLETED 权限",
            permissions.contains(Manifest.permission.RECEIVE_BOOT_COMPLETED),
        )

        val component = ComponentName(app, BootCompletedReceiver::class.java)
        val receiverInfo = pm.getReceiverInfo(component, PackageManager.GET_DISABLED_COMPONENTS)
        assertFalse("BootCompletedReceiver 在 Manifest 中必须默认关闭", receiverInfo.enabled)
    }

    @Test
    fun `开机自启关闭时收到开机广播不启动 MainActivity`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<HomeTvApplication>()
        val manager = installAutoStartManager(app)
        assertFalse(manager.isAutoStartEnabled())

        val receiver = BootCompletedReceiver()
        receiver.onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        receiver.onReceive(app, Intent(BootCompletedReceiver.ACTION_LOCKED_BOOT_COMPLETED))

        assertNull("开关关闭时不应启动 MainActivity", shadowOf(app).nextStartedActivity)
    }

    @Test
    fun `开机自启开启时收到 ACTION_BOOT_COMPLETED 以 NEW_TASK 启动 MainActivity 进入直播`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<HomeTvApplication>()
        val manager = installAutoStartManager(app)
        manager.setAutoStartEnabled(true)

        val receiver = BootCompletedReceiver()
        receiver.onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))

        val startedIntent = shadowOf(app).nextStartedActivity
        assertNotNull("开关开启时应启动 MainActivity", startedIntent)
        assertEquals(MainActivity::class.java.name, startedIntent.component?.className)
        assertTrue(
            "应包含 FLAG_ACTIVITY_NEW_TASK",
            (startedIntent.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0,
        )
    }

    @Test
    fun `开机自启开启时收到 ACTION_LOCKED_BOOT_COMPLETED 也启动 MainActivity，且忽略无关广播`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<HomeTvApplication>()
        val manager = installAutoStartManager(app)
        manager.setAutoStartEnabled(true)

        val receiver = BootCompletedReceiver()
        receiver.onReceive(app, Intent(Intent.ACTION_POWER_CONNECTED))
        assertNull("无关广播不应启动 MainActivity", shadowOf(app).nextStartedActivity)

        receiver.onReceive(app, Intent(BootCompletedReceiver.ACTION_LOCKED_BOOT_COMPLETED))
        val startedIntent = shadowOf(app).nextStartedActivity
        assertNotNull("收到 LOCKED_BOOT_COMPLETED 时应启动 MainActivity", startedIntent)
        assertEquals(MainActivity::class.java.name, startedIntent.component?.className)
        assertTrue((startedIntent.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0)
    }

    private fun installAutoStartManager(
        app: HomeTvApplication,
    ): AutoStartManager {
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        dataStoreScopes += scope
        val prefsFile = File(tempFolder.newFolder(), "boot_receiver.preferences_pb")
        val preferences = DataStoreAutoStartPreferences(
            PreferenceDataStoreFactory.create(scope = scope, produceFile = { prefsFile }),
        )
        val manager = AutoStartManager(app, preferences)
        val okHttp = OkHttpClient()
        val endpointProvider = DefaultConfigEndpointProvider()
        app.setAppContainerForTest(
            AppContainer(
                okHttpClient = okHttp,
                configEndpointProvider = endpointProvider,
                configRepository = OnlineConfigRepository(endpointProvider, OkHttpRemoteConfigFetcher(okHttp)),
                livePlayerFactory = { FakeLivePlayer() },
                autoStartManager = manager,
            ),
        )
        return manager
    }
}
