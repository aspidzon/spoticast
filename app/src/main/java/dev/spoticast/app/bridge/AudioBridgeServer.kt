package dev.spoticast.app.bridge

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Process
import dev.spoticast.app.runtime.LogStore
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.EOFException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max

/**
 * Pure binary protocol constants & PCM conversion helpers shared with unit tests.
 */
object AudioProtocol {
    const val OP_OPEN: Byte = 0x01
    const val OP_WRITE: Byte = 0x02
    const val OP_CORK: Byte = 0x03
    const val OP_FLUSH: Byte = 0x04
    const val OP_VOLUME: Byte = 0x05
    const val OP_CLOSE: Byte = 0x06

    const val PA_SAMPLE_U8 = 0
    const val PA_SAMPLE_S16LE = 3
    const val PA_SAMPLE_FLOAT32LE = 5
    const val PA_SAMPLE_S32LE = 7
    const val PA_VOLUME_NORM = 65536L

    data class OpenSpec(val sampleRate: Int, val channels: Int, val paFormat: Int)

    fun parseOpenPayload(payload: ByteArray, length: Int = payload.size): OpenSpec {
        require(length >= 6) { "OPEN payload too short: $length" }
        val bb = ByteBuffer.wrap(payload, 0, length).order(ByteOrder.BIG_ENDIAN)
        val rate = bb.int.coerceIn(8000, 192000)
        val channels = (bb.get().toInt() and 0xFF).coerceIn(1, 2)
        val format = bb.get().toInt() and 0xFF
        return OpenSpec(rate, channels, format)
    }

    fun parseVolumeGain(payload: ByteArray, length: Int = payload.size): Float {
        require(length >= 4) { "VOLUME payload too short: $length" }
        val raw = ByteBuffer.wrap(payload, 0, length).order(ByteOrder.BIG_ENDIAN).int.toLong() and 0xFFFFFFFFL
        return (raw.toFloat() / PA_VOLUME_NORM.toFloat()).coerceIn(0f, 1.5f).coerceAtMost(1f)
    }

    fun bytesToFloatArrayLe(bytes: ByteArray, length: Int = bytes.size): FloatArray {
        val count = length / 4
        val out = FloatArray(count)
        ByteBuffer.wrap(bytes, 0, count * 4).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(out)
        return out
    }

    fun floatToPcm16(floats: FloatArray, out: ShortArray = ShortArray(floats.size)): ShortArray {
        for (i in floats.indices) {
            val clamped = floats[i].coerceIn(-1f, 1f)
            out[i] = (clamped * 32767f).toInt().toShort()
        }
        return out
    }

    fun s32LeToFloatArray(bytes: ByteArray, length: Int = bytes.size): FloatArray {
        val count = length / 4
        val out = FloatArray(count)
        val bb = ByteBuffer.wrap(bytes, 0, count * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until count) {
            out[i] = (bb.int / 2147483648.0).toFloat().coerceIn(-1f, 1f)
        }
        return out
    }

    /**
     * Replaces non-finite samples (NaN/Inf) with 0, clamps to [-1, 1], and applies
     * a smooth linear fade-in across the first [fadeTotalFrames] frames to avoid
     * start-of-track pop/click transients. Returns the updated fadeFramesDone count.
     */
    fun sanitizeAndFadeInFloat(
        samples: FloatArray,
        count: Int,
        channels: Int,
        fadeFramesDone: Int,
        fadeTotalFrames: Int,
    ): Int {
        val total = fadeTotalFrames.coerceAtLeast(0)
        // Hot path (99.98% of playback): fade-in is already complete, avoid nested loop & division.
        if (fadeFramesDone >= total) {
            for (i in 0 until count) {
                val raw = samples[i]
                if (raw > 1f) {
                    samples[i] = if (raw.isFinite()) 1f else 0f
                } else if (raw < -1f) {
                    samples[i] = if (raw.isFinite()) -1f else 0f
                } else if (raw != raw) {
                    samples[i] = 0f
                }
            }
            return fadeFramesDone
        }

        val ch = channels.coerceAtLeast(1)
        var done = fadeFramesDone
        val invTotal = 1f / total.toFloat()
        var i = 0
        while (i < count) {
            val gain = if (done < total) done.toFloat() * invTotal else 1f
            var c = 0
            while (c < ch && (i + c) < count) {
                val raw = samples[i + c]
                val safe = if (raw.isFinite()) raw.coerceIn(-1f, 1f) else 0f
                samples[i + c] = safe * gain
                c++
            }
            if (done < total) done++
            i += ch
        }
        return done
    }
}

