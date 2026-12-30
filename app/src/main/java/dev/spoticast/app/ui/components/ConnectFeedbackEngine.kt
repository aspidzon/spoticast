package dev.spoticast.app.ui.components

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import dev.spoticast.app.R
import dev.spoticast.app.runtime.LogStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.GZIPInputStream
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tanh

/**
 * Plays the bundled Spoticast cast sound (forward & reversed) directly through
 * Android's streaming [AudioTrack] (USAGE_MEDIA / CONTENT_TYPE_MUSIC) — the exact
 * same audio pipeline used by [dev.spoticast.app.bridge.AudioBridgeServer] — so it
 * works identically on Android 8–16 (including Snapdragon One UI 6/7/8 devices like
 * Galaxy S23) without MediaPlayer/NuPlayer or MODE_STATIC buffer limitations.
 */
object ConnectFeedbackEngine {

    const val FORWARD_DURATION_MS = 2160
    const val REVERSE_DURATION_MS = 2160

    private const val SAMPLE_RATE = 44100
    private val TWO_PI = 2.0 * PI

    @Volatile
    private var cachedForwardPcm: ShortArray? = null

    @Volatile
    private var cachedReversePcm: ShortArray? = null

    private val activeTrack = AtomicReference<AudioTrack?>(null)

    suspend fun play(context: Context, reverse: Boolean) {
        val appContext = context.applicationContext
        val durationMs = if (reverse) REVERSE_DURATION_MS else FORWARD_DURATION_MS

        triggerVibration(appContext, reverse = reverse, durationMs = durationMs)

        val pcm = withContext(Dispatchers.Default) {
            loadOrSynthesizePcm(appContext, reverse = reverse, fallbackDurationMs = durationMs)
        }

        withContext(Dispatchers.IO) {
            playStreamPcm(pcm, reverse = reverse)
        }
    }

    fun stop(context: Context) {
        releaseActiveAudio()
        runCatching {
            getVibrator(context.applicationContext)?.cancel()
        }
    }

