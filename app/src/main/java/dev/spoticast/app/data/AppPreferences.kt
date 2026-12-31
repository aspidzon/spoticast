package dev.spoticast.app.data

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.provider.Settings
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import dev.spoticast.app.runtime.LogStore
import dev.spoticast.app.scheduler.ScheduledPlayback
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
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
    val appLanguage: String = "system", // system | es | en
    val installedSoloistVersion: String? = null,
    val installedSoloistAbi: String? = null,
    val installedSoloistFingerprint: String? = null,
    val hasApiKey: Boolean = false,
    val hasSearchCredentials: Boolean = false,
) {
    companion object {
        fun defaultDeviceName(context: Context? = null): String {
            val friendly = if (context != null) readUserDeviceName(context) else null
            val label = friendly ?: Build.MODEL?.takeIf { it.isNotBlank() } ?: "Android"
            return "Spoticast · $label"
        }

        private fun readUserDeviceName(context: Context): String? {
            val resolver = context.contentResolver
            return runCatching { Settings.Global.getString(resolver, Settings.Global.DEVICE_NAME) }.getOrNull()
                ?.takeIf { it.isNotBlank() }?.trim()
                ?: runCatching { Settings.System.getString(resolver, "device_name") }.getOrNull()
                    ?.takeIf { it.isNotBlank() }?.trim()
                ?: runCatching { Settings.Secure.getString(resolver, "bluetooth_name") }.getOrNull()
                    ?.takeIf { it.isNotBlank() }?.trim()
        }
    }
}

