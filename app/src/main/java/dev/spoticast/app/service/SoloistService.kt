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
import dev.spoticast.app.ws.PlaybackUiState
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

    private val _connectPulse = MutableStateFlow(0L)
    val connectPulse: StateFlow<Long> = _connectPulse.asStateFlow()

    private val _disconnectPulse = MutableStateFlow(0L)
    val disconnectPulse: StateFlow<Long> = _disconnectPulse.asStateFlow()

    @Volatile
    var isUiInForeground: Boolean = false

    @Volatile
    internal var commandClient: SoloistWebSocketClient? = null

    @Volatile
    internal var onReleaseConnectAudioGate: (() -> Unit)? = null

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

    fun releaseConnectAudioGate() {
        onReleaseConnectAudioGate?.invoke()
    }

    fun updateSnapshot(transform: (ServiceSnapshot) -> ServiceSnapshot) {
        _snapshot.value = transform(_snapshot.value)
    }

    fun updatePlayback(state: PlaybackUiState) {
        _playback.value = state
    }

    fun resetPlayback() {
        _playback.value = PlaybackUiState()
    }
}

class SoloistService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    private var audioBridge: AudioBridgeServer? = null
    private var dnsBridge: DnsBridgeServer? = null
    private lateinit var wsClient: SoloistWebSocketClient

    private data class PendingResumeSnapshot(
        val trackUri: String,
        val positionMs: Long,
        val wasPlaying: Boolean,
        val capturedAtMs: Long = System.currentTimeMillis(),
    )

    private var supervisorJob: Job? = null
    private var wsWatcherJob: Job? = null
    private var resumeJob: Job? = null
    private var connectGateTimeoutJob: Job? = null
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
    private var connectAudioGateActive = false
    @Volatile
    private var soloistProcess: Process? = null
    @Volatile
    private var manualStop = false

    private val app get() = application as SpoticastApp

    /**
     * Mutes ONLY the local Android AudioTrack output until the camera bubble
     * animation finishes. Never sends unsolicited pause/play commands over
     * Soloist's WebSocket so Spotify Connect handshakes (especially from
     * Spotify Desktop) stay 100% undisturbed.
     */
    private fun engageConnectAnimationGate(notifyBridge: Boolean): Boolean {
        if (!ServiceStateHolder.isUiInForeground) return false
        if (pendingResume != null || resumeJob?.isActive == true) return false
        if (connectAudioGateActive) return true

        val triggered = ServiceStateHolder.triggerConnectPulse()
        if (!triggered) return false

        connectAudioGateActive = true
        if (notifyBridge) {
            audioBridge?.setAnimationGate(true)
        }

        connectGateTimeoutJob?.cancel()
        connectGateTimeoutJob = serviceScope.launch {
            delay(2_700L)
            releaseConnectAnimationGate()
        }
        LogStore.info("Connect", "Audio local retenido hasta finalizar la animación de conexión")
        return true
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
        ServiceStateHolder.onReleaseConnectAudioGate = { releaseConnectAnimationGate() }
        wsClient = SoloistWebSocketClient(serviceScope) { state ->
            ServiceStateHolder.updatePlayback(state)
            if (state.wsConnected) {
                if (!state.isActiveDevice) {
                    if (wasActiveConnectDevice) {
                        lastDisconnectedAtMs = System.currentTimeMillis()
                        if (pendingResume == null &&
                            resumeJob?.isActive != true &&
                            ServiceStateHolder.isUiInForeground
                        ) {
                            LogStore.info("Connect", "Reproducción transferida a otro dispositivo")
                            ServiceStateHolder.triggerDisconnectPulse()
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
                        if (ServiceStateHolder.isUiInForeground) {
                            engageConnectAnimationGate(notifyBridge = true)
                        } else {
                            ServiceStateHolder.triggerConnectPulse()
                        }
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
            updateNotification(state, ServiceStateHolder.snapshot.value)
        }
        ServiceStateHolder.commandClient = wsClient
        acquireLocks()
        startBridges()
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
                lastKnownPlayback = PlaybackUiState()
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
                releaseLocks()
                ServiceStateHolder.updateSnapshot {
                    ServiceSnapshot(ServiceStatus.STOPPED, getString(R.string.settings_btn_stop))
                }
                ServiceStateHolder.resetPlayback()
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

            ACTION_RESTART -> {
                manualStop = false
                if (audioBridge == null || dnsBridge == null) startBridges()
                if (wakeLock?.isHeld != true) acquireLocks()
                startForegroundCompat(buildNotification(ServiceStateHolder.playback.value, ServiceStateHolder.snapshot.value))
                restartSupervisor()
                return START_STICKY
            }

            else -> {
                manualStop = false
                if (audioBridge == null || dnsBridge == null) startBridges()
                if (wakeLock?.isHeld != true) acquireLocks()
                startForegroundCompat(buildNotification(ServiceStateHolder.playback.value, ServiceStateHolder.snapshot.value))
                if (supervisorJob?.isActive != true) {
                    restartSupervisor()
                }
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

    private fun acquireLocks() {
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "spoticast:soloist_wakelock").apply {
                setReferenceCounted(false)
                acquire()
            }
        }.onFailure { LogStore.warn("Service", "No se pudo adquirir WakeLock: ${it.message}") }

        runCatching {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            @Suppress("DEPRECATION")
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wm.createWifiLock(mode, "spoticast:soloist_wifilock").apply {
                setReferenceCounted(false)
                acquire()
            }
            multicastLock = wm.createMulticastLock("spoticast:mdns").apply {
                setReferenceCounted(false)
                acquire()
            }
        }.onFailure { LogStore.warn("Service", "No se pudo adquirir Wifi/MulticastLock: ${it.message}") }
    }

    private fun releaseLocks() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
        runCatching { if (multicastLock?.isHeld == true) multicastLock?.release() }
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
                    ServiceStateHolder.isUiInForeground &&
                    pendingResume == null &&
                    resumeJob?.isActive != true
                ) {
                    engageConnectAnimationGate(notifyBridge = false)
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
                    break
                }
                if (!runtime.isSoloistInstalled()) {
                    setStatus(ServiceStatus.ERROR, "Binario de Soloist no instalado")
                    LogStore.error("Supervisor", "Binario de Soloist no encontrado en filesDir.")
                    break
                }
                if (!runtime.isRuntimePackaged()) {
                    setStatus(ServiceStatus.ERROR, "Runtime glibc no empaquetado en este APK")
                    LogStore.error("Supervisor", "Faltan librerías en nativeLibraryDir (${runtime.nativeLibDir})")
                    break
                }

                val env = try {
                    runtime.prepareEnvironment()
                } catch (e: Exception) {
                    setStatus(ServiceStatus.ERROR, "Error preparando entorno: ${e.message}")
                    LogStore.error("Supervisor", "prepareEnvironment falló: ${e.message}")
                    break
                }

                // Clean up any orphan soloist process left behind after a previous SIGKILL
                cleanupOrphanSoloist(env.dataDir)

                // Apply desired audio quality enumeration to Soloist's prefs files before launch
                applyAudioQualityPrefs(env.dataDir, settings.audioQuality)

                // Clear stale ws discovery files before launching
                runCatching { runtime.wsAddrFile.delete() }
                runCatching { runtime.wsPortFile.delete() }

                val audioPort = audioBridge?.port ?: -1
                val dnsPort = dnsBridge?.port ?: -1
                val deviceName = settings.deviceName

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
                    add(settings.lastVolume.coerceIn(0, 100).toString())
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

                // Stream stdout & stderr into LogStore
                val outJob = launch {
                    runCatching {
                        BufferedReader(InputStreamReader(process.inputStream)).useLines { seq ->
                            seq.forEach { LogStore.process("I", it) }
                        }
                    }
                }
                val errJob = launch {
                    runCatching {
                        BufferedReader(InputStreamReader(process.errorStream)).useLines { seq ->
                            seq.forEach { LogStore.process("W", it) }
                        }
                    }
                }

                // Watch ws.port and attach local WebSocket client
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
                    outJob.cancel()
                    errJob.cancel()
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
        updateNotification(ServiceStateHolder.playback.value, next)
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
            if (!proc.waitFor(400, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                proc.destroyForcibly()
            }
        }
    }

    private fun createNotificationChannel() {
        ensureNotificationChannel(this)
    }

    private fun localizedResContext(): Context {
        val lang = app.preferences.settings.value.appLanguage
        if (lang == "system") return this
        val locale = java.util.Locale.forLanguageTag(lang)
        val cfg = android.content.res.Configuration(resources.configuration)
        cfg.setLocale(locale)
        return createConfigurationContext(cfg)
    }

    private fun buildNotification(playback: PlaybackUiState, snap: ServiceSnapshot): Notification {
        val res = localizedResContext()
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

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
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)

        if (playback.hasTrack && snap.status == ServiceStatus.RUNNING) {
            builder.addAction(
                android.R.drawable.ic_media_previous,
                res.getString(R.string.notif_action_prev),
                serviceActionIntent(ACTION_PREV, 1),
            )
            builder.addAction(
                if (playback.isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                res.getString(if (playback.isPlaying) R.string.notif_action_pause else R.string.notif_action_play),
                serviceActionIntent(ACTION_PLAY_PAUSE, 2),
            )
            builder.addAction(
                android.R.drawable.ic_media_next,
                res.getString(R.string.notif_action_next),
                serviceActionIntent(ACTION_NEXT, 3),
            )
            builder.addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                res.getString(R.string.notif_action_stop),
                serviceActionIntent(ACTION_STOP, 4),
            )
            // Keep Play/Pause, Next, and Stop visible in compact view
            builder.setStyle(MediaStyle().setShowActionsInCompactView(1, 2, 3))
        } else {
            builder.addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                res.getString(R.string.notif_action_stop),
                serviceActionIntent(ACTION_STOP, 4),
            )
            builder.setStyle(MediaStyle().setShowActionsInCompactView(0))
        }

        return builder.build()
    }

    private fun updateNotification(playback: PlaybackUiState, snap: ServiceSnapshot) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, buildNotification(playback, snap))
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

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        manualStop = true
        connectGateTimeoutJob?.cancel()
        connectGateTimeoutJob = null
        connectAudioGateActive = false
        ServiceStateHolder.onReleaseConnectAudioGate = null
        resumeJob?.cancel()
        wsWatcherJob?.cancel()
        supervisorJob?.cancel()
        wsClient.disconnect()
        ServiceStateHolder.commandClient = null
        stopSoloistProcess()
        audioBridge?.close()
        dnsBridge?.close()
        releaseLocks()
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        const val CHANNEL_ID = "spoticast_playback"
        const val NOTIFICATION_ID = 1001
        const val EXIT_CODE_EXPIRED = 10
        private const val MAX_FAST_CRASHES = 5

        const val ACTION_START = "dev.spoticast.app.action.START"
        const val ACTION_STOP = "dev.spoticast.app.action.STOP"
        const val ACTION_RESTART = "dev.spoticast.app.action.RESTART"
        const val ACTION_PLAY_PAUSE = "dev.spoticast.app.action.PLAY_PAUSE"
        const val ACTION_NEXT = "dev.spoticast.app.action.NEXT"
        const val ACTION_PREV = "dev.spoticast.app.action.PREV"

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
