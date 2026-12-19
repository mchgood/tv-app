package com.hometv.app

import android.app.Application
import android.os.Build
import com.hometv.app.config.ConfigState
import com.hometv.app.device.DeviceAccess
import com.hometv.app.diagnostics.DataStoreDiagnosticsConsentStore
import com.hometv.app.diagnostics.DiagnosticContext
import com.hometv.app.diagnostics.DiagnosticsConsentStore
import com.hometv.app.diagnostics.DiagnosticsReporter
import com.hometv.app.diagnostics.PlaybackDiagnosticsReporter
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
import com.hometv.app.history.DataStoreVodFavoritesStore
import com.hometv.app.history.DataStoreWatchHistoryStore
import com.hometv.app.history.InMemoryVodFavoritesStore
import com.hometv.app.history.InMemoryWatchHistoryStore
import com.hometv.app.history.VodFavoritesStore
import com.hometv.app.history.WatchHistoryStore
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
    val diagnosticsConsentStore: DiagnosticsConsentStore? = null,
    val diagnosticsReporter: PlaybackDiagnosticsReporter? = null,
    val watchHistoryStore: WatchHistoryStore = InMemoryWatchHistoryStore(),
    val vodFavoritesStore: VodFavoritesStore = InMemoryVodFavoritesStore(),
    val recommendations: (com.hometv.app.movie.CatalogMediaType) -> List<com.hometv.app.movie.Movie> =
        com.hometv.app.movie.DoubanRecommendations::read,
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
        val diagnosticsConsentStore = DataStoreDiagnosticsConsentStore.create(this)
        // 仅信任构建注入的服务域名，不允许调试 Intent 改写凭据目的地。
        val deviceAccess = BuildConfig.DEFAULT_CONFIG_URL.toHttpUrlOrNull()
            ?.takeIf { it.isHttps && it.host != "demo.invalid" }
            ?.let { endpoint ->
                val origin = endpoint.resolve("/")!!
                DeviceAccess(getSharedPreferences("device_${origin.host}_${origin.port}", MODE_PRIVATE), okHttp, origin)
            }
        val diagnosticsReporter = DiagnosticsReporter(
            consentStore = diagnosticsConsentStore,
            credentialsProvider = { deviceAccess?.diagnosticsCredentials() },
            contextProvider = {
                val ready = configRepository.configState.value as? ConfigState.Ready
                DiagnosticContext(
                    deviceModel = Build.MODEL.orEmpty().ifBlank { "UNKNOWN_DEVICE" },
                    androidVersion = Build.VERSION.RELEASE.orEmpty().ifBlank { Build.VERSION.SDK_INT.toString() },
                    appVersion = BuildConfig.VERSION_NAME,
                    configRevision = ready?.config?.revision,
                    configRefreshedAtMs = ready?.refreshedAtMs,
                )
            },
            httpClient = okHttp,
            scope = appScope,
        )
        val watchHistoryStore = DataStoreWatchHistoryStore(this)
        val vodFavoritesStore = DataStoreVodFavoritesStore(this)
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
            deviceAccess = deviceAccess,
            diagnosticsConsentStore = diagnosticsConsentStore,
            diagnosticsReporter = diagnosticsReporter,
            watchHistoryStore = watchHistoryStore,
            vodFavoritesStore = vodFavoritesStore,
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
