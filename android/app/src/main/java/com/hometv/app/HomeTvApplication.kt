package com.hometv.app

import android.app.Application
import com.hometv.app.channel.ChannelMemoryStore
import com.hometv.app.channel.DataStoreChannelMemoryStore
import com.hometv.app.channel.InMemoryChannelMemoryStore
import com.hometv.app.config.ConfigEndpointProvider
import com.hometv.app.config.ConfigRepository
import com.hometv.app.config.DefaultConfigEndpointProvider
import com.hometv.app.config.OkHttpRemoteConfigFetcher
import com.hometv.app.config.OnlineConfigRepository
import com.hometv.app.playback.DataStoreLineHistoryStore
import com.hometv.app.playback.InMemoryLineHistoryStore
import com.hometv.app.playback.LineHistoryStore
import com.hometv.app.player.DefaultMediaSourceFactoryProvider
import com.hometv.app.player.ExoLivePlayer
import com.hometv.app.player.LivePlayer
import com.hometv.app.player.MediaSourceFactoryProvider
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * 轻量级应用依赖容器，集中管理共享单例与工厂，便于测试注入与后续票据无冲突扩展。
 */
class AppContainer(
    val okHttpClient: OkHttpClient,
    val configEndpointProvider: ConfigEndpointProvider,
    val configRepository: ConfigRepository,
    val livePlayerFactory: () -> LivePlayer,
    val mediaSourceFactoryProvider: MediaSourceFactoryProvider? = null,
    val channelMemoryStore: ChannelMemoryStore = InMemoryChannelMemoryStore(),
    val lineHistoryStore: LineHistoryStore = InMemoryLineHistoryStore(),
)

class HomeTvApplication : Application() {

    @Volatile
    private var overrideContainer: AppContainer? = null

    private val defaultContainer: AppContainer by lazy {
        val okHttp = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .build()
        val endpointProvider = DefaultConfigEndpointProvider()
        val fetcher = OkHttpRemoteConfigFetcher(okHttp)
        val configRepository = OnlineConfigRepository(endpointProvider, fetcher)
        val mediaSourceFactoryProvider = DefaultMediaSourceFactoryProvider(this, okHttp)
        val channelMemoryStore = DataStoreChannelMemoryStore(this)
        val lineHistoryStore = DataStoreLineHistoryStore(this)
        AppContainer(
            okHttpClient = okHttp,
            configEndpointProvider = endpointProvider,
            configRepository = configRepository,
            livePlayerFactory = { ExoLivePlayer(this, mediaSourceFactoryProvider) },
            mediaSourceFactoryProvider = mediaSourceFactoryProvider,
            channelMemoryStore = channelMemoryStore,
            lineHistoryStore = lineHistoryStore,
        )
    }

    val appContainer: AppContainer
        get() = overrideContainer ?: defaultContainer

    /**
     * 供单元测试或自动化验收注入 MockWebServer / FakeLivePlayer。
     */
    fun setAppContainerForTest(container: AppContainer) {
        overrideContainer = container
    }

    fun resetAppContainerForTest() {
        overrideContainer = null
    }
}
