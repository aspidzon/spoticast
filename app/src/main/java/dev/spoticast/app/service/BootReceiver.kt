package dev.spoticast.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.spoticast.app.SpoticastApp
import dev.spoticast.app.runtime.LogStore

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_LOCKED_BOOT_COMPLETED &&
            action != "android.intent.action.QUICKBOOT_POWERON"
        ) {
            return
        }

        val app = context.applicationContext as? SpoticastApp ?: return
        val settings = app.preferences.settings.value
        if (settings.onboardingCompleted &&
            settings.startOnBoot &&
            settings.hasApiKey &&
            app.runtimeManager.isSoloistInstalled()
        ) {
            LogStore.info("Boot", "Arranque automático tras $action")
            SoloistService.start(context)
        }
    }
}