    private fun releaseActiveAudio() {
        activeTrack.getAndSet(null)?.let { track ->
            runCatching {
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.pause()
                    track.flush()
                    track.stop()
                }
            }
            runCatching { track.release() }
        }
    }

    private fun loadOrSynthesizePcm(
        context: Context,
        reverse: Boolean,
        fallbackDurationMs: Int,
    ): ShortArray {
        val forward = cachedForwardPcm ?: run {
            val decoded = runCatching { decodeBundledGzipPcm(context) }
                .onFailure { err ->
                    LogStore.warn("Feedback", "No se pudo decodificar PCM empaquetado, usando sintetizador: ${err.message}")
                }
                .getOrNull()
                ?.takeIf { it.size >= 4096 }
                ?: synthesizeBassSweep(durationMs = fallbackDurationMs, reverse = false)
            cachedForwardPcm = decoded
            decoded
        }
        if (!reverse) return forward
        return cachedReversePcm ?: reverseStereoPcm(forward).also { cachedReversePcm = it }
    }

    private fun decodeBundledGzipPcm(context: Context): ShortArray {
        val rawBytes = context.resources.openRawResource(R.raw.spoticast_cast_pcm).use { raw ->
            GZIPInputStream(raw).use { gz ->
                val out = ByteArrayOutputStream(384 * 1024)
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = gz.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
        }
        val sampleCount = rawBytes.size / 2
        val shorts = ShortArray(sampleCount)
        ByteBuffer.wrap(rawBytes, 0, sampleCount * 2)
            .order(ByteOrder.LITTLE_ENDIAN)
            .asShortBuffer()
            .get(shorts)
        return shorts
    }

    /**
     * Reverses a stereo interleaved 16-bit PCM array frame-by-frame while preserving
     * left/right channel order, and applies gentle anti-click edge fades.
     */
    internal fun reverseStereoPcm(stereoPcm: ShortArray): ShortArray {
        val frameCount = stereoPcm.size / 2
        val out = ShortArray(frameCount * 2)
        val fadeInFrames = min(frameCount / 8, (SAMPLE_RATE * 0.025).toInt()).coerceAtLeast(1)
        val fadeOutFrames = min(frameCount / 8, (SAMPLE_RATE * 0.055).toInt()).coerceAtLeast(1)

        for (i in 0 until frameCount) {
            val srcFrame = frameCount - 1 - i
            var gain = 1.0
            if (i < fadeInFrames) {
                gain = i.toDouble() / fadeInFrames.toDouble()
            } else if (i > frameCount - fadeOutFrames) {
                gain = ((frameCount - i).toDouble() / fadeOutFrames.toDouble()).coerceIn(0.0, 1.0)
            }
            out[i * 2] = (stereoPcm[srcFrame * 2] * gain).toInt().coerceIn(-32768, 32767).toShort()
            out[i * 2 + 1] = (stereoPcm[srcFrame * 2 + 1] * gain).toInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }

    private suspend fun playStreamPcm(pcm: ShortArray, reverse: Boolean) {
        releaseActiveAudio()
        if (pcm.isEmpty()) return

        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
        val format = AudioFormat.Builder()
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .build()

        val minBuf = AudioTrack.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(8192)
        val bufBytes = max(minBuf * 2, 32 * 1024)

        val track = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(format)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(bufBytes)
                .build()
        }.onFailure { err ->
            LogStore.warn("Feedback", "Error creando AudioTrack para sonido de conexión: ${err.message}")
        }.getOrNull() ?: return

        if (track.state != AudioTrack.STATE_INITIALIZED) {
            LogStore.warn("Feedback", "AudioTrack no inicializado (state=${track.state})")
            runCatching { track.release() }
            return
        }

        activeTrack.set(track)
        try {
            track.setVolume(AudioTrack.getMaxVolume())
            track.play()

            val chunkSamples = 4096 // ~46 ms of stereo 44.1 kHz PCM
            var offset = 0
            while (offset < pcm.size) {
                currentCoroutineContext().ensureActive()
                if (activeTrack.get() !== track) break
                val count = min(chunkSamples, pcm.size - offset)
                val written = track.write(pcm, offset, count, AudioTrack.WRITE_BLOCKING)
                if (written < 0) {
                    LogStore.warn("Feedback", "AudioTrack.write devolvió error $written")
                    break
                }
                offset += written
            }
            // Write brief trailing silence so the hardware buffer finishes draining cleanly
            if (activeTrack.get() === track) {
                val tailSilence = ShortArray(4096)
                runCatching { track.write(tailSilence, 0, tailSilence.size, AudioTrack.WRITE_BLOCKING) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LogStore.warn("Feedback", "Error reproduciendo sonido de conexión (reverse=$reverse): ${e.message}")
        } finally {
            activeTrack.compareAndSet(track, null)
            runCatching {
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.stop()
                }
            }
            runCatching { track.release() }
        }
    }

    @Suppress("DEPRECATION")
    private fun getVibrator(context: Context): Vibrator? {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val mgr = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                mgr?.defaultVibrator
            } else {
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
        }.getOrNull()
    }

    @Suppress("DEPRECATION")
    private fun triggerVibration(context: Context, reverse: Boolean, durationMs: Int) {
        runCatching {
            val vibrator = getVibrator(context) ?: return
            if (!vibrator.hasVibrator()) return
            vibrator.cancel()

            val effect = if (vibrator.hasAmplitudeControl()) {
                val forwardCurve = intArrayOf(
                    75, 95, 120, 148, 178, 210, 238, 255,
                    255, 255, 255, 255, 255, 255, 255, 255,
                    255, 255, 248, 215, 165, 115, 70, 35,
                )
                val amplitudes = if (!reverse) {
                    forwardCurve
                } else {
                    IntArray(forwardCurve.size) { i -> forwardCurve[forwardCurve.lastIndex - i] }
                }
                val stepMs = (durationMs.toLong() / amplitudes.size).coerceAtLeast(35L)
                val timings = LongArray(amplitudes.size) { stepMs }
                VibrationEffect.createWaveform(timings, amplitudes, -1)
            } else {
                if (!reverse) {
                    val mainHold = (durationMs - 240L).coerceAtLeast(600L)
                    VibrationEffect.createWaveform(
                        longArrayOf(0L, mainHold, 40L, 180L),
                        -1,
                    )
                } else {
                    VibrationEffect.createOneShot(durationMs.toLong(), VibrationEffect.DEFAULT_AMPLITUDE)
                }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val vibAttrs = VibrationAttributes.Builder()
                    .setUsage(VibrationAttributes.USAGE_MEDIA)
                    .build()
                vibrator.vibrate(effect, vibAttrs)
            } else {
                val audioAttrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                vibrator.vibrate(effect, audioAttrs)
            }
        }
    }

    /**
     * Synthesizes a fallback stereo 16-bit PCM analog bass sweep if decoding the
     * bundled raw PCM resource fails.
     */
    internal fun synthesizeBassSweep(durationMs: Int, reverse: Boolean): ShortArray {
        val totalFrames = ((SAMPLE_RATE.toLong() * durationMs) / 1000L).toInt().coerceAtLeast(1)
        val out = ShortArray(totalFrames * 2)

        val lowHz = if (reverse) 52.0 else 56.0
        val highHz = 178.0
        val normDrive = tanh(1.42)

        var phaseL = 0.0
        var phaseR = 0.0
        var phaseSub = 0.0
        var phaseHarm2 = 0.0
        var phaseHarm3 = 0.0
        var phaseAir = 0.0

        val attackFrames = (SAMPLE_RATE * if (reverse) 0.045 else 0.065).toInt().coerceAtLeast(1)
        val releaseFrames = (SAMPLE_RATE * if (reverse) 0.170 else 0.155).toInt().coerceAtLeast(1)

        for (i in 0 until totalFrames) {
            val u = i.toDouble() / (totalFrames - 1).coerceAtLeast(1).toDouble()

            val pitchCurve = if (!reverse) {
                0.28 * u + 0.72 * u.pow(1.65)
            } else {
                val inv = 1.0 - u
                0.24 * inv + 0.76 * inv.pow(1.55)
            }
            val freq = lowHz * (highHz / lowHz).pow(pitchCurve)

            val incL = TWO_PI * (freq * 0.9965) / SAMPLE_RATE
            val incR = TWO_PI * (freq * 1.0035) / SAMPLE_RATE
            val incSub = TWO_PI * (freq * 0.5) / SAMPLE_RATE
            val incH2 = TWO_PI * (freq * 2.0) / SAMPLE_RATE
            val incH3 = TWO_PI * (freq * 3.0) / SAMPLE_RATE
            val incAir = TWO_PI * (freq * 4.0) / SAMPLE_RATE

            phaseL += incL
            phaseR += incR
            phaseSub += incSub
            phaseHarm2 += incH2
            phaseHarm3 += incH3
            phaseAir += incAir

            val attackEnv = if (i < attackFrames) {
                val a = i.toDouble() / attackFrames.toDouble()
                0.5 - 0.5 * kotlin.math.cos(PI * a)
            } else {
                1.0
            }
            val releaseEnv = if (i > totalFrames - releaseFrames) {
                val r = (totalFrames - i).toDouble() / releaseFrames.toDouble()
                (0.5 - 0.5 * kotlin.math.cos(PI * r)).coerceIn(0.0, 1.0)
            } else {
                1.0
            }

            val swell = if (!reverse) {
                0.58 + 0.42 * u.pow(0.85)
            } else {
                0.96 - 0.42 * u.pow(1.1)
            }

            val peakPos = if (!reverse) 0.86 else 0.14
            val dPeak = (u - peakPos) / 0.14
            val bloom = exp(-(dPeak * dPeak))

            val env = attackEnv * releaseEnv * swell

            val sub = sin(phaseSub) * 0.24
            val h2 = sin(phaseHarm2) * (0.36 + 0.14 * pitchCurve)
            val h3 = sin(phaseHarm3) * (0.14 + 0.08 * pitchCurve)
            val air = sin(phaseAir) * (0.05 * bloom)

            val rawL = (sin(phaseL) * 0.72 + sub + h2 + h3 + air) * env
            val rawR = (sin(phaseR) * 0.72 + sub + h2 + h3 + air) * env

            val satL = (tanh(rawL * 1.42) / normDrive).coerceIn(-1.0, 1.0)
            val satR = (tanh(rawR * 1.42) / normDrive).coerceIn(-1.0, 1.0)

            out[i * 2] = (satL * 31000.0).toInt().toShort()
            out[i * 2 + 1] = (satR * 31000.0).toInt().toShort()
        }

        return out
    }
}
