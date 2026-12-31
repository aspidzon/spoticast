package dev.spoticast.app

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.spoticast.app.service.ServiceStateHolder
import dev.spoticast.app.service.ServiceStatus
import dev.spoticast.app.service.SoloistService
import dev.spoticast.app.ui.components.AirDropConnectContainer
import dev.spoticast.app.ui.components.ConnectWaveDirection
import dev.spoticast.app.ui.components.ConnectWaveEvent
import dev.spoticast.app.ui.components.LocalFullscreenImmersive
import dev.spoticast.app.ui.nowplaying.NowPlayingScreen
import dev.spoticast.app.ui.onboarding.OnboardingScreen
import dev.spoticast.app.ui.screensaver.ScreensaverOverlay
import dev.spoticast.app.ui.settings.SettingsScreen
import dev.spoticast.app.ui.theme.SpoticastTheme
import kotlinx.coroutines.delay
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

private enum class AppScreen {
    ONBOARDING,
    NOW_PLAYING,
    SETTINGS,
}

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // Allow ambient backdrop to draw cleanly into display cutout region while UI
        // foreground content uses spoticastSafeArea() to clear corner cameras like Galaxy S10e.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        val app = application as SpoticastApp

        setContent {
            SpoticastTheme {
                // Lifecycle-aware collection pauses ALL UI state updates, cover downloads,
                // and Palette work whenever the screen is off or the Activity is backgrounded.
                val settings by app.preferences.settings.collectAsStateWithLifecycle()
                val serviceSnapshot by ServiceStateHolder.snapshot.collectAsStateWithLifecycle()
                val playback by ServiceStateHolder.playback.collectAsStateWithLifecycle()
                val connectPulse by ServiceStateHolder.connectPulse.collectAsStateWithLifecycle()
                val disconnectPulse by ServiceStateHolder.disconnectPulse.collectAsStateWithLifecycle()
                val lifecycleOwner = LocalLifecycleOwner.current

                val baseContext = this@MainActivity
                val localizedContext = remember(settings.appLanguage) {
                    buildLocalizedContext(baseContext, settings.appLanguage)
                }

                CompositionLocalProvider(
                    LocalContext provides localizedContext,
                    LocalFullscreenImmersive provides settings.fullscreenImmersive,
                ) {
                    var currentScreen by remember {
                        val needsOnboarding = !settings.onboardingCompleted ||
                            !settings.hasApiKey ||
                            !app.runtimeManager.isSoloistInstalled()
                        mutableStateOf(if (needsOnboarding) AppScreen.ONBOARDING else AppScreen.NOW_PLAYING)
                    }
                    var screensaverVisible by remember { mutableStateOf(false) }
                    // Plain AtomicLong avoids recomposing MainActivity on every tap or slider drag.
                    val lastInteractionMs = remember { AtomicLong(System.currentTimeMillis()) }
                    var autoTriggerUpdate by remember { mutableStateOf(false) }
                    var lastHandledConnectPulse by remember { mutableLongStateOf(connectPulse) }
                    var lastHandledDisconnectPulse by remember { mutableLongStateOf(disconnectPulse) }
                    var waveEvent by remember { mutableStateOf(ConnectWaveEvent()) }

                    // Launch incoming visual bubble wave when SoloistService detects a new connect
                    // while UI is in foreground (SoloistService already handles the SFX & audio gate).
                    LaunchedEffect(connectPulse) {
                        if (connectPulse > lastHandledConnectPulse) {
                            lastHandledConnectPulse = connectPulse
                            screensaverVisible = false
                            lastInteractionMs.set(System.currentTimeMillis())
                            waveEvent = ConnectWaveEvent(
                                nonce = waveEvent.nonce + 1L,
                                direction = ConnectWaveDirection.INCOMING,
                                playFeedbackLocally = false,
                            )
                        }
                    }

                    // Launch reverse visual bubble wave when transferred away while UI is visible.
                    LaunchedEffect(disconnectPulse) {
                        if (disconnectPulse > lastHandledDisconnectPulse) {
                            lastHandledDisconnectPulse = disconnectPulse
                            lastInteractionMs.set(System.currentTimeMillis())
                            waveEvent = ConnectWaveEvent(
                                nonce = waveEvent.nonce + 1L,
                                direction = ConnectWaveDirection.OUTGOING,
                                playFeedbackLocally = false,
                            )
                        }
                    }

                    LaunchedEffect(settings.keepScreenOn) {
                        if (settings.keepScreenOn) {
                            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        } else {
                            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        }
                    }

                    LaunchedEffect(settings.fullscreenImmersive) {
                        applyImmersiveMode(settings.fullscreenImmersive)
                    }

                    LaunchedEffect(currentScreen) {
                        if (currentScreen == AppScreen.NOW_PLAYING) {
                            lastInteractionMs.set(System.currentTimeMillis())
                            if (settings.onboardingCompleted &&
                                settings.hasApiKey &&
                                app.runtimeManager.isSoloistInstalled() &&
                                serviceSnapshot.status == ServiceStatus.STOPPED
                            ) {
                                SoloistService.start(this@MainActivity)
                            }
                        }
                    }

                    LaunchedEffect(playback.isPlaying) {
                        if (playback.isPlaying) {
                            screensaverVisible = false
                            lastInteractionMs.set(System.currentTimeMillis())
                        }
                    }

                    // Idle timeout watcher gated on STARTED so it never wakes the CPU when screen is off.
                    LaunchedEffect(
                        currentScreen,
                        settings.screensaverEnabled,
                        settings.screensaverTimeoutSec,
                        playback.isPlaying,
                        screensaverVisible,
                        lifecycleOwner,
                    ) {
                        if (currentScreen != AppScreen.NOW_PLAYING ||
                            !settings.screensaverEnabled ||
                            settings.screensaverTimeoutSec <= 0 ||
                            playback.isPlaying ||
                            screensaverVisible
                        ) {
                            return@LaunchedEffect
                        }
                        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                            val waitMs = settings.screensaverTimeoutSec * 1000L
                            while (!playback.isPlaying && !screensaverVisible && currentScreen == AppScreen.NOW_PLAYING) {
                                val elapsed = System.currentTimeMillis() - lastInteractionMs.get()
                                val remaining = waitMs - elapsed
                                if (remaining <= 0L) {
                                    screensaverVisible = true
                                    break
                                }
                                delay(remaining)
                            }
                        }
                    }

                    AirDropConnectContainer(
                        waveEvent = waveEvent,
                        isActiveSession = playback.isActiveDevice,
                        visualRevisionKey = "${playback.trackUri}|${playback.coverUrl}",
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        BackHandler(enabled = currentScreen == AppScreen.SETTINGS) {
                            lastInteractionMs.set(System.currentTimeMillis())
                            currentScreen = AppScreen.NOW_PLAYING
                        }
                        BackHandler(enabled = currentScreen == AppScreen.NOW_PLAYING && screensaverVisible) {
                            screensaverVisible = false
                            lastInteractionMs.set(System.currentTimeMillis())
                        }

                        when (currentScreen) {
                            AppScreen.ONBOARDING -> {
                                OnboardingScreen(
                                    app = app,
                                    onCompleted = {
                                        screensaverVisible = false
                                        lastInteractionMs.set(System.currentTimeMillis())
                                        currentScreen = AppScreen.NOW_PLAYING
                                        SoloistService.start(this@MainActivity)
                                    },
                                )
                            }

                            AppScreen.NOW_PLAYING -> {
                                NowPlayingScreen(
                                    deviceName = settings.deviceName,
                                    audioQuality = settings.audioQuality,
                                    serviceSnapshot = serviceSnapshot,
                                    playback = playback,
                                    isUiActive = !screensaverVisible,
                                    onPlayPause = { ServiceStateHolder.commandClient?.togglePlayPause() },
                                    onPrevious = { ServiceStateHolder.commandClient?.skipPrevious() },
                                    onPreviousTrack = { ServiceStateHolder.commandClient?.skipPreviousTrack() },
                                    onNext = { ServiceStateHolder.commandClient?.skipNext() },
                                    onSeek = { ServiceStateHolder.commandClient?.seek(it) },
                                    onVolumeChange = { ServiceStateHolder.commandClient?.setVolume(it) },
                                    onToggleShuffle = {
                                        ServiceStateHolder.commandClient?.setShuffle(!playback.shuffle)
                                    },
                                    onCycleRepeat = { ServiceStateHolder.commandClient?.cycleRepeatMode() },
                                    onRenameDevice = { newName ->
                                        app.preferences.setDeviceName(newName)
                                        SoloistService.restart(this@MainActivity)
                                        Toast.makeText(
                                            localizedContext,
                                            localizedContext.getString(R.string.settings_name_saved),
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                    },
                                    onSelectAudioQuality = { newQuality ->
                                        app.preferences.setAudioQuality(newQuality)
                                        SoloistService.restart(this@MainActivity)
                                        Toast.makeText(
                                            localizedContext,
                                            localizedContext.getString(R.string.np_quality_saved),
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                    },
                                    onOpenScreensaver = { screensaverVisible = true },
                                    onOpenSettings = {
                                        screensaverVisible = false
                                        currentScreen = AppScreen.SETTINGS
                                    },
                                    onUpdateExpiredBinary = {
                                        screensaverVisible = false
                                        autoTriggerUpdate = true
                                        currentScreen = AppScreen.SETTINGS
                                    },
                                    onUserInteraction = {
                                        lastInteractionMs.set(System.currentTimeMillis())
                                    },
                                    onActivateThisDevice = {
                                        ServiceStateHolder.commandClient?.activate()
                                    },
                                    onPreviewConnectWave = {
                                        waveEvent = ConnectWaveEvent(
                                            nonce = waveEvent.nonce + 1L,
                                            direction = ConnectWaveDirection.INCOMING,
                                            playFeedbackLocally = true,
                                        )
                                    },
                                )

                                AnimatedVisibility(
                                    visible = screensaverVisible,
                                    enter = fadeIn(animationSpec = tween(550)),
                                    exit = fadeOut(animationSpec = tween(400)),
                                ) {
                                    ScreensaverOverlay(
                                        deviceName = settings.deviceName,
                                        oledBlack = settings.oledBlackScreensaver,
                                        isConnected = playback.wsConnected && playback.loggedIn,
                                        onDismiss = {
                                            screensaverVisible = false
                                            lastInteractionMs.set(System.currentTimeMillis())
                                        },
                                    )
                                }
                            }

                            AppScreen.SETTINGS -> {
                                SettingsScreen(
                                    app = app,
                                    settings = settings,
                                    serviceSnapshot = serviceSnapshot,
                                    autoTriggerBinaryUpdate = autoTriggerUpdate,
                                    onConsumeAutoTrigger = { autoTriggerUpdate = false },
                                    onBack = {
                                        lastInteractionMs.set(System.currentTimeMillis())
                                        currentScreen = AppScreen.NOW_PLAYING
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        ServiceStateHolder.isUiInForeground = true
    }

    override fun onPause() {
        ServiceStateHolder.isUiInForeground = false
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            val app = application as SpoticastApp
            applyImmersiveMode(app.preferences.settings.value.fullscreenImmersive)
        }
    }

    private fun applyImmersiveMode(enabled: Boolean) {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        if (enabled) {
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun buildLocalizedContext(base: Context, languageCode: String): Context {
        if (languageCode == "system") return base
        val locale = Locale.forLanguageTag(languageCode)
        val config = Configuration(base.resources.configuration)
        config.setLocale(locale)
        return base.createConfigurationContext(config)
    }
}
