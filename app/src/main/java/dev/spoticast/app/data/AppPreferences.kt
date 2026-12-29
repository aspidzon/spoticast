package dev.spoticast.app.data

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.provider.Settings
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import dev.spoticast.app.runtime.LogStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

data class AppSettings(
    val onboardingCompleted: Boolean = false,
    val termsAccepted: Boolean = false,
    val deviceName: String = defaultDeviceName(),
    val startOnBoot: Boolean = true,
    val keepScreenOn: Boolean = false,
    val fullscreenImmersive: Boolean = true,
    val screensaverEnabled: Boolean = true,
    val screensaverTimeoutSec: Int = 30,
    val oledBlackScreensaver: Boolean = true,
    val verboseLogs: Boolean = false,
    val volumeNormalization: String = "auto", // auto | off | quiet | normal | loud
    val audioQuality: String = "auto", // auto | low | normal | high | very_high | lossless
    val lastVolume: Int = 50,
    val appLanguage: String = "system", // system | es | en
    val installedSoloistVersion: String? = null,
    val installedSoloistAbi: String? = null,
    val installedSoloistFingerprint: String? = null,
    val hasApiKey: Boolean = false,
) {
    companion object {
        fun defaultDeviceName(context: Context? = null): String {
            val friendly = if (context != null) {
                readUserDeviceName(context)
            } else {
                null
            }
            val label = friendly ?: Build.MODEL?.takeIf { it.isNotBlank() } ?: "Android"
            return "Spoticast · $label"
        }

        private fun readUserDeviceName(context: Context): String? {
            val resolver = context.contentResolver
            val candidates = listOf(
                runCatching { Settings.Global.getString(resolver, Settings.Global.DEVICE_NAME) }.getOrNull(),
                runCatching { Settings.System.getString(resolver, "device_name") }.getOrNull(),
                runCatching { Settings.Secure.getString(resolver, "bluetooth_name") }.getOrNull(),
            )
            return candidates.firstOrNull { !it.isNullOrBlank() }?.trim()
        }
    }
}

