package dev.spoticast.app.scheduler

import kotlinx.serialization.Serializable
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

@Serializable
data class SpotifyTrackCandidate(
    val uri: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val coverUrl: String? = null,
    val durationMs: Long = 0L,
)

@Serializable
data class ScheduledPlayback(
    val trackUri: String,
    val title: String,
    val artist: String,
    val coverUrl: String? = null,
    val hour: Int,
    val minute: Int,
    val second: Int,
    val targetEpochMs: Long,
    val targetVolume: Int? = null,
)

sealed interface ScheduleEvent {
    data class Fired(
        val title: String,
        val firedAtMs: Long = System.currentTimeMillis(),
    ) : ScheduleEvent

    data class Failed(
        val title: String,
        val reason: String,
        val failedAtMs: Long = System.currentTimeMillis(),
    ) : ScheduleEvent
}

object ScheduledTimeCalculator {

    private val SPOTIFY_URI_REGEX = Regex("""spotify:track:([A-Za-z0-9]{22})""")
    private val SPOTIFY_URL_REGEX = Regex(
        """https?://(?:open|play)\.spotify\.com/(?:intl-[a-zA-Z0-9-]+/)?track/([A-Za-z0-9]{22})""",
        RegexOption.IGNORE_CASE,
    )
    private val SPOTIFY_SHORT_LINK_REGEX = Regex(
        """https?://(?:spotify\.link|spoti\.fi|spotify\.app\.link)/[^\s]+""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Computes the next wall-clock epoch timestamp (at .000 ms) matching [hour]:[minute]:[second]
     * strictly in the future relative to [nowEpochMs]. If that time has already passed today
     * (e.g. scheduling 00:00:00 at 23:30 on Dec 31), rolls over to tomorrow automatically.
     */
    fun computeNextTriggerEpochMs(
        hour: Int,
        minute: Int,
        second: Int,
        nowEpochMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
    ): Long {
        val safeHour = hour.coerceIn(0, 23)
        val safeMinute = minute.coerceIn(0, 59)
        val safeSecond = second.coerceIn(0, 59)

        val cal = Calendar.getInstance(timeZone).apply {
            timeInMillis = nowEpochMs
            set(Calendar.HOUR_OF_DAY, safeHour)
            set(Calendar.MINUTE, safeMinute)
            set(Calendar.SECOND, safeSecond)
            set(Calendar.MILLISECOND, 0)
        }
        if (cal.timeInMillis <= nowEpochMs) {
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return cal.timeInMillis
    }

    fun isTomorrow(
        targetEpochMs: Long,
        nowEpochMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
    ): Boolean {
        val nowCal = Calendar.getInstance(timeZone).apply { timeInMillis = nowEpochMs }
        val targetCal = Calendar.getInstance(timeZone).apply { timeInMillis = targetEpochMs }
        return nowCal.get(Calendar.YEAR) != targetCal.get(Calendar.YEAR) ||
            nowCal.get(Calendar.DAY_OF_YEAR) != targetCal.get(Calendar.DAY_OF_YEAR)
    }

    fun formatTimeHms(hour: Int, minute: Int, second: Int): String {
        return String.format(
            Locale.US,
            "%02d:%02d:%02d",
            hour.coerceIn(0, 23),
            minute.coerceIn(0, 59),
            second.coerceIn(0, 59),
        )
    }

    fun formatCountdown(remainingMs: Long): String {
        val totalSec = ((remainingMs + 999L) / 1000L).coerceAtLeast(0L)
        val hours = totalSec / 3600L
        val minutes = (totalSec % 3600L) / 60L
        val seconds = totalSec % 60L
        return String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
    }

    fun extractSpotifyTrackId(rawInput: String): String? {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return null
        SPOTIFY_URI_REGEX.find(trimmed)?.groupValues?.getOrNull(1)?.let { return it }
        SPOTIFY_URL_REGEX.find(trimmed)?.groupValues?.getOrNull(1)?.let { return it }
        return null
    }

    fun extractShortSpotifyUrl(rawInput: String): String? {
        return SPOTIFY_SHORT_LINK_REGEX.find(rawInput.trim())?.value
    }

    fun canonicalTrackUri(trackId: String): String = "spotify:track:$trackId"
}
