package dev.spoticast.app

import dev.spoticast.app.bridge.AudioProtocol
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class AudioProtocolTest {

    @Test
    fun parsesOpenAndVolumePayloads() {
        val openBuf = ByteBuffer.allocate(6).order(ByteOrder.BIG_ENDIAN)
            .putInt(44100)
            .put(2)
            .put(AudioProtocol.PA_SAMPLE_FLOAT32LE.toByte())
            .array()
        val spec = AudioProtocol.parseOpenPayload(openBuf)
        assertEquals(44100, spec.sampleRate)
        assertEquals(2, spec.channels)
        assertEquals(AudioProtocol.PA_SAMPLE_FLOAT32LE, spec.paFormat)

        val volBuf = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN)
            .putInt(32768)
            .array()
        assertEquals(0.5f, AudioProtocol.parseVolumeGain(volBuf), 0.001f)
    }

    @Test
    fun convertsFloatLeToPcm16WithClamping() {
        val raw = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putFloat(0f)
            .putFloat(1f)
            .putFloat(-1f)
            .putFloat(1.5f)
            .array()
        val floats = AudioProtocol.bytesToFloatArrayLe(raw)
        val pcm16 = AudioProtocol.floatToPcm16(floats)
        assertEquals(0.toShort(), pcm16[0])
        assertEquals(32767.toShort(), pcm16[1])
        assertEquals((-32767).toShort(), pcm16[2])
        assertEquals(32767.toShort(), pcm16[3])
    }

    @Test
    fun sanitizesNonFiniteAndAppliesStereoFadeInRamp() {
        val samples = floatArrayOf(
            Float.NaN, Float.POSITIVE_INFINITY,
            0.5f, -0.5f,
            2.0f, -2.0f,
            0.8f, -0.4f,
            0.6f, -0.6f,
        )
        val updated = AudioProtocol.sanitizeAndFadeInFloat(
            samples = samples,
            count = samples.size,
            channels = 2,
            fadeFramesDone = 0,
            fadeTotalFrames = 4,
        )
        assertEquals(4, updated)
        // Frame 0: NaN/Inf sanitized to 0, gain 0/4
        assertEquals(0f, samples[0], 0.0001f)
        assertEquals(0f, samples[1], 0.0001f)
        // Frame 1: gain 1/4 = 0.25
        assertEquals(0.125f, samples[2], 0.0001f)
        assertEquals(-0.125f, samples[3], 0.0001f)
        // Frame 2: clamped to +/-1, gain 2/4 = 0.5
        assertEquals(0.5f, samples[4], 0.0001f)
        assertEquals(-0.5f, samples[5], 0.0001f)
        // Frame 3: gain 3/4 = 0.75
        assertEquals(0.6f, samples[6], 0.0001f)
        assertEquals(-0.3f, samples[7], 0.0001f)
        // Frame 4: fade complete, gain 1.0
        assertEquals(0.6f, samples[8], 0.0001f)
        assertEquals(-0.6f, samples[9], 0.0001f)
    }

    @Test
    fun sanitizesNonFiniteAndClampsOnPostFadeFastPath() {
        val samples = floatArrayOf(
            Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY,
            2.5f, -3.0f, 0.42f, -0.75f,
        )
        val updated = AudioProtocol.sanitizeAndFadeInFloat(
            samples = samples,
            count = samples.size,
            channels = 2,
            fadeFramesDone = 100,
            fadeTotalFrames = 100,
        )
        assertEquals(100, updated)
        assertEquals(0f, samples[0], 0.0001f)
        assertEquals(0f, samples[1], 0.0001f)
        assertEquals(0f, samples[2], 0.0001f)
        assertEquals(1f, samples[3], 0.0001f)
        assertEquals(-1f, samples[4], 0.0001f)
        assertEquals(0.42f, samples[5], 0.0001f)
        assertEquals(-0.75f, samples[6], 0.0001f)
    }
}