class AppPreferences(private val context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val securePrefs: SharedPreferences by lazy { createEncryptedPrefs() }

    private val _settings = MutableStateFlow(readSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private fun createEncryptedPrefs(): SharedPreferences {
        return try {
            buildEncryptedPrefs()
        } catch (e: Throwable) {
            // Recover cleanly if Android Keystore key was invalidated (e.g. backup restore)
            LogStore.warn("Prefs", "EncryptedSharedPreferences corrupto, reiniciando: ${e.message}")
            runCatching {
                val file = File(context.applicationInfo.dataDir, "shared_prefs/$SECURE_PREFS_NAME.xml")
                if (file.exists()) file.delete()
            }
            buildEncryptedPrefs()
        }
    }

    private fun buildEncryptedPrefs(): SharedPreferences {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        return EncryptedSharedPreferences.create(
            context,
            SECURE_PREFS_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    private fun readSettings(): AppSettings {
        val apiKey = runCatching { securePrefs.getString(KEY_API_KEY, null) }.getOrNull()
        return AppSettings(
            onboardingCompleted = prefs.getBoolean(KEY_ONBOARDING_DONE, false),
            termsAccepted = prefs.getBoolean(KEY_TERMS_ACCEPTED, false),
            deviceName = prefs.getString(KEY_DEVICE_NAME, null)
                ?.takeIf { it.isNotBlank() } ?: AppSettings.defaultDeviceName(context),
            startOnBoot = prefs.getBoolean(KEY_START_ON_BOOT, true),
            keepScreenOn = prefs.getBoolean(KEY_KEEP_SCREEN_ON, false),
            fullscreenImmersive = prefs.getBoolean(KEY_FULLSCREEN, true),
            screensaverEnabled = prefs.getBoolean(KEY_SCREENSAVER_ENABLED, true),
            screensaverTimeoutSec = prefs.getInt(KEY_SCREENSAVER_TIMEOUT, 30),
            oledBlackScreensaver = prefs.getBoolean(KEY_OLED_BLACK, true),
            verboseLogs = prefs.getBoolean(KEY_VERBOSE_LOGS, false),
            volumeNormalization = prefs.getString(KEY_VOLUME_NORM, "auto")
                ?.takeIf { it in VALID_NORM_MODES } ?: "auto",
            audioQuality = prefs.getString(KEY_AUDIO_QUALITY, "auto")
                ?.takeIf { it in VALID_QUALITIES } ?: "auto",
            lastVolume = prefs.getInt(KEY_LAST_VOLUME, 50).coerceIn(0, 100),
            appLanguage = prefs.getString(KEY_APP_LANGUAGE, "system")
                ?.takeIf { it in VALID_LANGUAGES } ?: "system",
            installedSoloistVersion = prefs.getString(KEY_SOLOIST_VERSION, null),
            installedSoloistAbi = prefs.getString(KEY_SOLOIST_ABI, null),
            installedSoloistFingerprint = prefs.getString(KEY_SOLOIST_FINGERPRINT, null),
            hasApiKey = !apiKey.isNullOrBlank(),
        )
    }

    private fun refresh() {
        _settings.value = readSettings()
    }

    fun getApiKey(): String? = runCatching {
        securePrefs.getString(KEY_API_KEY, null)?.takeIf { it.isNotBlank() }
    }.getOrNull()

    fun saveApiKey(rawKey: String) {
        val trimmed = rawKey.trim()
        securePrefs.edit().putString(KEY_API_KEY, trimmed).apply()
        refresh()
    }

    fun setTermsAccepted(accepted: Boolean) {
        prefs.edit().putBoolean(KEY_TERMS_ACCEPTED, accepted).apply()
        refresh()
    }

    fun setDeviceName(name: String) {
        val cleaned = name.trim().ifEmpty { AppSettings.defaultDeviceName(context) }
        prefs.edit().putString(KEY_DEVICE_NAME, cleaned).apply()
        refresh()
    }

    fun setOnboardingCompleted(completed: Boolean) {
        prefs.edit().putBoolean(KEY_ONBOARDING_DONE, completed).apply()
        refresh()
    }

    fun setStartOnBoot(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_START_ON_BOOT, enabled).apply()
        refresh()
    }

    fun setKeepScreenOn(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_KEEP_SCREEN_ON, enabled).apply()
        refresh()
    }

    fun setFullscreenImmersive(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_FULLSCREEN, enabled).apply()
        refresh()
    }

    fun setScreensaverEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SCREENSAVER_ENABLED, enabled).apply()
        refresh()
    }

    fun setScreensaverTimeoutSec(seconds: Int) {
        prefs.edit().putInt(KEY_SCREENSAVER_TIMEOUT, seconds.coerceAtLeast(0)).apply()
        refresh()
    }

    fun setOledBlackScreensaver(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_OLED_BLACK, enabled).apply()
        refresh()
    }

    fun setVerboseLogs(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_VERBOSE_LOGS, enabled).apply()
        refresh()
    }

    fun setVolumeNormalization(mode: String) {
        val safe = if (mode in VALID_NORM_MODES) mode else "auto"
        prefs.edit().putString(KEY_VOLUME_NORM, safe).apply()
        refresh()
    }

    fun setAudioQuality(quality: String) {
        val safe = if (quality in VALID_QUALITIES) quality else "auto"
        prefs.edit().putString(KEY_AUDIO_QUALITY, safe).apply()
        refresh()
    }

    fun setLastVolume(volume: Int) {
        val safe = volume.coerceIn(0, 100)
        if (prefs.getInt(KEY_LAST_VOLUME, -1) == safe) return
        prefs.edit().putInt(KEY_LAST_VOLUME, safe).apply()
        refresh()
    }

    fun setAppLanguage(lang: String) {
        val safe = if (lang in VALID_LANGUAGES) lang else "system"
        prefs.edit().putString(KEY_APP_LANGUAGE, safe).apply()
        refresh()
    }

    fun setInstalledSoloistInfo(version: String?, abi: String?, fingerprint: String? = null) {
        prefs.edit()
            .putString(KEY_SOLOIST_VERSION, version)
            .putString(KEY_SOLOIST_ABI, abi)
            .apply {
                if (fingerprint != null) putString(KEY_SOLOIST_FINGERPRINT, fingerprint)
            }
            .apply()
        refresh()
    }

    companion object {
        private const val PREFS_NAME = "spoticast_settings"
        private const val SECURE_PREFS_NAME = "spoticast_secure_prefs"

        private const val KEY_API_KEY = "soloist_api_key"
        private const val KEY_ONBOARDING_DONE = "onboarding_completed"
        private const val KEY_TERMS_ACCEPTED = "terms_accepted"
        private const val KEY_DEVICE_NAME = "device_name"
        private const val KEY_START_ON_BOOT = "start_on_boot"
        private const val KEY_KEEP_SCREEN_ON = "keep_screen_on"
        private const val KEY_FULLSCREEN = "fullscreen_immersive"
        private const val KEY_SCREENSAVER_ENABLED = "screensaver_enabled"
        private const val KEY_SCREENSAVER_TIMEOUT = "screensaver_timeout_sec"
        private const val KEY_OLED_BLACK = "oled_black_screensaver"
        private const val KEY_VERBOSE_LOGS = "verbose_logs"
        private const val KEY_VOLUME_NORM = "volume_normalization"
        private const val KEY_AUDIO_QUALITY = "audio_quality"
        private const val KEY_LAST_VOLUME = "last_volume"
        private const val KEY_APP_LANGUAGE = "app_language"
        private const val KEY_SOLOIST_VERSION = "installed_soloist_version"
        private const val KEY_SOLOIST_ABI = "installed_soloist_abi"
        private const val KEY_SOLOIST_FINGERPRINT = "installed_soloist_fingerprint"

        private val VALID_NORM_MODES = setOf("auto", "off", "quiet", "normal", "loud")
        private val VALID_QUALITIES = setOf("auto", "low", "normal", "high", "very_high", "lossless")
        private val VALID_LANGUAGES = setOf("system", "es", "en")
    }
}
