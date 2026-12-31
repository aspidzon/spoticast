package dev.spoticast.app.ws

import dev.spoticast.app.runtime.LogStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit

/**
 * Pure JSON event reducer for Spotify Soloist's local WebSocket API.
 * Kept separate from networking so it can be unit tested directly.
 */
object SoloistProtocolParser {
    val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    fun applyEvent(current: PlaybackUiState, rawJson: String): PlaybackUiState =
        applyEventWithType(current, rawJson).second

    fun applyEventWithType(current: PlaybackUiState, rawJson: String): Pair<String?, PlaybackUiState> {
        val obj = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull()
            ?: return null to current
        val type = obj["type"]?.jsonPrimitive?.content ?: return null to current

        val next = when (type) {
            "auth_state" -> current.copy(
                loggedIn = obj["logged_in"]?.jsonPrimitive?.booleanOrNull ?: current.loggedIn,
                isActiveDevice = obj["is_active"]?.jsonPrimitive?.booleanOrNull ?: current.isActiveDevice,
                deviceName = obj["device_name"]?.jsonPrimitive?.content ?: current.deviceName,
            )

            "playback_state" -> applyPlaybackState(current, obj)

            "track_changed" -> {
                val item = obj["item"]?.let {
                    runCatching { json.decodeFromJsonElement<SoloistEntity>(it) }.getOrNull()
                } ?: return type to current
                val quality = obj["audio_quality"]?.let {
                    runCatching { json.decodeFromJsonElement<SoloistAudioQuality>(it) }.getOrNull()
                }
                current.copy(
                    trackUri = item.uri,
                    title = item.displayName,
                    artist = item.artistsLabel,
                    album = item.albumName,
                    coverUrl = item.bestCoverUrl,
                    durationMs = item.durationMs,
                    qualityBadge = quality?.badgeLabel ?: current.qualityBadge,
                )
            }

            "audio_quality_changed" -> {
                val qualityElement = obj["audio_quality"] ?: obj
                val quality = runCatching {
                    json.decodeFromJsonElement<SoloistAudioQuality>(qualityElement)
                }.getOrNull()
                current.copy(qualityBadge = quality?.badgeLabel ?: current.qualityBadge)
            }

            "playback_changed" -> {
                val status = obj["status"]?.jsonPrimitive?.content ?: current.status
                val speed = if (status == "playing") {
                    if (current.positionSpeed > 0.0) current.positionSpeed else 1.0
                } else {
                    0.0
                }
                current.copy(status = status, positionSpeed = speed)
            }

            "volume_changed" -> {
                val vol = obj["volume"]?.jsonPrimitive?.intOrNull ?: current.volume
                current.copy(volume = vol.coerceIn(0, 100))
            }

            "device_changed" -> current.copy(
                isActiveDevice = obj["is_active"]?.jsonPrimitive?.booleanOrNull ?: current.isActiveDevice,
                deviceName = obj["device_name"]?.jsonPrimitive?.content ?: current.deviceName,
            )

            "options_changed" -> {
                val opts = obj["options"]?.let {
                    runCatching { json.decodeFromJsonElement<SoloistOptions>(it) }.getOrNull()
                } ?: return type to current
                current.copy(
                    shuffle = opts.shuffle,
                    repeatMode = opts.repeat.lowercase(),
                )
            }

            "position_sync" -> {
                val pos = obj["position"]?.let {
                    runCatching { json.decodeFromJsonElement<SoloistPosition>(it) }.getOrNull()
                } ?: return type to current
                current.copy(
                    positionAnchorMs = pos.positionMs,
                    positionTimestampMs = pos.timestampMs,
                    positionSpeed = pos.speed,
                )
            }

            "error" -> current.copy(
                lastError = obj["message"]?.jsonPrimitive?.content,
            )

            else -> current
        }
        return type to next
    }

