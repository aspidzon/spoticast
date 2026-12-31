package dev.spoticast.app

import android.app.Application
import android.graphics.Bitmap
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import dev.spoticast.app.data.AppPreferences
import dev.spoticast.app.runtime.LogStore
import dev.spoticast.app.runtime.RuntimeManager
import dev.spoticast.app.runtime.SoloistDownloader
import dev.spoticast.app.scheduler.SpotifyTrackSearchClient
import dev.spoticast.app.service.ServiceStateHolder
import dev.spoticast.app.updater.AppUpdater
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

class SpoticastApp : Application(), ImageLoaderFactory {
    lateinit var preferences: AppPreferences
        private set
    lateinit var runtimeManager: RuntimeManager
        private set

    val sharedHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    val downloader: SoloistDownloader by lazy {
        SoloistDownloader(this, runtimeManager, sharedHttpClient)
    }

    val trackSearchClient: SpotifyTrackSearchClient by lazy {
        SpotifyTrackSearchClient(sharedHttpClient)
    }

    override fun onCreate() {
        super.onCreate()
        preferences = AppPreferences(this)
        runtimeManager = RuntimeManager(this)
        ServiceStateHolder.updateScheduledPlayback(preferences.getScheduledPlayback())
        runCatching { AppUpdater.clearCachedApk(this) }
        LogStore.info("App", "Spoticast iniciado · ABI=${runtimeManager.detectedAbi.androidAbi} · ${runtimeManager.detectedAbi.soloistLabel}")
    }

    override fun newImageLoader(): ImageLoader {
        return ImageLoader.Builder(this)
            .okHttpClient { sharedHttpClient }
            .bitmapConfig(Bitmap.Config.RGB_565)
            .allowRgb565(true)
            .crossfade(false)
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(0.08)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(File(cacheDir, "cover-cache"))
                    .maxSizeBytes(16L * 1024L * 1024L)
                    .build()
            }
            .build()
    }
}
