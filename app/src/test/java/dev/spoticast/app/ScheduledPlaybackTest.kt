package dev.spoticast.app

import dev.spoticast.app.scheduler.ScheduledPlayback
import dev.spoticast.app.scheduler.ScheduledTimeCalculator
import dev.spoticast.app.scheduler.SpotifyTrackSearchClient
import dev.spoticast.app.ws.SoloistProtocolParser
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class ScheduledPlaybackTest {

    @Test
    fun rollsOverNewYearsEveMidnightToJanuaryFirst() {
        val tz = TimeZone.getTimeZone("America/Argentina/Buenos_Aires")
        val dec31Evening = Calendar.getInstance(tz).apply {
            set(2026, Calendar.DECEMBER, 31, 23, 30, 15)
            set(Calendar.MILLISECOND, 400)
        }.timeInMillis

        val target = ScheduledTimeCalculator.computeNextTriggerEpochMs(
            hour = 0,
            minute = 0,
            second = 0,
            nowEpochMs = dec31Evening,
            timeZone = tz,
        )

        val expected = Calendar.getInstance(tz).apply {
            set(2027, Calendar.JANUARY, 1, 0, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        assertEquals(expected, target)
        assertTrue(ScheduledTimeCalculator.isTomorrow(target, dec31Evening, tz))
    }

    @Test
    fun schedulesSameDayWhenTargetSecondIsStillAhead() {
        val tz = TimeZone.getTimeZone("UTC")
        val now = Calendar.getInstance(tz).apply {
            set(2026, Calendar.DECEMBER, 31, 23, 58, 10)
            set(Calendar.MILLISECOND, 500)
        }.timeInMillis

        val target = ScheduledTimeCalculator.computeNextTriggerEpochMs(
            hour = 23,
            minute = 58,
            second = 14,
            nowEpochMs = now,
            timeZone = tz,
        )

        assertEquals(3_500L, target - now)
        assertFalse(ScheduledTimeCalculator.isTomorrow(target, now, tz))
        assertEquals("00:00:04", ScheduledTimeCalculator.formatCountdown(target - now))
    }

    @Test
    fun extractsSpotifyTrackIdsFromUrisAndLocalizedUrls() {
        assertEquals(
            "4cOdK2wGLETKBW3PvgPWqT",
            ScheduledTimeCalculator.extractSpotifyTrackId("spotify:track:4cOdK2wGLETKBW3PvgPWqT"),
        )
        assertEquals(
            "4cOdK2wGLETKBW3PvgPWqT",
            ScheduledTimeCalculator.extractSpotifyTrackId(
                "https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT?si=abc123",
            ),
        )
        assertEquals(
            "4cOdK2wGLETKBW3PvgPWqT",
            ScheduledTimeCalculator.extractSpotifyTrackId(
                "https://open.spotify.com/intl-es/track/4cOdK2wGLETKBW3PvgPWqT?si=xyz",
            ),
        )
        assertNull(ScheduledTimeCalculator.extractSpotifyTrackId("Bohemian Rhapsody"))
        assertEquals(
            "https://spotify.link/abc123XYZ",
            ScheduledTimeCalculator.extractShortSpotifyUrl("Check this https://spotify.link/abc123XYZ"),
        )
    }

    @Test
    fun parsesSpotifySearchApiAndOembedResponses() {
        val client = SpotifyTrackSearchClient(OkHttpClient())

        val searchJson = """
            {
              "tracks": {
                "items": [
                  {
                    "uri": "spotify:track:3n3Ppam7vgaVa1iaRUc9Lp",
                    "name": "Mr. Brightside",
                    "duration_ms": 222973,
                    "artists": [{"name": "The Killers"}],
                    "album": {
                      "name": "Hot Fuss",
                      "images": [
                        {"url": "https://img/640", "width": 640},
                        {"url": "https://img/300", "width": 300},
                        {"url": "https://img/64", "width": 64}
                      ]
                    }
                  }
                ]
              }
            }
        """.trimIndent()

        val tracks = client.parseSearchTracksResponse(searchJson)
        assertEquals(1, tracks.size)
        assertEquals("spotify:track:3n3Ppam7vgaVa1iaRUc9Lp", tracks[0].uri)
        assertEquals("Mr. Brightside", tracks[0].title)
        assertEquals("The Killers", tracks[0].artist)
        assertEquals("Hot Fuss", tracks[0].album)
        assertEquals("https://img/300", tracks[0].coverUrl)
        assertEquals(222973L, tracks[0].durationMs)

        val oembedJson = """
            {
              "title": "Never Gonna Give You Up",
              "thumbnail_url": "https://img/thumb.jpg"
            }
        """.trimIndent()
        val resolved = client.parseOembedResponse(
            oembedJson,
            "spotify:track:4cOdK2wGLETKBW3PvgPWqT",
        )
        assertEquals("Never Gonna Give You Up", resolved?.title)
        assertEquals("https://img/thumb.jpg", resolved?.coverUrl)
    }

    @Test
    fun parsesSoloistQueueChangedEvent() {
        val queueJson = """
            {
              "type": "queue_changed",
              "upcoming": [
                {
                  "uri": "spotify:track:2JRo0gjbX4GrCqBYdRohoo",
                  "entity_type": "track",
                  "decorations": {
                    "identity": {
                      "name": "Next Song",
                      "artists": [{"uri": "spotify:artist:1", "name": "Artist One"}]
                    }
                  }
                }
              ]
            }
        """.trimIndent()

        val upcoming = SoloistProtocolParser.parseQueueEvent(queueJson)
        assertEquals(1, upcoming?.size)
        assertEquals("spotify:track:2JRo0gjbX4GrCqBYdRohoo", upcoming?.first()?.uri)
        assertEquals("Next Song", upcoming?.first()?.displayName)
        assertEquals("Artist One", upcoming?.first()?.artistsLabel)
    }

    @Test
    fun serializesScheduledPlaybackWithAndWithoutTargetVolume() {
        val json = Json { ignoreUnknownKeys = true }
        val withVol = ScheduledPlayback(
            trackUri = "spotify:track:4cOdK2wGLETKBW3PvgPWqT",
            title = "Test",
            artist = "Artist",
            hour = 0,
            minute = 0,
            second = 0,
            targetEpochMs = 1_800_000_000_000L,
            targetVolume = 85,
        )
        val roundTrip = json.decodeFromString<ScheduledPlayback>(json.encodeToString(withVol))
        assertEquals(85, roundTrip.targetVolume)

        val legacyJson = """
            {"trackUri":"spotify:track:4cOdK2wGLETKBW3PvgPWqT","title":"Test","artist":"Artist","hour":0,"minute":0,"second":0,"targetEpochMs":1800000000000}
        """.trimIndent()
        val legacy = json.decodeFromString<ScheduledPlayback>(legacyJson)
        assertNull(legacy.targetVolume)
    }
}
