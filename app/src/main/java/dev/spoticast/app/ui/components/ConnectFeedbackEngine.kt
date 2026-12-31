package dev.spoticast.app.ui.components

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaPlayer
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import dev.spoticast.app.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tanh

/**
 * Plays the bundled Spoticast cast sound assets (forward & reversed) paired with
 * a strong continuous vibration waveform synchronized to the audio's RMS envelope:
 *  - External audio output connected (wired, Bluetooth, USB, HDMI, dock, etc.):
 *    plays the deep sub-bass original (`spoticast_cast` / `spoticast_cast_reverse`).
 *  - Built-in phone speaker:
 *    plays the brighter, higher-pitched variant (`spoticast_cast_speaker` /
 *    `spoticast_cast_speaker_reverse`) tuned for crisp audibility on phone speakers.
 */
object ConnectFeedbackEngine {

    const val FORWARD_DURATION_MS = 2160
    const val REVERSE_DURATION_MS = 2120

    private const val SAMPLE_RATE = 44100
    private val TWO_PI = 2.0 * PI

    @Volatile
    private var cachedForwardPcm: ShortArray? = null

    @Volatile
    private var cachedReversePcm: ShortArray? = null

    private val activePlayer = AtomicReference<MediaPlayer?>(null)
    private val activeTrack = AtomicReference<AudioTrack?>(null)

    suspend fun play(context: Context, reverse: Boolean, vibrate: Boolean = true) {
        val appContext = context.applicationContext
        val durationMs = if (reverse) REVERSE_DURATION_MS else FORWARD_DURATION_MS
        val useExternalBass = hasExternalAudioOutput(appContext)

        if (vibrate) {
            triggerVibration(appContext, reverse = reverse, durationMs = durationMs)
        }

        val playedRaw = withContext(Dispatchers.IO) {
            playBundledRawSound(appContext, reverse = reverse, externalOutput = useExternalBass)
        }
        if (playedRaw) return

        // Graceful synthesized fallback if MediaPlayer fails on a specific device
        val pcm = withContext(Dispatchers.Default) {
            if (reverse) {
                cachedReversePcm ?: synthesizeBassSweep(durationMs = durationMs, reverse = true)
                    .also { cachedReversePcm = it }
            } else {
                cachedForwardPcm ?: synthesizeBassSweep(durationMs = durationMs, reverse = false)
                    .also { cachedForwardPcm = it }
            }
        }
        playStaticPcm(pcm)
    }

    fun stop(context: Context) {
        releaseActiveAudio()
        runCatching {
            getVibrator(context.applicationContext)?.cancel()
        }
    }

    private fun hasExternalAudioOutput(context: Context): Boolean {
        return runCatching {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
                val routed = am.getAudioDevicesForAttributes(attrs)
                if (routed.isNotEmpty()) {
                    return routed.any { isExternalMediaOutputType(it.type) }
                }
            }
            am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                .any { isExternalMediaOutputType(it.type) }
        }.getOrDefault(false)
    }

    internal fun isExternalMediaOutputType(deviceType: Int): Boolean {
        return when (deviceType) {
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_LINE_ANALOG,
            AudioDeviceInfo.TYPE_LINE_DIGITAL,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_HDMI,
            AudioDeviceInfo.TYPE_HDMI_ARC,
            AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_USB_ACCESSORY,
            AudioDeviceInfo.TYPE_DOCK,
            AudioDeviceInfo.TYPE_AUX_LINE,
            AudioDeviceInfo.TYPE_IP,
            AudioDeviceInfo.TYPE_BUS,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_HEARING_AID,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLE_SPEAKER,
            AudioDeviceInfo.TYPE_BLE_BROADCAST,
            AudioDeviceInfo.TYPE_HDMI_EARC,
            AudioDeviceInfo.TYPE_DOCK_ANALOG,
            -> true
            else -> false
        }
    }

    private fun releaseActiveAudio() {
        activePlayer.getAndSet(null)?.let { mp ->
            runCatching {
                if (mp.isPlaying) mp.stop()
            }
            runCatching { mp.release() }
        }
        activeTrack.getAndSet(null)?.let { track ->
            runCatching {
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) track.stop()
            }
            runCatching { track.release() }
        }
    }

    private fun playBundledRawSound(
        context: Context,
        reverse: Boolean,
        externalOutput: Boolean,
    ): Boolean {
        releaseActiveAudio()
        val resId = when {
            externalOutput && !reverse -> R.raw.spoticast_cast
            externalOutput && reverse -> R.raw.spoticast_cast_reverse
            !externalOutput && !reverse -> R.raw.spoticast_cast_speaker
            else -> R.raw.spoticast_cast_speaker_reverse
        }
        return runCatching {
            val afd = context.resources.openRawResourceFd(resId) ?: return false
            val player = MediaPlayer()
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            player.setAudioAttributes(attrs)
            afd.use {
                player.setDataSource(it.fileDescriptor, it.startOffset, it.length)
                player.prepare()
            }
            player.setVolume(1.0f, 1.0f)
            player.setOnCompletionListener { mp ->
                activePlayer.compareAndSet(mp, null)
                runCatching { mp.release() }
            }
            player.setOnErrorListener { mp, _, _ ->
                activePlayer.compareAndSet(mp, null)
                runCatching { mp.release() }
                true
            }
            activePlayer.set(player)
            player.start()
            true
        }.getOrDefault(false)
    }

    private fun playStaticPcm(pcm: ShortArray) {
        releaseActiveAudio()
        runCatching {
            val byteSize = pcm.size * 2
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            val format = AudioFormat.Builder()
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .build()

            val track = AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(format)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(byteSize)
                .build()

            if (track.state != AudioTrack.STATE_INITIALIZED) {
                track.release()
                return
            }

            val written = track.write(pcm, 0, pcm.size)
            if (written <= 0) {
                track.release()
                return
            }

            track.setVolume(0.92f)
            activeTrack.set(track)
            track.play()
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
                // Amplitudes tightly matched to spoticast_cast.ogg RMS envelope:
                // rise (0..0.75s) -> full-power sustained sub-bass (0.75..1.72s) -> warm settle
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
                // Strong continuous fallback for legacy ERM motors without amplitude control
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
     * Synthesizes a fallback stereo 16-bit PCM analog bass sweep if MediaPlayer cannot
     * load the bundled raw audio resource.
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
