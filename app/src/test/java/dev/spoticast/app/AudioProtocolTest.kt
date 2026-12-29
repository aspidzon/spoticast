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
}
