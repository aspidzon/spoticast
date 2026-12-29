package dev.spoticast.app

import android.app.Application
import dev.spoticast.app.data.AppPreferences
import dev.spoticast.app.runtime.LogStore
import dev.spoticast.app.runtime.RuntimeManager
import dev.spoticast.app.runtime.SoloistDownloader
import dev.spoticast.app.updater.AppUpdater

class SpoticastApp : Application() {
    lateinit var preferences: AppPreferences
        private set
    lateinit var runtimeManager: RuntimeManager
        private set
    lateinit var downloader: SoloistDownloader
        private set

    override fun onCreate() {
        super.onCreate()
        preferences = AppPreferences(this)
        runtimeManager = RuntimeManager(this)
        downloader = SoloistDownloader(this, runtimeManager)
        runCatching { AppUpdater.clearCachedApk(this) }
        LogStore.info("App", "Spoticast iniciado · ABI=${runtimeManager.detectedAbi.androidAbi} · ${runtimeManager.detectedAbi.soloistLabel}")
    }
}
