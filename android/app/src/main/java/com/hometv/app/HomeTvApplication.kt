package com.hometv.app

import android.app.Application
import com.hometv.app.device.DeviceAccess
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import com.hometv.app.channel.ChannelMemoryStore
import com.hometv.app.channel.DataStoreChannelMemoryStore
import com.hometv.app.channel.InMemoryChannelMemoryStore
import com.hometv.app.config.CachedConfigRepository
import com.hometv.app.config.ConfigCacheStore
import com.hometv.app.config.ConfigEndpointProvider
import com.hometv.app.config.ConfigRepository
import com.hometv.app.config.DefaultConfigEndpointProvider
import com.hometv.app.config.FileConfigCacheStore
import com.hometv.app.config.OkHttpRemoteConfigFetcher
import com.hometv.app.config.RemoteConfigValidator
import com.hometv.app.favorites.ChannelFavoritesStore
import com.hometv.app.favorites.DataStoreChannelFavoritesStore
import com.hometv.app.favorites.InMemoryChannelFavoritesStore
import com.hometv.app.playback.DataStoreLineHistoryStore
import com.hometv.app.playback.InMemoryLineHistoryStore
import com.hometv.app.playback.LineHistoryStore
import com.hometv.app.player.DefaultMediaSourceFactoryProvider
import com.hometv.app.player.ExoLivePlayer
import com.hometv.app.player.LivePlayer
import com.hometv.app.player.MediaSourceFactoryProvider
import com.hometv.app.power.AutoStartManager
import com.hometv.app.power.DataStoreAutoStartPreferences
import com.hometv.app.search.DataStoreSearchHistoryStore
import com.hometv.app.search.InMemorySearchHistoryStore
import com.hometv.app.search.SearchHistoryStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.OkHttpClient
import java.io.File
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
    val channelFavoritesStore: ChannelFavoritesStore = InMemoryChannelFavoritesStore(),
    val configCacheStore: ConfigCacheStore? = null,
    val autoStartManager: AutoStartManager? = null,
    val deviceAccess: DeviceAccess? = null,
    val lineHistoryStore: LineHistoryStore = InMemoryLineHistoryStore(),
    val searchHistoryStore: SearchHistoryStore = InMemorySearchHistoryStore(),
)

class HomeTvApplication : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile
    private var overrideContainer: AppContainer? = null

    private val defaultContainer: AppContainer by lazy {
        val okHttp = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .build()
        val endpointProvider = DefaultConfigEndpointProvider()
        val validator = RemoteConfigValidator()
        val fetcher = OkHttpRemoteConfigFetcher(okHttp, validator = validator)
        val cacheStore = FileConfigCacheStore(
            cacheDir = File(filesDir, "config_cache"),
            validator = validator,
        )
        val configRepository = CachedConfigRepository(
            endpointProvider = endpointProvider,
            fetcher = fetcher,
            cacheStore = cacheStore,
            backgroundScope = appScope,
            validator = validator,
        )
        val mediaSourceFactoryProvider = DefaultMediaSourceFactoryProvider(this, okHttp)
        val channelMemoryStore = DataStoreChannelMemoryStore(this)
        val channelFavoritesStore = DataStoreChannelFavoritesStore(this)
        val autoStartManager = AutoStartManager(
            context = this,
            preferences = DataStoreAutoStartPreferences.create(this),
        )
        val lineHistoryStore = DataStoreLineHistoryStore(this)
        val searchHistoryStore = DataStoreSearchHistoryStore(this)
        AppContainer(
            okHttpClient = okHttp,
            configEndpointProvider = endpointProvider,
            configRepository = configRepository,
            livePlayerFactory = { ExoLivePlayer(this, mediaSourceFactoryProvider) },
            mediaSourceFactoryProvider = mediaSourceFactoryProvider,
            channelMemoryStore = channelMemoryStore,
            channelFavoritesStore = channelFavoritesStore,
            configCacheStore = cacheStore,
            autoStartManager = autoStartManager,
            lineHistoryStore = lineHistoryStore,
            searchHistoryStore = searchHistoryStore,
            // 仅信任构建注入的服务域名，不允许调试 Intent 改写凭据目的地。
            deviceAccess = BuildConfig.DEFAULT_CONFIG_URL.toHttpUrlOrNull()
                ?.takeIf { it.isHttps && it.host != "demo.invalid" }
                ?.let { endpoint ->
                    val origin = endpoint.resolve("/")!!
                    DeviceAccess(getSharedPreferences("device_${origin.host}_${origin.port}", MODE_PRIVATE), okHttp, origin)
                },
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