/**
 * Local loopback TCP server receiving PCM frames and stream commands from
 * our C libpulse.so.0 shim and playing directly through a persistent Android
 * AudioTrack (~600 ms buffer) to eliminate DAC power-cycle pops between tracks
 * and automatically recover from AudioTrack errors (e.g. ERROR_DEAD_OBJECT).
 */
class AudioBridgeServer(context: Context) : Closeable {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val serverSocket = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
    private val threadId = AtomicInteger(0)
    private val executor = ThreadPoolExecutor(
        0,
        4,
        15L,
        TimeUnit.SECONDS,
        SynchronousQueue(),
        ThreadFactory { r ->
            Thread(r, "spoticast-audio-${threadId.incrementAndGet()}").apply { isDaemon = true }
        },
        ThreadPoolExecutor.CallerRunsPolicy(),
    )
    private val running = AtomicBoolean(true)
    private val sessionCounter = AtomicLong(0L)

    private val trackLock = Any()
    private var sharedTrack: AudioTrack? = null
    private var sharedSpec: AudioProtocol.OpenSpec? = null
    private var sharedUseFloat: Boolean = true
    private var currentGain: Float = 1.0f
    private var prerollFloatBuf = FloatArray(0)
    private var prerollShortBuf = ShortArray(0)
    @Volatile
    private var animationGateHeld: Boolean = false
    private val gateRampSeq = AtomicLong(0L)

    /**
     * Optional hook invoked when Soloist attempts to start audible playback.
     * Returning true engages the connect-animation mute gate immediately before
     * any audible PCM frame reaches the AudioTrack.
     * Must NOT call back into AudioBridgeServer synchronously.
     */
    @Volatile
    var onPlaybackAttempt: (() -> Boolean)? = null

    fun onSessionDisconnected() {
        abandonAudioFocus()
    }

    fun setAnimationGate(held: Boolean) {
        val seq = gateRampSeq.incrementAndGet()
        animationGateHeld = held
        if (held) {
            synchronized(trackLock) {
                sharedTrack?.let { t ->
                    runCatching { t.setVolume(0f) }
                }
            }
            return
        }

        // Smooth 220ms fade-in from 0 -> currentGain so music glides in cleanly right
        // after the connect animation sound without touching Soloist's WS state.
        executor.execute {
            val steps = 12
            for (i in 1..steps) {
                if (!running.get() || animationGateHeld || gateRampSeq.get() != seq) return@execute
                val frac = (i.toFloat() / steps.toFloat()).let { it * it }
                synchronized(trackLock) {
                    if (animationGateHeld || gateRampSeq.get() != seq) return@execute
                    sharedTrack?.let { t ->
                        runCatching { t.setVolume(currentGain * frac) }
                    }
                }
                if (i < steps) {
                    runCatching { Thread.sleep(18L) }
                }
            }
        }
    }

    private fun effectiveGainLocked(): Float = if (animationGateHeld) 0f else currentGain

