package dev.spoticast.app.bridge

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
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
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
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

    fun parseOpenPayload(payload: ByteArray): OpenSpec {
        require(payload.size >= 6) { "OPEN payload too short: ${payload.size}" }
        val bb = ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN)
        val rate = bb.int.coerceIn(8000, 192000)
        val channels = (bb.get().toInt() and 0xFF).coerceIn(1, 2)
        val format = bb.get().toInt() and 0xFF
        return OpenSpec(rate, channels, format)
    }

    fun parseVolumeGain(payload: ByteArray): Float {
        require(payload.size >= 4) { "VOLUME payload too short: ${payload.size}" }
        val raw = ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN).int.toLong() and 0xFFFFFFFFL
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
}

/**
 * Local loopback TCP server receiving PCM frames and stream commands from
 * our C libpulse.so.0 shim and playing directly through Android AudioTrack
 * with a deep ~600 ms buffer to prevent micro-stutters on older hardware.
 */
class AudioBridgeServer : Closeable {
    private val serverSocket = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
    private val executor = Executors.newCachedThreadPool()
    private val running = AtomicBoolean(true)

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
                    activeClient?.let { runCatching { it.close() } }
                    activeClient = client
                    executor.execute { handleClient(client) }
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

    private fun handleClient(socket: Socket) {
        var track: AudioTrack? = null
        var useFloatTrack = true
        var paFormat = AudioProtocol.PA_SAMPLE_FLOAT32LE
        var corked = true
        var currentGain = 1.0f
        var floatScratch = FloatArray(0)
        var shortScratch = ShortArray(0)

        try {
            val input = DataInputStream(BufferedInputStream(socket.getInputStream(), 64 * 1024))
            var payloadBuf = ByteArray(64 * 1024)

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
                }
                if (len > 0) {
                    input.readFully(payloadBuf, 0, len)
                }

                when (op) {
                    AudioProtocol.OP_OPEN -> {
                        val spec = AudioProtocol.parseOpenPayload(payloadBuf.copyOfRange(0, len))
                        paFormat = spec.paFormat
                        releaseTrack(track)
                        val created = createAudioTrack(spec)
                        track = created.first
                        useFloatTrack = created.second
                        track.setVolume(currentGain)
                        corked = true
                        LogStore.info(
                            "AudioBridge",
                            "Stream abierto: ${spec.sampleRate} Hz · ${spec.channels}ch · " +
                                "fmt=${spec.paFormat} -> AudioTrack(${if (useFloatTrack) "PCM_FLOAT" else "PCM_16BIT"})",
                        )
                    }

                    AudioProtocol.OP_WRITE -> {
                        val activeTrack = track ?: continue
                        if (len == 0) continue
                        if (!corked && activeTrack.playState != AudioTrack.PLAYSTATE_PLAYING) {
                            runCatching { activeTrack.play() }
                        }
                        when {
                            paFormat == AudioProtocol.PA_SAMPLE_FLOAT32LE && useFloatTrack -> {
                                val sampleCount = len / 4
                                if (floatScratch.size < sampleCount) floatScratch = FloatArray(sampleCount)
                                ByteBuffer.wrap(payloadBuf, 0, sampleCount * 4)
                                    .order(ByteOrder.LITTLE_ENDIAN)
                                    .asFloatBuffer()
                                    .get(floatScratch, 0, sampleCount)
                                activeTrack.write(floatScratch, 0, sampleCount, AudioTrack.WRITE_BLOCKING)
                            }
                            paFormat == AudioProtocol.PA_SAMPLE_FLOAT32LE && !useFloatTrack -> {
                                val sampleCount = len / 4
                                if (floatScratch.size < sampleCount) floatScratch = FloatArray(sampleCount)
                                if (shortScratch.size < sampleCount) shortScratch = ShortArray(sampleCount)
                                ByteBuffer.wrap(payloadBuf, 0, sampleCount * 4)
                                    .order(ByteOrder.LITTLE_ENDIAN)
                                    .asFloatBuffer()
                                    .get(floatScratch, 0, sampleCount)
                                for (i in 0 until sampleCount) {
                                    shortScratch[i] = (floatScratch[i].coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                                }
                                activeTrack.write(shortScratch, 0, sampleCount, AudioTrack.WRITE_BLOCKING)
                            }
                            paFormat == AudioProtocol.PA_SAMPLE_S16LE -> {
                                activeTrack.write(payloadBuf, 0, len, AudioTrack.WRITE_BLOCKING)
                            }
                            paFormat == AudioProtocol.PA_SAMPLE_S32LE -> {
                                val samples = AudioProtocol.s32LeToFloatArray(payloadBuf, len)
                                if (useFloatTrack) {
                                    activeTrack.write(samples, 0, samples.size, AudioTrack.WRITE_BLOCKING)
                                } else {
                                    val s16 = AudioProtocol.floatToPcm16(samples)
                                    activeTrack.write(s16, 0, s16.size, AudioTrack.WRITE_BLOCKING)
                                }
                            }
                            else -> {
                                activeTrack.write(payloadBuf, 0, len, AudioTrack.WRITE_BLOCKING)
                            }
                        }
                    }

                    AudioProtocol.OP_CORK -> {
                        corked = len > 0 && payloadBuf[0].toInt() != 0
                        track?.let { t ->
                            runCatching {
                                if (corked) {
                                    if (t.playState == AudioTrack.PLAYSTATE_PLAYING) t.pause()
                                } else {
                                    if (t.playState != AudioTrack.PLAYSTATE_PLAYING) t.play()
                                }
                            }
                        }
                    }

                    AudioProtocol.OP_FLUSH -> {
                        track?.let { t ->
                            runCatching {
                                t.pause()
                                t.flush()
                                if (!corked) t.play()
                            }
                        }
                    }

                    AudioProtocol.OP_VOLUME -> {
                        if (len >= 4) {
                            currentGain = AudioProtocol.parseVolumeGain(payloadBuf.copyOfRange(0, 4))
                            track?.setVolume(currentGain)
                        }
                    }

                    AudioProtocol.OP_CLOSE -> {
                        releaseTrack(track)
                        track = null
                    }
                }
            }
        } catch (e: Exception) {
            if (running.get() && e !is SocketException) {
                LogStore.warn("AudioBridge", "Sesión de audio cerrada: ${e.message}")
            }
        } finally {
            releaseTrack(track)
            runCatching { socket.close() }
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

    private fun releaseTrack(track: AudioTrack?) {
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
        activeClient?.let { runCatching { it.close() } }
        runCatching { serverSocket.close() }
        executor.shutdownNow()
    }
}
