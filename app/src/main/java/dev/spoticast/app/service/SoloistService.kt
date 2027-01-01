package dev.spoticast.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.system.Os
import android.system.OsConstants
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.media.app.NotificationCompat.MediaStyle
import dev.spoticast.app.MainActivity
import dev.spoticast.app.R
import dev.spoticast.app.SpoticastApp
import dev.spoticast.app.bridge.AudioBridgeServer
import dev.spoticast.app.bridge.DnsBridgeServer
import dev.spoticast.app.runtime.LogStore
import dev.spoticast.app.scheduler.ScheduleEvent
import dev.spoticast.app.scheduler.ScheduledPlayback
import dev.spoticast.app.scheduler.ScheduledTimeCalculator
import dev.spoticast.app.ui.components.ConnectFeedbackEngine
import dev.spoticast.app.ws.PlaybackUiState
import dev.spoticast.app.ws.SoloistEntity
import dev.spoticast.app.ws.SoloistWebSocketClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.min

/**
 * Forks Soloist from a single OS thread that lives for the entire lifetime of the
 * Android app process. Required because Linux PR_SET_PDEATHSIG fires when the
 * *forking thread* exits, not merely when the parent process exits.
 */
private object SoloistProcessSpawner {
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "soloist-spawner").apply { isDaemon = true }
    }

    fun spawn(pb: ProcessBuilder): Process =
        executor.submit<Process> { pb.start() }.get()
}

enum class ServiceStatus {
    STOPPED,
    STARTING,
    RUNNING,
    RESTARTING,
    EXPIRED, // Exit code 10: 90-day build lifetime reached
    ERROR,
}

data class ServiceSnapshot(
    val status: ServiceStatus = ServiceStatus.STOPPED,
    val statusMessage: String = "Detenido",
    val wsPort: Int? = null,
    val lastExitCode: Int? = null,
    val restartAttempts: Int = 0,
)

object ServiceStateHolder {
    private val _snapshot = MutableStateFlow(ServiceSnapshot())
    val snapshot: StateFlow<ServiceSnapshot> = _snapshot.asStateFlow()

    private val _playback = MutableStateFlow(PlaybackUiState())
    val playback: StateFlow<PlaybackUiState> = _playback.asStateFlow()

    private val _queue = MutableStateFlow<List<SoloistEntity>>(emptyList())
    val queue: StateFlow<List<SoloistEntity>> = _queue.asStateFlow()

    private val _scheduledPlayback = MutableStateFlow<ScheduledPlayback?>(null)
    val scheduledPlayback: StateFlow<ScheduledPlayback?> = _scheduledPlayback.asStateFlow()

    private val _lastScheduleEvent = MutableStateFlow<ScheduleEvent?>(null)
    val lastScheduleEvent: StateFlow<ScheduleEvent?> = _lastScheduleEvent.asStateFlow()

    private val _connectPulse = MutableStateFlow(0L)
    val connectPulse: StateFlow<Long> = _connectPulse.asStateFlow()

    private val _disconnectPulse = MutableStateFlow(0L)
    val disconnectPulse: StateFlow<Long> = _disconnectPulse.asStateFlow()

    @Volatile
    var isUiInForeground: Boolean = false

    @Volatile
    internal var commandClient: SoloistWebSocketClient? = null

    fun triggerConnectPulse(): Boolean {
        val now = System.currentTimeMillis()
        if (now - _connectPulse.value > 2_500L) {
            _connectPulse.value = now
            return true
        }
        return false
    }

    fun triggerDisconnectPulse(): Boolean {
        val now = System.currentTimeMillis()
        if (now - _disconnectPulse.value > 2_500L) {
            _disconnectPulse.value = now
            return true
        }
        return false
    }

    fun updateSnapshot(transform: (ServiceSnapshot) -> ServiceSnapshot) {
        _snapshot.value = transform(_snapshot.value)
    }

    fun updatePlayback(state: PlaybackUiState) {
        _playback.value = state
    }

    fun updateQueue(items: List<SoloistEntity>) {
        _queue.value = items
    }

    fun updateScheduledPlayback(schedule: ScheduledPlayback?) {
        _scheduledPlayback.value = schedule
    }

    fun emitScheduleEvent(event: ScheduleEvent?) {
        _lastScheduleEvent.value = event
    }

    fun resetPlayback() {
        _playback.value = PlaybackUiState()
        _queue.value = emptyList()
    }
}