    fun parseQueueEvent(rawJson: String): List<SoloistEntity>? {
        val obj = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull()
            ?: return null
        if (obj["type"]?.jsonPrimitive?.content != "queue_changed") return null
        val upcoming = obj["upcoming"]?.let { elem ->
            runCatching {
                elem.jsonArray.mapNotNull { item ->
                    runCatching { json.decodeFromJsonElement<SoloistEntity>(item) }.getOrNull()
                }
            }.getOrNull()
        } ?: emptyList()
        return upcoming.filter { it.uri.startsWith("spotify:track:") && it.displayName.isNotBlank() }
    }

    private fun applyPlaybackState(current: PlaybackUiState, obj: JsonObject): PlaybackUiState {
        val status = obj["status"]?.jsonPrimitive?.content ?: current.status
        val item = obj["item"]?.let {
            runCatching { json.decodeFromJsonElement<SoloistEntity>(it) }.getOrNull()
        }
        val pos = obj["position"]?.let {
            runCatching { json.decodeFromJsonElement<SoloistPosition>(it) }.getOrNull()
        }
        val quality = obj["audio_quality"]?.let {
            runCatching { json.decodeFromJsonElement<SoloistAudioQuality>(it) }.getOrNull()
        }
        val options = obj["options"]?.let {
            runCatching { json.decodeFromJsonElement<SoloistOptions>(it) }.getOrNull()
        }
        return current.copy(
            status = status,
            isActiveDevice = obj["is_active"]?.jsonPrimitive?.booleanOrNull ?: current.isActiveDevice,
            volume = obj["volume"]?.jsonPrimitive?.intOrNull?.coerceIn(0, 100) ?: current.volume,
            trackUri = item?.uri ?: current.trackUri,
            title = item?.displayName ?: current.title,
            artist = item?.artistsLabel ?: current.artist,
            album = item?.albumName ?: current.album,
            coverUrl = item?.bestCoverUrl ?: current.coverUrl,
            durationMs = item?.durationMs ?: current.durationMs,
            positionAnchorMs = pos?.positionMs ?: current.positionAnchorMs,
            positionTimestampMs = pos?.timestampMs ?: current.positionTimestampMs,
            positionSpeed = pos?.speed ?: current.positionSpeed,
            shuffle = options?.shuffle ?: current.shuffle,
            repeatMode = options?.repeat?.lowercase() ?: current.repeatMode,
            qualityBadge = quality?.badgeLabel ?: current.qualityBadge,
            lastError = null,
        )
    }

    fun buildCommand(command: String, builder: (kotlinx.serialization.json.JsonObjectBuilder.() -> Unit)? = null): String {
        return buildJsonObject {
            put("type", "command")
            put("command", command)
            builder?.invoke(this)
        }.toString()
    }
}