    private var audioFocusRequest: AudioFocusRequest? = null
    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            -> LogStore.info("AudioBridge", "AudioFocus perdido ($change)")
            AudioManager.AUDIOFOCUS_GAIN ->
                LogStore.info("AudioBridge", "AudioFocus recuperado")
        }
    }

    val port: Int get() = serverSocket.localPort

    @Volatile
    private var activeClient: Socket? = null

    fun start() {
        executor.execute {
            LogStore.info("AudioBridge", "Escuchando en 127.0.0.1:$port")
            while (running.get()) {
                try {
                    val client = serverSocket.accept()
                    client.tcpNoDelay = true
                    client.receiveBufferSize = 512 * 1024
                    val sid = sessionCounter.incrementAndGet()
                    activeClient?.let { runCatching { it.close() } }
                    activeClient = client
                    executor.execute { handleClient(client, sid) }
                } catch (_: SocketException) {
                    if (running.get()) {
                        LogStore.warn("AudioBridge", "Socket cerrado inesperadamente")
                    }
                    break
                } catch (e: Exception) {
                    if (running.get()) {
                        LogStore.error("AudioBridge", "Error aceptando conexión: ${e.message}")
                    }
                }
            }
        }
    }

    private fun isCurrentSession(sid: Long): Boolean =
        running.get() && sessionCounter.get() == sid

    private fun handleClient(socket: Socket, sid: Long) {
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
        var sessionSpec: AudioProtocol.OpenSpec? = null
        var corked = true
        var fadeFramesDone = 0
        var fadeTotalFrames = 0
        var needsPrerollSilence = true
        var hasBufferedData = false
        var floatScratch = FloatArray(0)
        var shortScratch = ShortArray(0)

        try {
            val input = DataInputStream(BufferedInputStream(socket.getInputStream(), 64 * 1024))
            var payloadBuf = ByteArray(64 * 1024)
            var payloadLeFloats: FloatBuffer =
                ByteBuffer.wrap(payloadBuf).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()

            while (running.get() && !socket.isClosed) {
                val op = try {
                    input.readByte()
                } catch (_: EOFException) {
                    break
                }
                val len = input.readInt()
                if (len < 0 || len > 8 * 1024 * 1024) {
                    LogStore.warn("AudioBridge", "Longitud de frame inválida: $len")
                    break
                }
                if (payloadBuf.size < len) {
                    payloadBuf = ByteArray(len)
                    payloadLeFloats =
                        ByteBuffer.wrap(payloadBuf).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
                }
                if (len > 0) {
                    input.readFully(payloadBuf, 0, len)
                }

                if (!isCurrentSession(sid)) {
                    break
                }

                when (op) {
                    AudioProtocol.OP_OPEN -> {
                        val spec = AudioProtocol.parseOpenPayload(payloadBuf, len)
                        sessionSpec = spec
                        corked = true
                        fadeFramesDone = 0
                        fadeTotalFrames = (spec.sampleRate * FADE_IN_MS) / 1000
                        needsPrerollSilence = true
                        hasBufferedData = false

                        synchronized(trackLock) {
                            val existing = sharedTrack
                            val reused = existing != null &&
                                sharedSpec == spec &&
                                existing.state == AudioTrack.STATE_INITIALIZED
                            if (reused) {
                                smoothMuteAndPauseLocked(existing!!, flush = true)
                                LogStore.info(
                                    "AudioBridge",
                                    "Reutilizando AudioTrack: ${spec.sampleRate} Hz · ${spec.channels}ch · fmt=${spec.paFormat}",
                                )
                            } else {
                                releaseTrackLocked(existing)
                                val created = createAudioTrack(spec)
                                sharedTrack = created.first
                                sharedUseFloat = created.second
                                sharedSpec = spec
                                runCatching { created.first.setVolume(0f) }
                                LogStore.info(
                                    "AudioBridge",
                                    "Stream abierto: ${spec.sampleRate} Hz · ${spec.channels}ch · " +
                                        "fmt=${spec.paFormat} -> AudioTrack(${if (sharedUseFloat) "PCM_FLOAT" else "PCM_16BIT"})",
                                )
                            }
                        }
                    }

                    AudioProtocol.OP_WRITE -> {
                        val spec = sessionSpec ?: continue
                        if (len == 0) continue

                        val wroteOk = writeChunkWithRecovery(
                            sid = sid,
                            spec = spec,
                            payloadBuf = payloadBuf,
                            payloadLeFloats = payloadLeFloats,
                            len = len,
                            corked = corked,
                            fadeFramesDone = fadeFramesDone,
                            fadeTotalFrames = fadeTotalFrames,
                            needsPrerollSilence = needsPrerollSilence,
                            floatScratchProvider = { size ->
                                if (floatScratch.size < size) floatScratch = FloatArray(size)
                                floatScratch
                            },
                            shortScratchProvider = { size ->
                                if (shortScratch.size < size) shortScratch = ShortArray(size)
                                shortScratch
                            },
                        ) { newDone, prerollDone, wroteData ->
                            fadeFramesDone = newDone
                            if (prerollDone) needsPrerollSilence = false
                            if (wroteData) hasBufferedData = true
                        }
                        if (!wroteOk && !isCurrentSession(sid)) break
                    }

                    AudioProtocol.OP_CORK -> {
                        val wasCorked = corked
                        corked = len > 0 && payloadBuf[0].toInt() != 0
                        if (wasCorked && !corked) {
                            if (!animationGateHeld && onPlaybackAttempt?.invoke() == true) {
                                gateRampSeq.incrementAndGet()
                                animationGateHeld = true
                            }
                            requestAudioFocus()
                            fadeFramesDone = 0
                        }
                        synchronized(trackLock) {
                            if (isCurrentSession(sid)) {
                                sharedTrack?.let { t ->
                                    if (corked) {
                                        smoothMuteAndPauseLocked(t, flush = false)
                                    } else if (hasBufferedData) {
                                        runCatching {
                                            t.setVolume(effectiveGainLocked())
                                            if (t.playState != AudioTrack.PLAYSTATE_PLAYING) t.play()
                                        }
                                    }
                                }
                            }
                        }
                    }

                    AudioProtocol.OP_FLUSH -> {
                        fadeFramesDone = 0
                        needsPrerollSilence = true
                        hasBufferedData = false
                        synchronized(trackLock) {
                            if (isCurrentSession(sid)) {
                                // Smooth fade-out & flush without restarting play() on an empty buffer
                                sharedTrack?.let { t -> smoothMuteAndPauseLocked(t, flush = true) }
                            }
                        }
                    }

                    AudioProtocol.OP_VOLUME -> {
                        if (len >= 4) {
                            val gain = AudioProtocol.parseVolumeGain(payloadBuf, 4)
                            synchronized(trackLock) {
                                if (isCurrentSession(sid)) {
                                    currentGain = gain
                                    sharedTrack?.let { t ->
                                        if (t.playState == AudioTrack.PLAYSTATE_PLAYING) {
                                            t.setVolume(effectiveGainLocked())
                                        }
                                    }
                                }
                            }
                        }
                    }

                    AudioProtocol.OP_CLOSE -> {
                        needsPrerollSilence = true
                        hasBufferedData = false
                        synchronized(trackLock) {
                            if (isCurrentSession(sid)) {
                                // Keep AudioTrack alive (faded out, paused & flushed) to avoid DAC pop on next track
                                sharedTrack?.let { smoothMuteAndPauseLocked(it, flush = true) }
                            }
                        }
                        sessionSpec = null
                    }
                }
            }
        } catch (e: Exception) {
            if (running.get() && isCurrentSession(sid) && e !is SocketException) {
                LogStore.warn("AudioBridge", "Sesión de audio cerrada: ${e.message}")
            }
        } finally {
            needsPrerollSilence = true
            hasBufferedData = false
            synchronized(trackLock) {
                if (isCurrentSession(sid)) {
                    sharedTrack?.let { smoothMuteAndPauseLocked(it, flush = true) }
                }
            }
            runCatching { socket.close() }
        }
    }

    private fun writeChunkWithRecovery(
        sid: Long,
        spec: AudioProtocol.OpenSpec,
        payloadBuf: ByteArray,
        payloadLeFloats: FloatBuffer,
        len: Int,
        corked: Boolean,
        fadeFramesDone: Int,
        fadeTotalFrames: Int,
        needsPrerollSilence: Boolean,
        floatScratchProvider: (Int) -> FloatArray,
        shortScratchProvider: (Int) -> ShortArray,
        onStateUpdated: (fadeDone: Int, prerollDone: Boolean, wroteData: Boolean) -> Unit,
    ): Boolean {
        val writeMode = if (corked) AudioTrack.WRITE_NON_BLOCKING else AudioTrack.WRITE_BLOCKING
        var pendingPreroll = needsPrerollSilence

        for (attempt in 0..1) {
            val track: AudioTrack
            val useFloat: Boolean
            synchronized(trackLock) {
                if (!isCurrentSession(sid)) return false
                val existing = sharedTrack ?: return false
                track = existing
                useFloat = sharedUseFloat
                if (pendingPreroll) {
                    writePrerollSilenceLocked(track, spec, useFloat)
                    pendingPreroll = false
                }
                if (!corked && track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                    runCatching {
                        track.setVolume(effectiveGainLocked())
                        track.play()
                    }
                }
            }

            var nextFadeDone = fadeFramesDone
            val written = when {
                spec.paFormat == AudioProtocol.PA_SAMPLE_FLOAT32LE && useFloat -> {
                    val sampleCount = len / 4
                    val floatScratch = floatScratchProvider(sampleCount)
                    payloadLeFloats.clear()
                    payloadLeFloats.get(floatScratch, 0, sampleCount)
                    nextFadeDone = AudioProtocol.sanitizeAndFadeInFloat(
                        floatScratch,
                        sampleCount,
                        spec.channels,
                        if (attempt == 0) fadeFramesDone else 0,
                        fadeTotalFrames,
                    )
                    track.write(floatScratch, 0, sampleCount, writeMode)
                }
                spec.paFormat == AudioProtocol.PA_SAMPLE_FLOAT32LE && !useFloat -> {
                    val sampleCount = len / 4
                    val floatScratch = floatScratchProvider(sampleCount)
                    val shortScratch = shortScratchProvider(sampleCount)
                    payloadLeFloats.clear()
                    payloadLeFloats.get(floatScratch, 0, sampleCount)
                    nextFadeDone = AudioProtocol.sanitizeAndFadeInFloat(
                        floatScratch,
                        sampleCount,
                        spec.channels,
                        if (attempt == 0) fadeFramesDone else 0,
                        fadeTotalFrames,
                    )
                    for (i in 0 until sampleCount) {
                        shortScratch[i] = (floatScratch[i] * 32767f).toInt().toShort()
                    }
                    track.write(shortScratch, 0, sampleCount, writeMode)
                }
                spec.paFormat == AudioProtocol.PA_SAMPLE_S16LE -> {
                    track.write(payloadBuf, 0, len, writeMode)
                }
                spec.paFormat == AudioProtocol.PA_SAMPLE_S32LE -> {
                    val samples = AudioProtocol.s32LeToFloatArray(payloadBuf, len)
                    nextFadeDone = AudioProtocol.sanitizeAndFadeInFloat(
                        samples,
                        samples.size,
                        spec.channels,
                        if (attempt == 0) fadeFramesDone else 0,
                        fadeTotalFrames,
                    )
                    if (useFloat) {
                        track.write(samples, 0, samples.size, writeMode)
                    } else {
                        val s16 = AudioProtocol.floatToPcm16(samples)
                        track.write(s16, 0, s16.size, writeMode)
                    }
                }
                else -> {
                    track.write(payloadBuf, 0, len, writeMode)
                }
            }

            if (written >= 0) {
                onStateUpdated(nextFadeDone, true, written > 0)
                return true
            }

            LogStore.warn("AudioBridge", "AudioTrack write error ($written), recreando AudioTrack...")
            if (attempt == 0) {
                synchronized(trackLock) {
                    if (!isCurrentSession(sid)) return false
                    releaseTrackLocked(sharedTrack)
                    val recreated = createAudioTrack(spec)
                    sharedTrack = recreated.first
                    sharedUseFloat = recreated.second
                    sharedSpec = spec
                    writePrerollSilenceLocked(recreated.first, spec, recreated.second)
                    pendingPreroll = false
                    if (!corked) {
                        runCatching {
                            recreated.first.setVolume(effectiveGainLocked())
                            recreated.first.play()
                        }
                    } else {
                        runCatching { recreated.first.setVolume(0f) }
                    }
                }
            }
        }
        return false
    }

    private fun requestAudioFocus() {
        runCatching {
            if (audioFocusRequest == null) {
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
                audioFocusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(attrs)
                    .setAcceptsDelayedFocusGain(true)
                    .setOnAudioFocusChangeListener(focusChangeListener)
                    .build()
            }
            audioFocusRequest?.let { req ->
                audioManager.requestAudioFocus(req)
            }
        }.onFailure {
            LogStore.warn("AudioBridge", "No se pudo solicitar AudioFocus: ${it.message}")
        }
    }

    private fun abandonAudioFocus() {
        runCatching {
            audioFocusRequest?.let { req ->
                audioManager.abandonAudioFocusRequest(req)
            }
        }
    }

    private fun createAudioTrack(spec: AudioProtocol.OpenSpec): Pair<AudioTrack, Boolean> {
        val channelMask = if (spec.channels == 1) {
            AudioFormat.CHANNEL_OUT_MONO
        } else {
            AudioFormat.CHANNEL_OUT_STEREO
        }
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()

        // Prefer 32-bit float PCM (Soloist's native output); fall back to 16-bit on legacy devices.
        val wantFloat = spec.paFormat == AudioProtocol.PA_SAMPLE_FLOAT32LE ||
            spec.paFormat == AudioProtocol.PA_SAMPLE_S32LE

        if (wantFloat) {
            try {
                val enc = AudioFormat.ENCODING_PCM_FLOAT
                val minBuf = AudioTrack.getMinBufferSize(spec.sampleRate, channelMask, enc)
                if (minBuf > 0) {
                    val bytesPerSec = spec.sampleRate * spec.channels * 4
                    val targetBuf = max(minBuf * 4, (bytesPerSec * 600L / 1000L).toInt())
                    val format = AudioFormat.Builder()
                        .setSampleRate(spec.sampleRate)
                        .setChannelMask(channelMask)
                        .setEncoding(enc)
                        .build()
                    val track = AudioTrack.Builder()
                        .setAudioAttributes(attrs)
                        .setAudioFormat(format)
                        .setTransferMode(AudioTrack.MODE_STREAM)
                        .setBufferSizeInBytes(targetBuf)
                        .build()
                    if (track.state == AudioTrack.STATE_INITIALIZED) {
                        return track to true
                    }
                    track.release()
                }
            } catch (e: Exception) {
                LogStore.warn("AudioBridge", "PCM_FLOAT no soportado, usando PCM_16BIT: ${e.message}")
            }
        }

        val enc16 = AudioFormat.ENCODING_PCM_16BIT
        val minBuf = AudioTrack.getMinBufferSize(spec.sampleRate, channelMask, enc16).coerceAtLeast(8192)
        val bytesPerSec = spec.sampleRate * spec.channels * 2
        val targetBuf = max(minBuf * 4, (bytesPerSec * 600L / 1000L).toInt())
        val format16 = AudioFormat.Builder()
            .setSampleRate(spec.sampleRate)
            .setChannelMask(channelMask)
            .setEncoding(enc16)
            .build()
        val track16 = AudioTrack.Builder()
            .setAudioAttributes(attrs)
            .setAudioFormat(format16)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(targetBuf)
            .build()
        return track16 to false
    }

    private fun smoothMuteAndPauseLocked(track: AudioTrack, flush: Boolean) {
        runCatching {
            if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                track.setVolume(0f)
                runCatching { Thread.sleep(FADE_OUT_SETTLE_MS) }
                track.pause()
            }
            if (flush) {
                track.flush()
            }
        }
    }

    private fun writePrerollSilenceLocked(
        track: AudioTrack,
        spec: AudioProtocol.OpenSpec,
        useFloat: Boolean,
    ) {
        runCatching {
            val frames = (spec.sampleRate * PREROLL_SILENCE_MS) / 1000
            val samples = (frames * spec.channels).coerceAtLeast(2)
            if (useFloat) {
                if (prerollFloatBuf.size < samples) prerollFloatBuf = FloatArray(samples)
                track.write(prerollFloatBuf, 0, samples, AudioTrack.WRITE_NON_BLOCKING)
            } else {
                if (prerollShortBuf.size < samples) prerollShortBuf = ShortArray(samples)
                track.write(prerollShortBuf, 0, samples, AudioTrack.WRITE_NON_BLOCKING)
            }
        }
    }

    private fun releaseTrackLocked(track: AudioTrack?) {
        if (track == null) return
        runCatching {
            if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                track.pause()
            }
            track.flush()
            track.stop()
        }
        runCatching { track.release() }
    }

    override fun close() {
        running.set(false)
        sessionCounter.incrementAndGet()
        activeClient?.let { runCatching { it.close() } }
        synchronized(trackLock) {
            releaseTrackLocked(sharedTrack)
            sharedTrack = null
            sharedSpec = null
        }
        abandonAudioFocus()
        runCatching { serverSocket.close() }
        executor.shutdownNow()
    }

    companion object {
        private const val FADE_IN_MS = 30
        private const val PREROLL_SILENCE_MS = 25
        private const val FADE_OUT_SETTLE_MS = 25L
    }
}