class SoloistService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val powerLockSync = Any()
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    private var audioBridge: AudioBridgeServer? = null
    private var dnsBridge: DnsBridgeServer? = null
    private lateinit var wsClient: SoloistWebSocketClient

    private lateinit var notificationManager: NotificationManager
    private lateinit var openAppPendingIntent: PendingIntent
    private lateinit var prevActionIntent: PendingIntent
    private lateinit var playPauseActionIntent: PendingIntent
    private lateinit var nextActionIntent: PendingIntent
    private lateinit var stopActionIntent: PendingIntent
    private var cachedLocaleTag: String? = null
    private var cachedResContext: Context? = null
    private var lastNotificationKey: NotificationKey? = null

    private data class NotificationKey(
        val status: ServiceStatus,
        val statusMessage: String,
        val deviceName: String,
        val hasTrack: Boolean,
        val title: String,
        val artist: String,
        val album: String,
        val isPlaying: Boolean,
        val appLanguage: String,
    )

    private data class PendingResumeSnapshot(
        val trackUri: String,
        val positionMs: Long,
        val wasPlaying: Boolean,
        val capturedAtMs: Long = System.currentTimeMillis(),
    )

    private var supervisorJob: Job? = null
    private var wsWatcherJob: Job? = null
    private var resumeJob: Job? = null
    private var scheduledPlaybackJob: Job? = null
    private var connectGateTimeoutJob: Job? = null
    private var connectFeedbackJob: Job? = null
    @Volatile
    private var suppressConnectFeedbackUntilMs: Long = 0L
    @Volatile
    private var lastKnownPlayback: PlaybackUiState = PlaybackUiState()
    @Volatile
    private var pendingResume: PendingResumeSnapshot? = null
    @Volatile
    private var observedInactiveWhileConnected = false
    @Volatile
    private var wasActiveConnectDevice = false
    @Volatile
    private var lastDisconnectedAtMs = 0L
    @Volatile
    private var lastConnectFeedbackMs = 0L
    @Volatile
    private var lastDisconnectFeedbackMs = 0L
    @Volatile
    private var connectAudioGateActive = false
    @Volatile
    private var soloistProcess: Process? = null
    @Volatile
    private var manualStop = false

    private val app get() = application as SpoticastApp

    /**
     * Plays the incoming Spotify Connect cast sound (works with screen ON or OFF),
     * holds the local Android AudioTrack muted until the bass enters its decay tail,
     * and fires the UI bubble wave when the app is visible in the foreground.
     */
    private fun triggerConnectFeedback(notifyBridge: Boolean): Boolean {
        if (pendingResume != null || resumeJob?.isActive == true) return false
        if (System.currentTimeMillis() < suppressConnectFeedbackUntilMs) return false
        if (connectAudioGateActive) return true

        val now = System.currentTimeMillis()
        if (now - lastConnectFeedbackMs <= 2_500L) return false
        lastConnectFeedbackMs = now

        connectAudioGateActive = true

        if (notifyBridge) {
            audioBridge?.setAnimationGate(true)
        }

        val uiVisible = ServiceStateHolder.isUiInForeground
        if (uiVisible) {
            ServiceStateHolder.triggerConnectPulse()
        }

        connectFeedbackJob?.cancel()
        connectFeedbackJob = serviceScope.launch {
            try {
                ConnectFeedbackEngine.play(
                    context = this@SoloistService,
                    reverse = false,
                    vibrate = uiVisible,
                )
                delay(CONNECT_GATE_RELEASE_MS)
            } finally {
                releaseConnectAnimationGate()
            }
        }

        connectGateTimeoutJob?.cancel()
        connectGateTimeoutJob = serviceScope.launch {
            delay(2_700L)
            releaseConnectAnimationGate()
        }
        LogStore.info("Connect", "SFX de conexión reproducido (pantalla=${if (uiVisible) "ON" else "OFF"})")
        return true
    }

    /**
     * Plays the outgoing reverse cast sound when playback is transferred away
     * (works with screen ON or OFF) and fires the reverse UI wave if visible.
     */
    private fun triggerDisconnectFeedback() {
        if (pendingResume != null || resumeJob?.isActive == true) return
        val now = System.currentTimeMillis()
        if (now - lastDisconnectFeedbackMs <= 2_500L) return
        lastDisconnectFeedbackMs = now

        audioBridge?.onSessionDisconnected()

        val uiVisible = ServiceStateHolder.isUiInForeground
        if (uiVisible) {
            ServiceStateHolder.triggerDisconnectPulse()
        }

        connectFeedbackJob?.cancel()
        connectFeedbackJob = serviceScope.launch {
            ConnectFeedbackEngine.play(
                context = this@SoloistService,
                reverse = true,
                vibrate = uiVisible,
            )
        }
        LogStore.info("Connect", "SFX de desconexión reproducido (pantalla=${if (uiVisible) "ON" else "OFF"})")
    }

    private fun releaseConnectAnimationGate() {
        connectGateTimeoutJob?.cancel()
        connectGateTimeoutJob = null
        val wasHeld = connectAudioGateActive
        connectAudioGateActive = false
        if (wasHeld) {
            audioBridge?.setAnimationGate(false)
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        notificationManager = getSystemService(NotificationManager::class.java)
        openAppPendingIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        prevActionIntent = serviceActionIntent(ACTION_PREV, 1)
        playPauseActionIntent = serviceActionIntent(ACTION_PLAY_PAUSE, 2)
        nextActionIntent = serviceActionIntent(ACTION_NEXT, 3)
        stopActionIntent = serviceActionIntent(ACTION_STOP, 4)

        initPowerLocks()

        wsClient = SoloistWebSocketClient(
            scope = serviceScope,
            baseHttpClient = app.sharedHttpClient,
            onQueueChanged = { items -> ServiceStateHolder.updateQueue(items) },
        ) { state ->
            ServiceStateHolder.updatePlayback(state)

            if (state.wsConnected) {
                if (!state.isActiveDevice) {
                    if (wasActiveConnectDevice) {
                        lastDisconnectedAtMs = System.currentTimeMillis()
                        if (pendingResume == null && resumeJob?.isActive != true) {
                            LogStore.info("Connect", "Reproducción transferida a otro dispositivo")
                            triggerDisconnectFeedback()
                        }
                    }
                    if (connectAudioGateActive) {
                        releaseConnectAnimationGate()
                    }
                    observedInactiveWhileConnected = true
                    wasActiveConnectDevice = false
                } else if (!wasActiveConnectDevice) {
                    wasActiveConnectDevice = true
                    if (observedInactiveWhileConnected &&
                        pendingResume == null &&
                        resumeJob?.isActive != true
                    ) {
                        LogStore.info("Connect", "Nueva conexión de Spotify Connect detectada")
                        triggerConnectFeedback(notifyBridge = true)
                    }
                    observedInactiveWhileConnected = false
                }
            }
            if (state.hasTrack && state.trackUri.isNotBlank()) {
                lastKnownPlayback = state
            }
            if (state.wsConnected && state.loggedIn && state.volume in 0..100) {
                app.preferences.setLastVolume(state.volume)
            }
            if (state.wsConnected && state.loggedIn && pendingResume != null && resumeJob?.isActive != true) {
                val snap = pendingResume
                pendingResume = null
                if (snap != null) {
                    resumeJob = serviceScope.launch { resumeAfterRestart(snap) }
                }
            }
            updateNotificationIfChanged(state, ServiceStateHolder.snapshot.value)
        }
        ServiceStateHolder.commandClient = wsClient
        startBridges()
        syncScheduledPlaybackJob()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                manualStop = true
                pendingResume = null
                observedInactiveWhileConnected = false
                wasActiveConnectDevice = false
                connectAudioGateActive = false
                connectGateTimeoutJob?.cancel()
                connectGateTimeoutJob = null
                connectFeedbackJob?.cancel()
                connectFeedbackJob = null
                ConnectFeedbackEngine.stop(this)
                lastKnownPlayback = PlaybackUiState()
                scheduledPlaybackJob?.cancel()
                scheduledPlaybackJob = null
                resumeJob?.cancel()
                wsWatcherJob?.cancel()
                supervisorJob?.cancel()
                wsClient.disconnect()
                stopSoloistProcess()
                cleanupOrphanSoloist(app.runtimeManager.dataDir)
                audioBridge?.close()
                audioBridge = null
                dnsBridge?.close()
                dnsBridge = null
                releaseAllPowerLocks()
                ServiceStateHolder.updateSnapshot {
                    ServiceSnapshot(ServiceStatus.STOPPED, getString(R.string.settings_btn_stop))
                }
                ServiceStateHolder.resetPlayback()
                lastNotificationKey = null
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_PLAY_PAUSE -> {
                wsClient.togglePlayPause()
                return START_STICKY
            }

            ACTION_NEXT -> {
                wsClient.skipNext()
                return START_STICKY
            }

            ACTION_PREV -> {
                wsClient.skipPrevious()
                return START_STICKY
            }

            ACTION_SYNC_SCHEDULE -> {
                val pending = app.preferences.getScheduledPlayback()
                if (pending != null && supervisorJob?.isActive != true) {
                    manualStop = false
                    if (audioBridge == null || dnsBridge == null) startBridges()
                    setReceiverLocks(true)
                    val playback = ServiceStateHolder.playback.value
                    val snap = ServiceStateHolder.snapshot.value
                    lastNotificationKey = buildNotificationKey(playback, snap)
                    startForegroundCompat(buildNotification(playback, snap))
                    restartSupervisor()
                }
                syncScheduledPlaybackJob()
                return START_STICKY
            }

            ACTION_RESTART -> {
                manualStop = false
                if (audioBridge == null || dnsBridge == null) startBridges()
                setReceiverLocks(true)
                val playback = ServiceStateHolder.playback.value
                val snap = ServiceStateHolder.snapshot.value
                lastNotificationKey = buildNotificationKey(playback, snap)
                startForegroundCompat(buildNotification(playback, snap))
                restartSupervisor()
                syncScheduledPlaybackJob()
                return START_STICKY
            }

            else -> {
                manualStop = false
                if (audioBridge == null || dnsBridge == null) startBridges()
                setReceiverLocks(true)
                val playback = ServiceStateHolder.playback.value
                val snap = ServiceStateHolder.snapshot.value
                lastNotificationKey = buildNotificationKey(playback, snap)
                startForegroundCompat(buildNotification(playback, snap))
                if (supervisorJob?.isActive != true) {
                    restartSupervisor()
                }
                syncScheduledPlaybackJob()
                return START_STICKY
            }
        }
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    /**
     * Always-reachable 24/7 receiver lock strategy:
     *  - PARTIAL_WAKE_LOCK stays held while Soloist runs so its cloud Spotify Connect dealer
     *    WebSocket, OAuth token refresh, and NAT keepalive never freeze in suspend-to-RAM.
     *  - WIFI_MODE_FULL_HIGH_PERF keeps Wi-Fi associated 24/7 with screen off while allowing
     *    normal 802.11 DTIM beacon power-save (unlike WIFI_MODE_FULL_LOW_LATENCY which disables
     *    power-save continuously for gaming/VoIP latency).
     *  - MulticastLock keeps LAN mDNS discovery responsive.
     *  All three locks are released whenever Soloist is stopped, expired, or errored.
     */
    private fun initPowerLocks() {
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "spoticast:soloist_wakelock").apply {
                setReferenceCounted(false)
            }
        }.onFailure { LogStore.warn("Service", "No se pudo preparar WakeLock: ${it.message}") }

        runCatching {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            @Suppress("DEPRECATION")
            wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "spoticast:soloist_wifilock").apply {
                setReferenceCounted(false)
            }
            multicastLock = wm.createMulticastLock("spoticast:mdns").apply {
                setReferenceCounted(false)
            }
        }.onFailure { LogStore.warn("Service", "No se pudo preparar Wifi/MulticastLock: ${it.message}") }
    }

    private fun setReceiverLocks(held: Boolean) {
        synchronized(powerLockSync) {
            runCatching {
                wakeLock?.let { lock ->
                    if (held && !lock.isHeld) lock.acquire()
                    else if (!held && lock.isHeld) lock.release()
                }
            }
            runCatching {
                wifiLock?.let { lock ->
                    if (held && !lock.isHeld) lock.acquire()
                    else if (!held && lock.isHeld) lock.release()
                }
            }
            runCatching {
                multicastLock?.let { lock ->
                    if (held && !lock.isHeld) lock.acquire()
                    else if (!held && lock.isHeld) lock.release()
                }
            }
        }
    }

    private fun releaseAllPowerLocks() {
        setReceiverLocks(false)
    }

    private fun startBridges() {
        audioBridge = AudioBridgeServer(this).also { bridge ->
            bridge.onPlaybackAttempt = {
                val sinceDisconnectMs = System.currentTimeMillis() - lastDisconnectedAtMs
                if (connectAudioGateActive) {
                    true
                } else if (observedInactiveWhileConnected &&
                    !wasActiveConnectDevice &&
                    sinceDisconnectMs > 1_500L &&
                    pendingResume == null &&
                    resumeJob?.isActive != true
                ) {
                    triggerConnectFeedback(notifyBridge = false)
                } else {
                    false
                }
            }
            bridge.start()
        }
        dnsBridge = DnsBridgeServer(this).also { it.start() }
    }

    private fun restartSupervisor() {
        if (pendingResume == null) {
            val cur = ServiceStateHolder.playback.value.takeIf { it.hasTrack && it.trackUri.isNotBlank() }
                ?: lastKnownPlayback.takeIf { it.hasTrack && it.trackUri.isNotBlank() }
            if (cur != null) {
                val pos = cur.currentPositionMs()
                pendingResume = PendingResumeSnapshot(
                    trackUri = cur.trackUri,
                    positionMs = pos,
                    wasPlaying = cur.isPlaying,
                )
                LogStore.info(
                    "Supervisor",
                    "Guardando estado para retomar tras reinicio: \"${cur.title}\" @ ${pos / 1000}s (playing=${cur.isPlaying})",
                )
            }
        }
        resumeJob?.cancel()
        supervisorJob?.cancel()
        wsWatcherJob?.cancel()
        wsClient.disconnect()
        stopSoloistProcess()

        supervisorJob = serviceScope.launch {
            var backoffMs = 2_000L
            var attempts = 0
            var consecutiveFastCrashes = 0

            while (isActive && !manualStop) {
                val settings = app.preferences.settings.value
                val apiKey = app.preferences.getApiKey()
                val runtime = app.runtimeManager

                if (apiKey.isNullOrBlank()) {
                    setStatus(ServiceStatus.ERROR, "Falta la API key de Spotify Soloist")
                    LogStore.error("Supervisor", "No hay API key configurada.")
                    releaseAllPowerLocks()
                    break
                }
                if (!runtime.isSoloistInstalled()) {
                    setStatus(ServiceStatus.ERROR, "Binario de Soloist no instalado")
                    LogStore.error("Supervisor", "Binario de Soloist no encontrado en filesDir.")
                    releaseAllPowerLocks()
                    break
                }
                if (!runtime.isRuntimePackaged()) {
                    setStatus(ServiceStatus.ERROR, "Runtime glibc no empaquetado en este APK")
                    LogStore.error("Supervisor", "Faltan librerías en nativeLibraryDir (${runtime.nativeLibDir})")
                    releaseAllPowerLocks()
                    break
                }

                val env = try {
                    runtime.prepareEnvironment()
                } catch (e: Exception) {
                    setStatus(ServiceStatus.ERROR, "Error preparando entorno: ${e.message}")
                    LogStore.error("Supervisor", "prepareEnvironment falló: ${e.message}")
                    releaseAllPowerLocks()
                    break
                }

                cleanupOrphanSoloist(env.dataDir)
                applyAudioQualityPrefs(env.dataDir, settings.audioQuality)

                runCatching { runtime.wsAddrFile.delete() }
                runCatching { runtime.wsPortFile.delete() }

                val audioPort = audioBridge?.port ?: -1
                val dnsPort = dnsBridge?.port ?: -1
                val deviceName = settings.deviceName

                setReceiverLocks(true)
                setStatus(
                    if (attempts == 0) ServiceStatus.STARTING else ServiceStatus.RESTARTING,
                    if (attempts == 0) "Iniciando \"$deviceName\"..." else "Reiniciando (intento $attempts)...",
                    attempts = attempts,
                )

                val cmd = buildList {
                    add(env.linkerFile.absolutePath)
                    add("--inhibit-cache")
                    add("--library-path")
                    add(env.libraryPathDir.absolutePath)
                    add(env.soloistBinary.absolutePath)
                    add("--device-name")
                    add(deviceName)
                    add("--api-key")
                    add(apiKey)
                    add("--data-dir")
                    add(env.dataDir.absolutePath)
                    add("--cache-dir")
                    add(env.cacheDir.absolutePath)
                    add("--ws")
                    add("127.0.0.1:0")
                    add("--initial-volume")
                    add(app.preferences.getLastVolume().toString())
                    add("--volume-normalization")
                    add(settings.volumeNormalization)
                    add("--integrator-name")
                    add("spoticast-android")
                    if (settings.verboseLogs) {
                        add("--verbose")
                    }
                }

                val pb = ProcessBuilder(cmd)
                pb.directory(env.dataDir)
                pb.redirectErrorStream(true)
                val procEnv = pb.environment()
                procEnv["LD_PRELOAD"] = env.compatShimFile.absolutePath
                procEnv["SPOTICAST_DIE_WITH_PARENT"] = "1"
                procEnv["GLIBC_TUNABLES"] = "glibc.pthread.rseq=0"
                procEnv["SPOTICAST_AUDIO_PORT"] = audioPort.toString()
                procEnv["SPOTICAST_DNS_PORT"] = dnsPort.toString()
                procEnv["SPOTIFY_SSL_CERT_FILE"] = env.caCertFile.absolutePath
                procEnv["SSL_CERT_FILE"] = env.caCertFile.absolutePath
                procEnv["HOME"] = env.dataDir.absolutePath
                procEnv["TMPDIR"] = env.cacheDir.absolutePath
                procEnv["XDG_DATA_HOME"] = env.dataDir.absolutePath
                procEnv["XDG_CACHE_HOME"] = env.cacheDir.absolutePath

                LogStore.info(
                    "Supervisor",
                    "Lanzando Soloist (${runtime.detectedAbi.soloistLabel}) · audioPort=$audioPort · dnsPort=$dnsPort · name=\"$deviceName\"",
                )

                val startedAtMs = System.currentTimeMillis()
                val process = try {
                    SoloistProcessSpawner.spawn(pb)
                } catch (e: Exception) {
                    LogStore.error("Supervisor", "No se pudo lanzar el proceso: ${e.message}")
                    setStatus(ServiceStatus.ERROR, "Error al iniciar Soloist: ${e.message}")
                    attempts++
                    delay(backoffMs)
                    backoffMs = min(backoffMs * 2, 30_000L)
                    continue
                }

                soloistProcess = process
                setStatus(ServiceStatus.RUNNING, "Activo como \"$deviceName\"", attempts = attempts)

                // Single merged pipe drains both stdout and stderr with one blocked reader instead of two.
                val outputJob = launch {
                    runCatching {
                        BufferedReader(InputStreamReader(process.inputStream), 4096).useLines { seq ->
                            seq.forEach { LogStore.process("I", it) }
                        }
                    }
                }

                wsWatcherJob?.cancel()
                wsWatcherJob = launch {
                    while (isActive && process.isAlive) {
                        val port = runCatching {
                            runtime.wsPortFile.takeIf { it.exists() }?.readText()?.trim()?.toIntOrNull()
                        }.getOrNull()
                        val addr = runCatching {
                            runtime.wsAddrFile.takeIf { it.exists() }?.readText()?.trim()
                                ?.takeIf { it.isNotBlank() } ?: "127.0.0.1"
                        }.getOrDefault("127.0.0.1")

                        if (port != null && port in 1..65535) {
                            ServiceStateHolder.updateSnapshot { it.copy(wsPort = port) }
                            wsClient.connect(addr, port)
                            break
                        }
                        delay(350L)
                    }
                }

                val exitCode = try {
                    process.waitFor()
                } catch (_: InterruptedException) {
                    stopSoloistProcess()
                    break
                } finally {
                    soloistProcess = null
                    outputJob.cancel()
                    wsWatcherJob?.cancel()
                    wsClient.disconnect()
                }

                if (manualStop) break

                val uptimeMs = System.currentTimeMillis() - startedAtMs
                LogStore.warn("Supervisor", "Soloist terminó con exit code $exitCode (uptime=${uptimeMs / 1000}s)")

                if (exitCode == EXIT_CODE_EXPIRED) {
                    setStatus(
                        ServiceStatus.EXPIRED,
                        "Build de Soloist expirado (90 días). Actualízalo desde la app.",
                        exitCode = exitCode,
                    )
                    LogStore.error("Supervisor", "Exit code 10 detectado: el binario de Spotify Soloist expiró.")
                    releaseAllPowerLocks()
                    break
                }

                if (uptimeMs < 5_000L) {
                    consecutiveFastCrashes++
                } else {
                    consecutiveFastCrashes = 0
                }
                if (consecutiveFastCrashes >= MAX_FAST_CRASHES) {
                    setStatus(
                        ServiceStatus.ERROR,
                        "Soloist falló $MAX_FAST_CRASHES veces seguidas al iniciar. Revisa los logs o actualiza el binario.",
                        exitCode = exitCode,
                        attempts = attempts,
                    )
                    LogStore.error("Supervisor", "Detenido auto-reinicio tras $MAX_FAST_CRASHES fallos rápidos consecutivos.")
                    releaseAllPowerLocks()
                    break
                }

                attempts = if (uptimeMs > 30_000L) {
                    backoffMs = 2_000L
                    1
                } else {
                    attempts + 1
                }

                setStatus(
                    ServiceStatus.RESTARTING,
                    "Proceso cerrado (código $exitCode). Reintentando en ${backoffMs / 1000}s...",
                    exitCode = exitCode,
                    attempts = attempts,
                )
                delay(backoffMs)
                backoffMs = min(backoffMs * 2, 30_000L)
            }
        }
    }

    private fun setStatus(
        status: ServiceStatus,
        message: String,
        exitCode: Int? = null,
        attempts: Int = ServiceStateHolder.snapshot.value.restartAttempts,
    ) {
        val next = ServiceSnapshot(
            status = status,
            statusMessage = message,
            wsPort = if (status == ServiceStatus.RUNNING) ServiceStateHolder.snapshot.value.wsPort else null,
            lastExitCode = exitCode ?: ServiceStateHolder.snapshot.value.lastExitCode,
            restartAttempts = attempts,
        )
        ServiceStateHolder.updateSnapshot { next }
        updateNotificationIfChanged(ServiceStateHolder.playback.value, next)
    }

    private fun cleanupOrphanSoloist(dataDir: File) {
        val pidFile = File(dataDir, "soloist.pid")
        if (!pidFile.exists()) return
        val pid = runCatching { pidFile.readText().trim().toIntOrNull() }.getOrNull()
        val myPid = android.os.Process.myPid()
        if (pid == null || pid <= 1 || pid == myPid) {
            runCatching { pidFile.delete() }
            return
        }
        val procDir = File("/proc/$pid")
        if (!procDir.exists()) {
            runCatching { pidFile.delete() }
            return
        }
        val cmdline = runCatching {
            File(procDir, "cmdline").readBytes().toString(Charsets.UTF_8).replace('\u0000', ' ')
        }.getOrDefault("")
        if (cmdline.contains("soloist") || cmdline.contains("libglibc_ld.so")) {
            runCatching { Os.kill(pid, OsConstants.SIGTERM) }
            val deadline = System.currentTimeMillis() + 500L
            while (procDir.exists() && System.currentTimeMillis() < deadline) {
                runCatching { Thread.sleep(50L) }
            }
            if (procDir.exists()) {
                runCatching { Os.kill(pid, OsConstants.SIGKILL) }
            }
            LogStore.warn("Supervisor", "Eliminado proceso soloist huérfano (pid=$pid)")
        }
        runCatching { pidFile.delete() }
    }

    private fun applyAudioQualityPrefs(dataDir: File, qualityMode: String) {
        val enumVal = when (qualityMode.lowercase()) {
            "low" -> 1
            "normal" -> 2
            "high" -> 3
            "very_high" -> 4
            "lossless" -> 5
            else -> 0 // auto
        }
        val updates = linkedMapOf(
            "audio.play_bitrate_non_metered_migrated" to "true",
            "audio.play_bitrate_enumeration" to enumVal.toString(),
            "audio.play_bitrate_non_metered_enumeration" to enumVal.toString(),
            "audio.sync_bitrate_enumeration" to enumVal.toString(),
        )

        val settingsDir = File(dataDir, "settings").apply { mkdirs() }
        val prefsFiles = mutableListOf(File(settingsDir, "prefs"))
        val usersDir = File(settingsDir, "Users")
        if (usersDir.isDirectory) {
            usersDir.listFiles()?.forEach { userDir ->
                if (userDir.isDirectory) {
                    prefsFiles.add(File(userDir, "prefs"))
                }
            }
        }

        runCatching {
            for (prefsFile in prefsFiles) {
                val lines = if (prefsFile.exists()) prefsFile.readLines().toMutableList() else mutableListOf()
                val seen = mutableSetOf<String>()
                for (i in lines.indices) {
                    val trimmed = lines[i].trim()
                    val eqIdx = trimmed.indexOf('=')
                    if (eqIdx > 0) {
                        val key = trimmed.substring(0, eqIdx).trim()
                        if (updates.containsKey(key)) {
                            lines[i] = "$key=${updates[key]}"
                            seen.add(key)
                        }
                    }
                }
                for ((key, value) in updates) {
                    if (key !in seen) {
                        lines.add("$key=$value")
                    }
                }
                prefsFile.parentFile?.mkdirs()
                prefsFile.writeText(lines.joinToString("\n", postfix = "\n"))
            }
            LogStore.info("Supervisor", "Calidad configurada en prefs: $qualityMode (enum=$enumVal)")
        }.onFailure {
            LogStore.warn("Supervisor", "No se pudo escribir prefs de calidad: ${it.message}")
        }
    }

    private suspend fun resumeAfterRestart(snap: PendingResumeSnapshot) {
        if (System.currentTimeMillis() - snap.capturedAtMs > 45_000L) return
        LogStore.info(
            "Supervisor",
            "Retomando reproducción tras reinicio: ${snap.trackUri} @ ${snap.positionMs / 1000}s (playing=${snap.wasPlaying})",
        )
        delay(450L)
        wsClient.activate()
        wsClient.requestState()

        repeat(14) {
            if (ServiceStateHolder.playback.value.trackUri.isNotBlank()) return@repeat
            delay(150L)
        }

        val live = ServiceStateHolder.playback.value
        if (live.trackUri == snap.trackUri) {
            if (snap.wasPlaying) {
                if (!live.isPlaying) wsClient.play()
                delay(450L)
                if (snap.positionMs > 1500L &&
                    kotlin.math.abs(ServiceStateHolder.playback.value.currentPositionMs() - snap.positionMs) > 2500L
                ) {
                    wsClient.seek(snap.positionMs)
                }
            } else {
                if (snap.positionMs > 1500L) {
                    wsClient.seek(snap.positionMs)
                }
                if (ServiceStateHolder.playback.value.isPlaying) {
                    delay(200L)
                    wsClient.pause()
                }
            }
        } else {
            wsClient.playUri(snap.trackUri)
            repeat(16) {
                if (ServiceStateHolder.playback.value.trackUri == snap.trackUri) return@repeat
                delay(150L)
            }
            delay(300L)
            if (snap.positionMs > 1500L) {
                wsClient.seek(snap.positionMs)
            }
            if (!snap.wasPlaying) {
                delay(250L)
                wsClient.pause()
            }
        }
    }

    private fun stopSoloistProcess() {
        val proc = soloistProcess ?: return
        soloistProcess = null
        runCatching { proc.destroy() }
        runCatching {
            if (!proc.waitFor(400, TimeUnit.MILLISECONDS)) {
                proc.destroyForcibly()
            }
        }
    }

    private fun createNotificationChannel() {
        ensureNotificationChannel(this)
    }

    private fun localizedResContext(): Context {
        val lang = app.preferences.settings.value.appLanguage
        if (lang == "system") {
            cachedLocaleTag = "system"
            cachedResContext = null
            return this
        }
        val existing = cachedResContext
        if (existing != null && cachedLocaleTag == lang) return existing
        val locale = java.util.Locale.forLanguageTag(lang)
        val cfg = android.content.res.Configuration(resources.configuration)
        cfg.setLocale(locale)
        return createConfigurationContext(cfg).also {
            cachedLocaleTag = lang
            cachedResContext = it
        }
    }

    private fun buildNotificationKey(playback: PlaybackUiState, snap: ServiceSnapshot): NotificationKey {
        val settings = app.preferences.settings.value
        return NotificationKey(
            status = snap.status,
            statusMessage = snap.statusMessage,
            deviceName = settings.deviceName,
            hasTrack = playback.hasTrack,
            title = playback.title,
            artist = playback.artist,
            album = playback.album,
            isPlaying = playback.isPlaying,
            appLanguage = settings.appLanguage,
        )
    }

    private fun buildNotification(playback: PlaybackUiState, snap: ServiceSnapshot): Notification {
        val res = localizedResContext()
        val title = when {
            snap.status == ServiceStatus.EXPIRED -> res.getString(R.string.notif_expired_title)
            playback.hasTrack -> playback.title
            else -> app.preferences.settings.value.deviceName
        }

        val subtitle = when {
            snap.status == ServiceStatus.EXPIRED -> res.getString(R.string.notif_expired_subtitle)
            playback.hasTrack -> listOf(playback.artist, playback.album).filter { it.isNotBlank() }.joinToString(" · ")
            snap.status == ServiceStatus.RUNNING -> res.getString(R.string.notif_ready)
            else -> snap.statusMessage
        }

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_spoticast)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setContentIntent(openAppPendingIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)

        if (playback.hasTrack && snap.status == ServiceStatus.RUNNING) {
            builder.addAction(
                android.R.drawable.ic_media_previous,
                res.getString(R.string.notif_action_prev),
                prevActionIntent,
            )
            builder.addAction(
                if (playback.isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                res.getString(if (playback.isPlaying) R.string.notif_action_pause else R.string.notif_action_play),
                playPauseActionIntent,
            )
            builder.addAction(
                android.R.drawable.ic_media_next,
                res.getString(R.string.notif_action_next),
                nextActionIntent,
            )
            builder.addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                res.getString(R.string.notif_action_stop),
                stopActionIntent,
            )
            builder.setStyle(MediaStyle().setShowActionsInCompactView(1, 2, 3))
        } else {
            builder.addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                res.getString(R.string.notif_action_stop),
                stopActionIntent,
            )
            builder.setStyle(MediaStyle().setShowActionsInCompactView(0))
        }

        return builder.build()
    }

    private fun updateNotificationIfChanged(playback: PlaybackUiState, snap: ServiceSnapshot) {
        val key = buildNotificationKey(playback, snap)
        if (key == lastNotificationKey) return
        lastNotificationKey = key
        notificationManager.notify(NOTIFICATION_ID, buildNotification(playback, snap))
    }

    private fun serviceActionIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, SoloistService::class.java).apply { this.action = action }
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun syncScheduledPlaybackJob() {
        scheduledPlaybackJob?.cancel()
        scheduledPlaybackJob = null

        val schedule = app.preferences.getScheduledPlayback()
        ServiceStateHolder.updateScheduledPlayback(schedule)
        if (schedule == null) return

        scheduledPlaybackJob = serviceScope.launch {
            val formatted = ScheduledTimeCalculator.formatTimeHms(
                schedule.hour,
                schedule.minute,
                schedule.second,
            )
            LogStore.info("Scheduler", "Programado \"${schedule.title}\" para las $formatted")

            while (isActive) {
                val remaining = schedule.targetEpochMs - System.currentTimeMillis()
                when {
                    remaining <= 0L -> break
                    remaining > 5_000L -> delay((remaining - 3_000L).coerceAtMost(30_000L))
                    remaining > 250L -> delay(remaining - 100L)
                    else -> delay(remaining.coerceAtMost(20L))
                }
            }
            if (!isActive) return@launch
            fireScheduledPlayback(schedule)
        }
    }

    private suspend fun fireScheduledPlayback(schedule: ScheduledPlayback) {
        // Suppress the 1.8s incoming cast SFX/mute gate so the track starts on the exact second
        suppressConnectFeedbackUntilMs = System.currentTimeMillis() + 5_000L
        app.preferences.setScheduledPlayback(null)
        ServiceStateHolder.updateScheduledPlayback(null)

        val waitDeadline = System.currentTimeMillis() + 4_000L
        while (!wsClient.state.value.wsConnected && System.currentTimeMillis() < waitDeadline) {
            delay(100L)
        }

        val state = wsClient.state.value
        if (!state.wsConnected || !state.loggedIn) {
            val reason = "Soloist no está conectado a Spotify Connect"
            LogStore.error("Scheduler", "No se pudo disparar \"${schedule.title}\": $reason")
            ServiceStateHolder.emitScheduleEvent(ScheduleEvent.Failed(schedule.title, reason))
            return
        }

        if (!state.isActiveDevice) {
            wsClient.activate()
            delay(180L)
        }
        val desiredVol = schedule.targetVolume?.coerceIn(0, 100)
        if (desiredVol != null) {
            wsClient.setVolume(desiredVol)
        }
        wsClient.playUri(schedule.trackUri)
        val volSuffix = desiredVol?.let { " · vol=$it%" }.orEmpty()
        LogStore.info(
            "Scheduler",
            "Reproduciendo tema programado: \"${schedule.title}\" (${schedule.trackUri})$volSuffix",
        )
        ServiceStateHolder.emitScheduleEvent(ScheduleEvent.Fired(schedule.title))

        // Safety confirmation in case Soloist was waking up or already paused on the same track
        delay(800L)
        val live = ServiceStateHolder.playback.value
        if (desiredVol != null && live.volume != desiredVol) {
            wsClient.setVolume(desiredVol)
        }
        if (live.trackUri != schedule.trackUri) {
            wsClient.playUri(schedule.trackUri)
        } else if (!live.isPlaying) {
            wsClient.seek(0L)
            wsClient.play()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        manualStop = true
        connectGateTimeoutJob?.cancel()
        connectGateTimeoutJob = null
        connectFeedbackJob?.cancel()
        connectFeedbackJob = null
        connectAudioGateActive = false
        ConnectFeedbackEngine.stop(this)
        scheduledPlaybackJob?.cancel()
        scheduledPlaybackJob = null
        resumeJob?.cancel()
        wsWatcherJob?.cancel()
        supervisorJob?.cancel()
        wsClient.disconnect()
        ServiceStateHolder.commandClient = null
        stopSoloistProcess()
        audioBridge?.close()
        dnsBridge?.close()
        releaseAllPowerLocks()
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        const val CHANNEL_ID = "spoticast_playback"
        const val NOTIFICATION_ID = 1001
        const val EXIT_CODE_EXPIRED = 10
        private const val MAX_FAST_CRASHES = 5
        private const val CONNECT_GATE_RELEASE_MS =
            (ConnectFeedbackEngine.FORWARD_DURATION_MS * 84L) / 100L

        const val ACTION_START = "dev.spoticast.app.action.START"
        const val ACTION_STOP = "dev.spoticast.app.action.STOP"
        const val ACTION_RESTART = "dev.spoticast.app.action.RESTART"
        const val ACTION_PLAY_PAUSE = "dev.spoticast.app.action.PLAY_PAUSE"
        const val ACTION_NEXT = "dev.spoticast.app.action.NEXT"
        const val ACTION_PREV = "dev.spoticast.app.action.PREV"
        const val ACTION_SYNC_SCHEDULE = "dev.spoticast.app.action.SYNC_SCHEDULE"

        fun start(context: Context) {
            val intent = Intent(context, SoloistService::class.java).apply { action = ACTION_START }
            ContextCompat.startForegroundService(context, intent)
        }

        fun restart(context: Context) {
            val intent = Intent(context, SoloistService::class.java).apply { action = ACTION_RESTART }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, SoloistService::class.java).apply { action = ACTION_STOP }
            context.startService(intent)
        }

        fun schedulePlayback(context: Context, schedule: ScheduledPlayback) {
            val app = context.applicationContext as SpoticastApp
            app.preferences.setScheduledPlayback(schedule)
            ServiceStateHolder.updateScheduledPlayback(schedule)
            ServiceStateHolder.emitScheduleEvent(null)
            val intent = Intent(context, SoloistService::class.java).apply { action = ACTION_SYNC_SCHEDULE }
            ContextCompat.startForegroundService(context, intent)
        }

        fun cancelScheduledPlayback(context: Context) {
            val app = context.applicationContext as SpoticastApp
            app.preferences.setScheduledPlayback(null)
            ServiceStateHolder.updateScheduledPlayback(null)
            if (ServiceStateHolder.snapshot.value.status != ServiceStatus.STOPPED) {
                val intent = Intent(context, SoloistService::class.java).apply { action = ACTION_SYNC_SCHEDULE }
                runCatching { context.startService(intent) }
            }
        }

        /**
         * Ensures the playback notification channel exists. Returns true when newly
         * created (on Android 13+ with targetSdk < 33 this triggers the system
         * notification permission prompt immediately).
         */
        fun ensureNotificationChannel(context: Context): Boolean {
            val nm = context.getSystemService(NotificationManager::class.java)
            val existed = nm.getNotificationChannel(CHANNEL_ID) != null
            if (!existed) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.notification_channel_name),
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = context.getString(R.string.notification_channel_desc)
                    setShowBadge(false)
                }
                nm.createNotificationChannel(channel)
            }
            return !existed
        }
    }
}