class SoloistWebSocketClient internal constructor(
    private val scope: CoroutineScope,
    private val onStateChanged: (PlaybackUiState) -> Unit,
    private val nowEpochMsProvider: () -> Long,
    private val sendOverride: ((String) -> Boolean)?,
    baseHttpClient: OkHttpClient? = null,
    private val onQueueChanged: (List<SoloistEntity>) -> Unit = {},
) {
    constructor(
        scope: CoroutineScope,
        baseHttpClient: OkHttpClient? = null,
        onQueueChanged: (List<SoloistEntity>) -> Unit = {},
        onStateChanged: (PlaybackUiState) -> Unit = {},
    ) : this(
        scope = scope,
        onStateChanged = onStateChanged,
        nowEpochMsProvider = { System.currentTimeMillis() },
        sendOverride = null,
        baseHttpClient = baseHttpClient,
        onQueueChanged = onQueueChanged,
    )

    // No periodic pingInterval: socket runs over local loopback to a supervised child process,
    // so kernel TCP FIN/RST signals closure immediately without 20s wakeups.
    private val httpClient: OkHttpClient by lazy {
        (baseHttpClient?.newBuilder() ?: OkHttpClient.Builder())
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(0, TimeUnit.MILLISECONDS)
            .build()
    }

    private val _state = MutableStateFlow(PlaybackUiState())
    val state: StateFlow<PlaybackUiState> = _state.asStateFlow()

    private val trackChangeSeq = MutableStateFlow(0L)
    private val positionSyncSeq = MutableStateFlow(0L)

    @Volatile
    private var webSocket: WebSocket? = null
    private var reconnectJob: Job? = null
    private var skipPrevJob: Job? = null
    @Volatile
    private var targetUrl: String? = null
    @Volatile
    private var reconnectDelayMs: Long = 1_500L

    fun connect(host: String, port: Int) {
        val url = "ws://$host:$port"
        if (targetUrl == url && webSocket != null) return
        disconnect()
        targetUrl = url
        reconnectDelayMs = 1_500L
        openSocket(url)
    }

    private fun scheduleReconnect(url: String) {
        if (targetUrl != url) return
        if (reconnectJob?.isActive == true) return
        val waitMs = reconnectDelayMs
        reconnectDelayMs = (reconnectDelayMs * 2L).coerceAtMost(15_000L)
        reconnectJob = scope.launch {
            delay(waitMs)
            if (isActive && targetUrl == url && webSocket == null) {
                openSocket(url)
            }
        }
    }

    private fun openSocket(url: String) {
        val request = Request.Builder().url(url).build()
        val listener = object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                webSocket = ws
                reconnectDelayMs = 1_500L
                reconnectJob?.cancel()
                reconnectJob = null
                LogStore.info("WS", "Conectado a $url")
                updateState { it.copy(wsConnected = true, lastError = null) }
                sendRaw(SoloistProtocolParser.buildCommand("get_auth_state"))
            }

            override fun onMessage(ws: WebSocket, text: String) {
                handleIncomingMessage(text)
            }

            override fun onClosing(ws: WebSocket, code: Int, reason: String) {
                ws.close(1000, null)
            }

            override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                if (webSocket === ws) webSocket = null
                updateState { it.copy(wsConnected = false) }
                scheduleReconnect(url)
            }

            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                if (webSocket === ws) webSocket = null
                updateState { it.copy(wsConnected = false) }
                scheduleReconnect(url)
            }
        }
        webSocket = httpClient.newWebSocket(request, listener)
    }

    internal fun handleIncomingMessage(text: String) {
        val (eventType, nextState) = SoloistProtocolParser.applyEventWithType(_state.value, text)
        if (eventType == "queue_changed") {
            SoloistProtocolParser.parseQueueEvent(text)?.let(onQueueChanged)
            return
        }
        _state.value = nextState
        onStateChanged(nextState)
        when (eventType) {
            "track_changed" -> {
                trackChangeSeq.value += 1L
                requestState()
            }
            "position_sync", "playback_state" -> {
                positionSyncSeq.value += 1L
            }
        }
    }

    private fun updateState(transform: (PlaybackUiState) -> PlaybackUiState) {
        val next = transform(_state.value)
        _state.value = next
        onStateChanged(next)
    }

    private fun sendRaw(jsonText: String): Boolean {
        sendOverride?.let { return it(jsonText) }
        val ws = webSocket ?: return false
        return ws.send(jsonText)
    }

    fun play() {
        sendRaw(SoloistProtocolParser.buildCommand("play"))
    }

    fun playUri(uri: String) {
        if (uri.isBlank()) return
        sendRaw(SoloistProtocolParser.buildCommand("play") { put("uri", uri) })
    }

    fun activate() {
        sendRaw(SoloistProtocolParser.buildCommand("activate"))
    }

    fun pause() {
        sendRaw(SoloistProtocolParser.buildCommand("pause"))
    }

    fun togglePlayPause() {
        if (_state.value.isPlaying) pause() else play()
    }

    fun skipNext() {
        skipPrevJob?.cancel()
        sendRaw(SoloistProtocolParser.buildCommand("skip_next"))
    }

    fun skipPrevious() {
        skipPrevJob?.cancel()
        sendRaw(SoloistProtocolParser.buildCommand("skip_prev"))
    }

    /**
     * Jumps directly to the previous track, bypassing Spotify's default behavior of
     * restarting the current track when playback is past ~3 seconds.
     */
    fun skipPreviousTrack() {
        skipPrevJob?.cancel()
        val snapshot = _state.value
        val initialUri = snapshot.trackUri
        val initialPosMs = snapshot.currentPositionMs(nowEpochMsProvider())
        val initialTrackSeq = trackChangeSeq.value
        val initialPosSeq = positionSyncSeq.value

        sendRaw(SoloistProtocolParser.buildCommand("skip_prev"))

        if (initialUri.isBlank() || initialPosMs < 1_000L) return

        skipPrevJob = scope.launch {
            val restarted = withTimeoutOrNull(650L) {
                combine(trackChangeSeq, positionSyncSeq, _state) { tSeq, pSeq, st ->
                    Triple(tSeq, pSeq, st)
                }.mapNotNull { (tSeq, pSeq, st) ->
                    when {
                        // Track already changed to the previous song — no second skip needed.
                        tSeq != initialTrackSeq || (st.trackUri.isNotBlank() && st.trackUri != initialUri) -> false
                        // Soloist reset playback position back near 0 on the same track — it restarted.
                        pSeq != initialPosSeq &&
                            st.positionAnchorMs < 1_000L &&
                            st.positionAnchorMs + 1_000L < initialPosMs -> true
                        else -> null
                    }
                }.first()
            }

            if (restarted == true) {
                // Brief settle window in case position_sync(0) arrived right before track_changed.
                delay(120L)
            }

            val stillSameTrack = trackChangeSeq.value == initialTrackSeq &&
                _state.value.trackUri == initialUri
            if (stillSameTrack && (restarted == true || (restarted == null && initialPosMs >= 3_000L))) {
                sendRaw(SoloistProtocolParser.buildCommand("skip_prev"))
            }
        }
    }

    fun seek(positionMs: Long) {
        val safe = positionMs.coerceAtLeast(0L)
        sendRaw(SoloistProtocolParser.buildCommand("seek") { put("position_ms", safe) })
    }

    fun setVolume(volume: Int) {
        val safe = volume.coerceIn(0, 100)
        sendRaw(SoloistProtocolParser.buildCommand("set_volume") { put("volume", safe) })
        updateState { it.copy(volume = safe) }
    }

    fun setShuffle(enabled: Boolean) {
        sendRaw(SoloistProtocolParser.buildCommand("set_shuffle") { put("enabled", enabled) })
    }

    fun cycleRepeatMode() {
        when (_state.value.repeatMode) {
            "off" -> {
                sendRaw(SoloistProtocolParser.buildCommand("set_repeat_track") { put("enabled", false) })
                sendRaw(SoloistProtocolParser.buildCommand("set_repeat_context") { put("enabled", true) })
            }
            "context" -> {
                sendRaw(SoloistProtocolParser.buildCommand("set_repeat_context") { put("enabled", false) })
                sendRaw(SoloistProtocolParser.buildCommand("set_repeat_track") { put("enabled", true) })
            }
            else -> {
                sendRaw(SoloistProtocolParser.buildCommand("set_repeat_track") { put("enabled", false) })
                sendRaw(SoloistProtocolParser.buildCommand("set_repeat_context") { put("enabled", false) })
            }
        }
    }

    fun requestState() {
        sendRaw(SoloistProtocolParser.buildCommand("get_state"))
    }

    fun requestQueue(limit: Int = 10) {
        sendRaw(SoloistProtocolParser.buildCommand("get_queue") { put("limit", limit) })
    }

    fun disconnect() {
        targetUrl = null
        skipPrevJob?.cancel()
        skipPrevJob = null
        reconnectJob?.cancel()
        reconnectJob = null
        webSocket?.close(1000, "Service stop")
        webSocket = null
        updateState { PlaybackUiState(wsConnected = false) }
    }
}
