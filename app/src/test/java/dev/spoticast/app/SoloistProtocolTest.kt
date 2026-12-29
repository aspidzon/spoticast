package dev.spoticast.app

import dev.spoticast.app.runtime.LogStore
import dev.spoticast.app.ws.PlaybackUiState
import dev.spoticast.app.ws.SoloistProtocolParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SoloistProtocolTest {

    @Test
    fun parsesAuthStateAndPlaybackSnapshot() {
        var state = PlaybackUiState()

        state = SoloistProtocolParser.applyEvent(
            state,
            """{"type":"auth_state","logged_in":true,"is_active":true,"device_name":"Cocina"}""",
        )
        assertTrue(state.loggedIn)
        assertTrue(state.isActiveDevice)
        assertEquals("Cocina", state.deviceName)

        state = SoloistProtocolParser.applyEvent(
            state,
            """
            {
              "type": "playback_state",
              "status": "playing",
              "audio_quality": {"tier": "lossless", "source_bit_depth": 24},
              "volume": 72,
              "is_active": true,
              "options": {"shuffle": true, "repeat": "context", "playback_speed": 1.0},
              "position": {"position_ms": 45000, "timestamp_ms": 1000000, "speed": 1.0},
              "item": {
                "uri": "spotify:track:abc",
                "entity_type": "track",
                "decorations": {
                  "identity": {"name": "Test Song"},
                  "visual_identity": {"cover": [
                    {"url": "https://img/small", "size": "small"},
                    {"url": "https://img/xlarge", "size": "xlarge"}
                  ]},
                  "parent": {"entity": {"decorations": {"identity": {"name": "Test Album"}}}},
                  "creators": [{"entity": {"decorations": {"identity": {"name": "Artist A"}}}}],
                  "playback": {"duration_ms": 210000}
                }
              }
            }
            """.trimIndent(),
        )

        assertEquals("playing", state.status)
        assertEquals("Test Song", state.title)
        assertEquals("Artist A", state.artist)
        assertEquals("Test Album", state.album)
        assertEquals("https://img/xlarge", state.coverUrl)
        assertEquals(210000L, state.durationMs)
        assertEquals(72, state.volume)
        assertTrue(state.shuffle)
        assertEquals("context", state.repeatMode)
        assertEquals("LOSSLESS 24-BIT", state.qualityBadge)
        assertEquals(50000L, state.currentPositionMs(nowEpochMs = 1005000L))
    }

    @Test
    fun interpolatesStoppedPositionAndRedactsApiKey() {
        val paused = PlaybackUiState(
            status = "paused",
            durationMs = 120000L,
            positionAnchorMs = 30000L,
            positionTimestampMs = 1000L,
            positionSpeed = 0.0,
        )
        assertFalse(paused.isPlaying)
        assertEquals(30000L, paused.currentPositionMs(nowEpochMs = 50000L))

        val redacted = LogStore.redactSecrets("launching with --api-key spak_superSecret123_xyz ok")
        assertFalse(redacted.contains("superSecret123"))
        assertTrue(redacted.contains("spak_***REDACTED***"))
    }
}
