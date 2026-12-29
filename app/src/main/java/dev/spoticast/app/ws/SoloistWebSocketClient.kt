package dev.spoticast.app.ws

import dev.spoticast.app.runtime.LogStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull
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

    fun applyEvent(current: PlaybackUiState, rawJson: String): PlaybackUiState {
        val obj = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull()
            ?: return current
        val type = obj["type"]?.jsonPrimitive?.content ?: return current

        return when (type) {
            "auth_state" -> current.copy(
                loggedIn = obj["logged_in"]?.jsonPrimitive?.booleanOrNull ?: current.loggedIn,
                isActiveDevice = obj["is_active"]?.jsonPrimitive?.booleanOrNull ?: current.isActiveDevice,
                deviceName = obj["device_name"]?.jsonPrimitive?.content ?: current.deviceName,
            )

            "playback_state" -> applyPlaybackState(current, obj)

            "track_changed" -> {
                val item = obj["item"]?.let {
                    runCatching { json.decodeFromJsonElement<SoloistEntity>(it) }.getOrNull()
                } ?: return current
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
                } ?: return current
                current.copy(
                    shuffle = opts.shuffle,
                    repeatMode = opts.repeat.lowercase(),
                )
            }

            "position_sync" -> {
                val pos = obj["position"]?.let {
                    runCatching { json.decodeFromJsonElement<SoloistPosition>(it) }.getOrNull()
                } ?: return current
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

class SoloistWebSocketClient(
    private val scope: CoroutineScope,
    private val onStateChanged: (PlaybackUiState) -> Unit = {},
) {
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS) // WebSocket stays open indefinitely
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private val _state = MutableStateFlow(PlaybackUiState())
    val state: StateFlow<PlaybackUiState> = _state.asStateFlow()

    @Volatile
    private var webSocket: WebSocket? = null
    private var connectJob: Job? = null
    @Volatile
    private var targetUrl: String? = null

    fun connect(host: String, port: Int) {
        val url = "ws://$host:$port"
        if (targetUrl == url && webSocket != null) return
        disconnect()
        targetUrl = url
        startReconnectLoop(url)
    }

    private fun startReconnectLoop(url: String) {
        connectJob?.cancel()
        connectJob = scope.launch {
            while (isActive && targetUrl == url) {
                if (webSocket == null) {
                    openSocket(url)
                }
                delay(2500L)
            }
        }
    }

    private fun openSocket(url: String) {
        val request = Request.Builder().url(url).build()
        val listener = object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                webSocket = ws
                LogStore.info("WS", "Conectado a $url")
                updateState { it.copy(wsConnected = true, lastError = null) }
                sendRaw(SoloistProtocolParser.buildCommand("get_auth_state"))
            }

            override fun onMessage(ws: WebSocket, text: String) {
                updateState { prev -> SoloistProtocolParser.applyEvent(prev, text) }
                if (text.contains("\"type\":\"track_changed\"") || text.contains("\"type\": \"track_changed\"")) {
                    requestState()
                }
            }

            override fun onClosing(ws: WebSocket, code: Int, reason: String) {
                ws.close(1000, null)
            }

            override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                if (webSocket === ws) webSocket = null
                updateState { it.copy(wsConnected = false) }
            }

            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                if (webSocket === ws) webSocket = null
                updateState { it.copy(wsConnected = false) }
            }
        }
        webSocket = httpClient.newWebSocket(request, listener)
    }

    private fun updateState(transform: (PlaybackUiState) -> PlaybackUiState) {
        val next = transform(_state.value)
        _state.value = next
        onStateChanged(next)
    }

    private fun sendRaw(jsonText: String): Boolean {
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
        sendRaw(SoloistProtocolParser.buildCommand("skip_next"))
    }

    fun skipPrevious() {
        sendRaw(SoloistProtocolParser.buildCommand("skip_prev"))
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

    fun disconnect() {
        targetUrl = null
        connectJob?.cancel()
        connectJob = null
        webSocket?.close(1000, "Service stop")
        webSocket = null
        updateState { PlaybackUiState(wsConnected = false) }
    }
}
