package com.metrolist.wear

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import com.metrolist.innertubex.extraction.PoTokenResult
import com.metrolist.innertubex.extraction.TokenProvider
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.state.GlobalYouTube
import com.metrolist.shared.state.applyContentRegion
import com.metrolist.shared.state.coreModule
import com.metrolist.shared.youtube.di.sharedModule
import com.metrolist.shared.youtube.playback.AndroidContextProvider
import com.metrolist.wear.data.LibraryStore
import com.metrolist.wear.data.OfflineStore
import com.metrolist.wear.download.DownloadWorker
import com.metrolist.wear.download.SongFetcher
import com.metrolist.wear.download.StreamCache
import com.metrolist.wear.playback.ActivePlayer
import com.metrolist.wear.playback.PhoneReporter
import com.metrolist.wear.playback.PlaybackClient
import com.metrolist.wear.playback.QueueStore
import com.metrolist.wear.playback.SmartShuffle
import com.metrolist.wear.playback.WatchSettings
import com.metrolist.wear.sync.DataLayerPhoneLink
import com.metrolist.wear.sync.PhoneLink
import com.metrolist.wear.sync.PhonePlayback
import com.metrolist.wear.sync.PhoneRemote
import com.metrolist.wear.sync.SyncManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.jetbrains.compose.resources.ExperimentalResourceApi
import org.jetbrains.compose.resources.setResourceReaderAndroidContext
import org.koin.android.ext.android.get
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.startKoin
import org.koin.dsl.module
import timber.log.Timber
import java.util.Locale

class WearApp :
    Application(),
    SingletonImageLoader.Factory {
    @OptIn(ExperimentalResourceApi::class)
    override fun onCreate() {
        super.onCreate()
        if (BuildConfig.DEBUG) Timber.plant(Timber.DebugTree())
        AndroidContextProvider.applicationContext = applicationContext
        setResourceReaderAndroidContext(applicationContext)
        publishNetworkState(this)
        startKoin {
            androidContext(this@WearApp)
            modules(coreModule, sharedModule, wearModule)
        }
        val settings = Settings.shared
        GlobalYouTube.applyContentRegion(settings.contentCountry, settings.contentLanguage, Locale.getDefault())
        get<OfflineStore>().observe { DownloadWorker.enqueue(this) }
        get<SyncManager>().observeEdits()
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader
            .Builder(context)
            .components { add(OkHttpNetworkFetcherFactory()) }
            .diskCache {
                DiskCache
                    .Builder()
                    .directory(cacheDir.resolve("artwork"))
                    .maxSizeBytes(50L * 1024 * 1024)
                    .build()
            }.build()
}

/** Tokens come from a WebView, which Wear OS does not have. */
private object NoTokenProvider : TokenProvider {
    override suspend fun getPoToken(
        videoId: String,
        visitorData: String,
        cookie: String?,
    ): PoTokenResult? = null
}

private val wearModule =
    module {
        single { CoroutineScope(SupervisorJob() + Dispatchers.Default) }
        single<TokenProvider> { NoTokenProvider }
        single<PhoneLink> { DataLayerPhoneLink(androidContext()) }
        single { LibraryStore(androidContext(), get()) }
        single { OfflineStore(androidContext(), get(), get()) }
        single { SyncManager(get(), get(), get(), get()) }
        single { PhoneRemote(get()) }
        single { PhonePlayback(androidContext(), get()) }
        single { SongFetcher(androidContext(), get()) }
        single { StreamCache(androidContext(), get(), get(), get()) }
        single { WatchSettings(androidContext()) }
        single { QueueStore(androidContext()) }
        single { SmartShuffle(get(), get()) }
        single { PhoneReporter(androidContext(), get(), get(), get()) }
        single { PlaybackClient(androidContext(), get(), get()) }
        single { ActivePlayer(get(), get(), get()) }
    }
