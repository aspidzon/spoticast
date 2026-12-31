package dev.spoticast.app

import dev.spoticast.app.runtime.LogStore
import dev.spoticast.app.ws.PlaybackUiState
import dev.spoticast.app.ws.SoloistProtocolParser
import dev.spoticast.app.ws.SoloistWebSocketClient
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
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

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun skipPreviousTrackSendsSecondSkipWhenSoloistRestartsCurrentTrack() = runTest {
        val sentCommands = mutableListOf<String>()
        val client = SoloistWebSocketClient(
            scope = this,
            onStateChanged = {},
            nowEpochMsProvider = { 1_000_000L },
            sendOverride = { sentCommands.add(it); true },
        )

        client.handleIncomingMessage(
            """
            {
              "type": "playback_state",
              "status": "playing",
              "position": {"position_ms": 45000, "timestamp_ms": 1000000, "speed": 1.0},
              "item": {
                "uri": "spotify:track:current",
                "entity_type": "track",
                "decorations": {
                  "identity": {"name": "Current Song"},
                  "playback": {"duration_ms": 180000}
                }
              }
            }
            """.trimIndent(),
        )

        client.skipPreviousTrack()
        runCurrent()
        assertEquals(1, sentCommands.count { it.contains("\"skip_prev\"") })

        // Simulate Soloist restarting current track to 0ms instead of switching tracks
        client.handleIncomingMessage(
            """{"type":"position_sync","position":{"position_ms":0,"timestamp_ms":1000050,"speed":1.0}}""",
        )
        advanceTimeBy(150L)
        runCurrent()

        assertEquals(2, sentCommands.count { it.contains("\"skip_prev\"") })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun skipPreviousTrackDoesNotDoubleSkipWhenTrackAlreadyChanged() = runTest {
        val sentCommands = mutableListOf<String>()
        val client = SoloistWebSocketClient(
            scope = this,
            onStateChanged = {},
            nowEpochMsProvider = { 1_000_000L },
            sendOverride = { sentCommands.add(it); true },
        )

        client.handleIncomingMessage(
            """
            {
              "type": "playback_state",
              "status": "playing",
              "position": {"position_ms": 2200, "timestamp_ms": 1000000, "speed": 1.0},
              "item": {
                "uri": "spotify:track:current",
                "entity_type": "track",
                "decorations": {
                  "identity": {"name": "Current Song"},
                  "playback": {"duration_ms": 180000}
                }
              }
            }
            """.trimIndent(),
        )

        client.skipPreviousTrack()
        runCurrent()
        assertEquals(1, sentCommands.count { it.contains("\"skip_prev\"") })

        // Simulate position_sync(0) arriving immediately before track_changed
        client.handleIncomingMessage(
            """{"type":"position_sync","position":{"position_ms":0,"timestamp_ms":1000020,"speed":1.0}}""",
        )
        advanceTimeBy(40L)
        client.handleIncomingMessage(
            """
            {
              "type": "track_changed",
              "item": {
                "uri": "spotify:track:previous",
                "entity_type": "track",
                "decorations": {
                  "identity": {"name": "Previous Song"},
                  "playback": {"duration_ms": 200000}
                }
              }
            }
            """.trimIndent(),
        )
        advanceTimeBy(800L)
        runCurrent()

        assertEquals(1, sentCommands.count { it.contains("\"skip_prev\"") })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun skipPreviousTrackFallsBackAfterTimeoutWhenPastThreeSeconds() = runTest {
        val sentCommands = mutableListOf<String>()
        val client = SoloistWebSocketClient(
            scope = this,
            onStateChanged = {},
            nowEpochMsProvider = { 1_000_000L },
            sendOverride = { sentCommands.add(it); true },
        )

        client.handleIncomingMessage(
            """
            {
              "type": "playback_state",
              "status": "paused",
              "position": {"position_ms": 30000, "timestamp_ms": 1000000, "speed": 0.0},
              "item": {
                "uri": "spotify:track:current",
                "entity_type": "track",
                "decorations": {
                  "identity": {"name": "Current Song"},
                  "playback": {"duration_ms": 180000}
                }
              }
            }
            """.trimIndent(),
        )

        client.skipPreviousTrack()
        runCurrent()
        assertEquals(1, sentCommands.count { it.contains("\"skip_prev\"") })

        advanceTimeBy(700L)
        runCurrent()
        assertEquals(2, sentCommands.count { it.contains("\"skip_prev\"") })
    }

    @Test
    fun singlePassParserReturnsEventTypeAndLogStoreSkipsCopiesWithoutSubscribers() {
        val (eventType, state) = SoloistProtocolParser.applyEventWithType(
            PlaybackUiState(),
            """{"type":"volume_changed","volume":83}""",
        )
        assertEquals("volume_changed", eventType)
        assertEquals(83, state.volume)

        LogStore.clear()
        LogStore.info("Test", "line with \u001B[32mcolor\u001B[0m and spak_secret123")
        // With zero active subscribers, StateFlow snapshot stays empty until syncSnapshot()
        assertTrue(LogStore.lines.value.isEmpty())
        val exported = LogStore.exportAsText()
        assertTrue(exported.contains("spak_***REDACTED***"))
        assertFalse(exported.contains("secret123"))
        assertFalse(exported.contains("\u001B"))

        LogStore.syncSnapshot()
        assertEquals(1, LogStore.lines.value.size)
        LogStore.clear()
    }
}
