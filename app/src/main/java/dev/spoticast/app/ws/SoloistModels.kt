package dev.spoticast.app.ws

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class SoloistCoverImage(
    val url: String = "",
    val size: String = "",
)

@Serializable
data class SoloistArtistName(
    val uri: String = "",
    val name: String = "",
)

@Serializable
data class SoloistIdentity(
    val name: String = "",
    val artists: List<SoloistArtistName> = emptyList(),
)

@Serializable
data class SoloistVisualIdentity(
    val cover: List<SoloistCoverImage> = emptyList(),
)

@Serializable
data class SoloistEntityRef(
    val entity: SoloistEntity? = null,
)

@Serializable
data class SoloistPlaybackMeta(
    @SerialName("duration_ms") val durationMs: Long = 0L,
    @SerialName("content_ratings") val contentRatings: List<String> = emptyList(),
)

@Serializable
data class SoloistDecorations(
    val identity: SoloistIdentity? = null,
    @SerialName("visual_identity") val visualIdentity: SoloistVisualIdentity? = null,
    val parent: SoloistEntityRef? = null,
    val creators: List<SoloistEntityRef> = emptyList(),
    val playback: SoloistPlaybackMeta? = null,
)

@Serializable
data class SoloistEntity(
    val uri: String = "",
    @SerialName("entity_type") val entityType: String = "",
    val decorations: SoloistDecorations? = null,
) {
    val displayName: String get() = decorations?.identity?.name.orEmpty()
    val albumName: String get() = decorations?.parent?.entity?.displayName.orEmpty()
    val artistsLabel: String
        get() = decorations?.creators
            ?.mapNotNull { it.entity?.displayName?.takeIf(String::isNotBlank) }
            ?.takeIf { it.isNotEmpty() }
            ?.joinToString(", ")
            ?: decorations?.identity?.artists
                ?.mapNotNull { it.name.takeIf(String::isNotBlank) }
                ?.joinToString(", ")
                .orEmpty()
    val durationMs: Long get() = decorations?.playback?.durationMs ?: 0L
    val bestCoverUrl: String?
        get() {
            val covers = decorations?.visualIdentity?.cover ?: return null
            var bestUrl: String? = null
            var bestRank = -1
            for (c in covers) {
                if (c.url.isBlank()) continue
                val rank = when (c.size.lowercase()) {
                    "xlarge" -> 4
                    "large" -> 3
                    "default" -> 2
                    "small" -> 1
                    else -> 0
                }
                if (rank >= bestRank) {
                    bestRank = rank
                    bestUrl = c.url
                }
            }
            return bestUrl
        }
}

@Serializable
data class SoloistPosition(
    @SerialName("position_ms") val positionMs: Long = 0L,
    @SerialName("timestamp_ms") val timestampMs: Long = 0L,
    val speed: Double = 0.0,
)

@Serializable
data class SoloistAudioQuality(
    val tier: String = "unknown",
    @SerialName("source_bit_depth") val sourceBitDepth: Int? = null,
) {
    val badgeLabel: String?
        get() = when (tier.lowercase()) {
            "lossless" -> if (sourceBitDepth != null) "LOSSLESS ${sourceBitDepth}-BIT" else "LOSSLESS"
            "very_high" -> "320 KBPS"
            "high" -> "160 KBPS"
            "normal" -> "96 KBPS"
            "low" -> "24 KBPS"
            else -> null
        }
}

@Serializable
data class SoloistOptions(
    val shuffle: Boolean = false,
    val repeat: String = "off", // off | context | track
    @SerialName("playback_speed") val playbackSpeed: Double = 1.0,
)

data class PlaybackUiState(
    val wsConnected: Boolean = false,
    val loggedIn: Boolean = false,
    val isActiveDevice: Boolean = false,
    val deviceName: String = "",
    val status: String = "idle", // idle | playing | paused | buffering
    val trackUri: String = "",
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val coverUrl: String? = null,
    val durationMs: Long = 0L,
    val positionAnchorMs: Long = 0L,
    val positionTimestampMs: Long = 0L,
    val positionSpeed: Double = 0.0,
    val volume: Int = 40,
    val shuffle: Boolean = false,
    val repeatMode: String = "off",
    val qualityBadge: String? = null,
    val lastError: String? = null,
) {
    val isPlaying: Boolean get() = status == "playing" || status == "buffering"
    val hasTrack: Boolean get() = title.isNotBlank() || trackUri.isNotBlank()

    fun currentPositionMs(nowEpochMs: Long = System.currentTimeMillis()): Long {
        if (durationMs <= 0L) return positionAnchorMs.coerceAtLeast(0L)
        if (positionSpeed == 0.0 || positionTimestampMs <= 0L) {
            return positionAnchorMs.coerceIn(0L, durationMs)
        }
        val elapsed = (nowEpochMs - positionTimestampMs).coerceAtLeast(0L)
        val estimated = positionAnchorMs + (elapsed * positionSpeed).toLong()
        return estimated.coerceIn(0L, durationMs)
    }
}