class AppPreferences(private val context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val securePrefs: SharedPreferences by lazy { createEncryptedPrefs() }

    @Volatile
    private var cachedApiKey: String? = null
    @Volatile
    private var apiKeyLoaded: Boolean = false
    @Volatile
    private var cachedSearchClientId: String? = null
    @Volatile
    private var cachedSearchClientSecret: String? = null
    @Volatile
    private var searchCredsLoaded: Boolean = false
    @Volatile
    private var cachedLastVolume: Int = prefs.getInt(KEY_LAST_VOLUME, 50).coerceIn(0, 100)

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val _settings = MutableStateFlow(readInitialSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private fun createEncryptedPrefs(): SharedPreferences {
        return try {
            buildEncryptedPrefs()
        } catch (e: Throwable) {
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

    private fun readInitialSettings(): AppSettings {
        val hasKey = !getApiKey().isNullOrBlank()
        val hasSearch = !getSpotifyClientId().isNullOrBlank() && !getSpotifyClientSecret().isNullOrBlank()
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
            appLanguage = prefs.getString(KEY_APP_LANGUAGE, "system")
                ?.takeIf { it in VALID_LANGUAGES } ?: "system",
            installedSoloistVersion = prefs.getString(KEY_SOLOIST_VERSION, null),
            installedSoloistAbi = prefs.getString(KEY_SOLOIST_ABI, null),
            installedSoloistFingerprint = prefs.getString(KEY_SOLOIST_FINGERPRINT, null),
            hasApiKey = hasKey,
            hasSearchCredentials = hasSearch,
        )
    }

    private inline fun updateState(transform: (AppSettings) -> AppSettings) {
        _settings.value = transform(_settings.value)
    }

    fun getApiKey(): String? {
        if (!apiKeyLoaded) {
            cachedApiKey = runCatching {
                securePrefs.getString(KEY_API_KEY, null)?.takeIf { it.isNotBlank() }
            }.getOrNull()
            apiKeyLoaded = true
        }
        return cachedApiKey
    }

    fun saveApiKey(rawKey: String) {
        val trimmed = rawKey.trim()
        securePrefs.edit().putString(KEY_API_KEY, trimmed).apply()
        cachedApiKey = trimmed.takeIf { it.isNotBlank() }
        apiKeyLoaded = true
        updateState { it.copy(hasApiKey = cachedApiKey != null) }
    }

    private fun ensureSearchCredsLoaded() {
        if (!searchCredsLoaded) {
            cachedSearchClientId = runCatching {
                securePrefs.getString(KEY_SPOTIFY_CLIENT_ID, null)?.takeIf { it.isNotBlank() }
            }.getOrNull()
            cachedSearchClientSecret = runCatching {
                securePrefs.getString(KEY_SPOTIFY_CLIENT_SECRET, null)?.takeIf { it.isNotBlank() }
            }.getOrNull()
            searchCredsLoaded = true
        }
    }

    fun getSpotifyClientId(): String? {
        ensureSearchCredsLoaded()
        return cachedSearchClientId
    }

    fun getSpotifyClientSecret(): String? {
        ensureSearchCredsLoaded()
        return cachedSearchClientSecret
    }

    fun saveSpotifySearchCredentials(clientId: String, clientSecret: String) {
        val cleanId = clientId.trim()
        val cleanSecret = clientSecret.trim()
        securePrefs.edit()
            .putString(KEY_SPOTIFY_CLIENT_ID, cleanId)
            .putString(KEY_SPOTIFY_CLIENT_SECRET, cleanSecret)
            .apply()
        cachedSearchClientId = cleanId.takeIf { it.isNotBlank() }
        cachedSearchClientSecret = cleanSecret.takeIf { it.isNotBlank() }
        searchCredsLoaded = true
        val hasBoth = cachedSearchClientId != null && cachedSearchClientSecret != null
        updateState { it.copy(hasSearchCredentials = hasBoth) }
    }

    fun clearSpotifySearchCredentials() {
        securePrefs.edit()
            .remove(KEY_SPOTIFY_CLIENT_ID)
            .remove(KEY_SPOTIFY_CLIENT_SECRET)
            .apply()
        cachedSearchClientId = null
        cachedSearchClientSecret = null
        searchCredsLoaded = true
        updateState { it.copy(hasSearchCredentials = false) }
    }

    fun getScheduledPlayback(): ScheduledPlayback? {
        val raw = prefs.getString(KEY_SCHEDULED_PLAYBACK, null)?.takeIf { it.isNotBlank() }
            ?: return null
        val parsed = runCatching { json.decodeFromString<ScheduledPlayback>(raw) }.getOrNull()
            ?: return null
        // Drop stale expired schedules left over from a previous day/session
        if (parsed.targetEpochMs <= System.currentTimeMillis() - 5_000L) {
            setScheduledPlayback(null)
            return null
        }
        return parsed
    }

    fun setScheduledPlayback(schedule: ScheduledPlayback?) {
        if (schedule == null) {
            prefs.edit().remove(KEY_SCHEDULED_PLAYBACK).apply()
        } else {
            val encoded = json.encodeToString(schedule)
            prefs.edit().putString(KEY_SCHEDULED_PLAYBACK, encoded).apply()
        }
    }

    fun setTermsAccepted(accepted: Boolean) {
        if (_settings.value.termsAccepted == accepted) return
        prefs.edit().putBoolean(KEY_TERMS_ACCEPTED, accepted).apply()
        updateState { it.copy(termsAccepted = accepted) }
    }

    fun setDeviceName(name: String) {
        val cleaned = name.trim().ifEmpty { AppSettings.defaultDeviceName(context) }
        if (_settings.value.deviceName == cleaned) return
        prefs.edit().putString(KEY_DEVICE_NAME, cleaned).apply()
        updateState { it.copy(deviceName = cleaned) }
    }

    fun setOnboardingCompleted(completed: Boolean) {
        if (_settings.value.onboardingCompleted == completed) return
        prefs.edit().putBoolean(KEY_ONBOARDING_DONE, completed).apply()
        updateState { it.copy(onboardingCompleted = completed) }
    }

    fun setStartOnBoot(enabled: Boolean) {
        if (_settings.value.startOnBoot == enabled) return
        prefs.edit().putBoolean(KEY_START_ON_BOOT, enabled).apply()
        updateState { it.copy(startOnBoot = enabled) }
    }

    fun setKeepScreenOn(enabled: Boolean) {
        if (_settings.value.keepScreenOn == enabled) return
        prefs.edit().putBoolean(KEY_KEEP_SCREEN_ON, enabled).apply()
        updateState { it.copy(keepScreenOn = enabled) }
    }

    fun setFullscreenImmersive(enabled: Boolean) {
        if (_settings.value.fullscreenImmersive == enabled) return
        prefs.edit().putBoolean(KEY_FULLSCREEN, enabled).apply()
        updateState { it.copy(fullscreenImmersive = enabled) }
    }

    fun setScreensaverEnabled(enabled: Boolean) {
        if (_settings.value.screensaverEnabled == enabled) return
        prefs.edit().putBoolean(KEY_SCREENSAVER_ENABLED, enabled).apply()
        updateState { it.copy(screensaverEnabled = enabled) }
    }

    fun setScreensaverTimeoutSec(seconds: Int) {
        val safe = seconds.coerceAtLeast(0)
        if (_settings.value.screensaverTimeoutSec == safe) return
        prefs.edit().putInt(KEY_SCREENSAVER_TIMEOUT, safe).apply()
        updateState { it.copy(screensaverTimeoutSec = safe) }
    }

    fun setOledBlackScreensaver(enabled: Boolean) {
        if (_settings.value.oledBlackScreensaver == enabled) return
        prefs.edit().putBoolean(KEY_OLED_BLACK, enabled).apply()
        updateState { it.copy(oledBlackScreensaver = enabled) }
    }

    fun setVerboseLogs(enabled: Boolean) {
        if (_settings.value.verboseLogs == enabled) return
        prefs.edit().putBoolean(KEY_VERBOSE_LOGS, enabled).apply()
        updateState { it.copy(verboseLogs = enabled) }
    }

    fun setVolumeNormalization(mode: String) {
        val safe = if (mode in VALID_NORM_MODES) mode else "auto"
        if (_settings.value.volumeNormalization == safe) return
        prefs.edit().putString(KEY_VOLUME_NORM, safe).apply()
        updateState { it.copy(volumeNormalization = safe) }
    }

    fun setAudioQuality(quality: String) {
        val safe = if (quality in VALID_QUALITIES) quality else "auto"
        if (_settings.value.audioQuality == safe) return
        prefs.edit().putString(KEY_AUDIO_QUALITY, safe).apply()
        updateState { it.copy(audioQuality = safe) }
    }

    fun getLastVolume(): Int = cachedLastVolume

    // Stored outside AppSettings StateFlow so volume changes never recompose the UI tree.
    fun setLastVolume(volume: Int) {
        val safe = volume.coerceIn(0, 100)
        if (cachedLastVolume == safe) return
        cachedLastVolume = safe
        prefs.edit().putInt(KEY_LAST_VOLUME, safe).apply()
    }

    fun setAppLanguage(lang: String) {
        val safe = if (lang in VALID_LANGUAGES) lang else "system"
        if (_settings.value.appLanguage == safe) return
        prefs.edit().putString(KEY_APP_LANGUAGE, safe).apply()
        updateState { it.copy(appLanguage = safe) }
    }

    fun setInstalledSoloistInfo(version: String?, abi: String?, fingerprint: String? = null) {
        prefs.edit()
            .putString(KEY_SOLOIST_VERSION, version)
            .putString(KEY_SOLOIST_ABI, abi)
            .apply {
                if (fingerprint != null) putString(KEY_SOLOIST_FINGERPRINT, fingerprint)
            }
            .apply()
        updateState {
            it.copy(
                installedSoloistVersion = version,
                installedSoloistAbi = abi,
                installedSoloistFingerprint = fingerprint ?: it.installedSoloistFingerprint,
            )
        }
    }

    companion object {
        private const val PREFS_NAME = "spoticast_settings"
        private const val SECURE_PREFS_NAME = "spoticast_secure_prefs"

        private const val KEY_API_KEY = "soloist_api_key"
        private const val KEY_SPOTIFY_CLIENT_ID = "spotify_web_client_id"
        private const val KEY_SPOTIFY_CLIENT_SECRET = "spotify_web_client_secret"
        private const val KEY_SCHEDULED_PLAYBACK = "scheduled_playback_json"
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
