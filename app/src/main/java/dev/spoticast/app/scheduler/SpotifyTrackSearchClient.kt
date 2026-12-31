package dev.spoticast.app.scheduler

import dev.spoticast.app.runtime.LogStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Base64
import java.util.concurrent.TimeUnit

sealed interface TrackSearchResult {
    data class Results(val tracks: List<SpotifyTrackCandidate>) : TrackSearchResult
    data object NeedsCredentials : TrackSearchResult
    data class Error(val message: String) : TrackSearchResult
}

/**
 * Resolves Spotify track links/URIs (via official public oEmbed, no credentials required)
 * and searches the Spotify catalog by text query using official Client Credentials OAuth.
 */
class SpotifyTrackSearchClient(
    baseClient: OkHttpClient,
) {
    private val httpClient: OkHttpClient = baseClient.newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val tokenLock = Any()
    private var cachedToken: String? = null
    private var cachedTokenExpiresAtMs: Long = 0L
    private var cachedCredentialsKey: String? = null

    fun invalidateTokenCache() {
        synchronized(tokenLock) {
            cachedToken = null
            cachedTokenExpiresAtMs = 0L
            cachedCredentialsKey = null
        }
    }

    suspend fun searchOrResolve(
        query: String,
        clientId: String?,
        clientSecret: String?,
    ): TrackSearchResult = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            return@withContext TrackSearchResult.Results(emptyList())
        }

        // 1. Direct Spotify URI or open.spotify.com/track/... URL (works without API credentials)
        val directTrackId = ScheduledTimeCalculator.extractSpotifyTrackId(trimmed)
        if (directTrackId != null) {
            return@withContext resolveTrackById(directTrackId, clientId, clientSecret)
        }

        // 2. Short share link (spotify.link / spoti.fi) -> follow redirect to extract track ID
        val shortUrl = ScheduledTimeCalculator.extractShortSpotifyUrl(trimmed)
        if (shortUrl != null) {
            val resolvedId = resolveShortLinkToTrackId(shortUrl)
            if (resolvedId != null) {
                return@withContext resolveTrackById(resolvedId, clientId, clientSecret)
            }
            return@withContext TrackSearchResult.Error(
                "Could not resolve a Spotify track from that link.",
            )
        }

        // 3. Free-text catalog search via official Spotify Web API Client Credentials
        val cleanId = clientId?.trim().orEmpty()
        val cleanSecret = clientSecret?.trim().orEmpty()
        if (cleanId.isEmpty() || cleanSecret.isEmpty()) {
            return@withContext TrackSearchResult.NeedsCredentials
        }

        searchSpotifyCatalog(trimmed, cleanId, cleanSecret)
    }

    private fun resolveShortLinkToTrackId(shortUrl: String): String? {
        return runCatching {
            val req = Request.Builder()
                .url(shortUrl)
                .header("User-Agent", "Spoticast/1.0")
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val finalUrl = resp.request.url.toString()
                ScheduledTimeCalculator.extractSpotifyTrackId(finalUrl)
                    ?: resp.body?.string()?.let { body ->
                        ScheduledTimeCalculator.extractSpotifyTrackId(body)
                    }
            }
        }.getOrNull()
    }

    private fun resolveTrackById(
        trackId: String,
        clientId: String?,
        clientSecret: String?,
    ): TrackSearchResult {
        val uri = ScheduledTimeCalculator.canonicalTrackUri(trackId)

        // If the user configured Web API credentials, try fetching rich metadata first
        val cleanId = clientId?.trim().orEmpty()
        val cleanSecret = clientSecret?.trim().orEmpty()
        if (cleanId.isNotEmpty() && cleanSecret.isNotEmpty()) {
            val rich = runCatching {
                val token = fetchAccessToken(cleanId, cleanSecret) ?: return@runCatching null
                val req = Request.Builder()
                    .url("https://api.spotify.com/v1/tracks/$trackId")
                    .header("Authorization", "Bearer $token")
                    .get()
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val body = resp.body?.string() ?: return@use null
                    parseTrackObject(json.parseToJsonElement(body).jsonObject)
                }
            }.getOrNull()
            if (rich != null) {
                return TrackSearchResult.Results(listOf(rich))
            }
        }

        // Official public Spotify oEmbed endpoint (no credentials required)
        val oembed = runCatching {
            val url = "https://open.spotify.com/oembed".toHttpUrl().newBuilder()
                .addQueryParameter("url", "https://open.spotify.com/track/$trackId")
                .build()
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "Spoticast/1.0")
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = resp.body?.string() ?: return@use null
                parseOembedResponse(body, uri)
            }
        }.getOrNull()

        if (oembed != null) {
            return TrackSearchResult.Results(listOf(oembed))
        }

        // Even if offline/oEmbed unavailable, a valid Spotify track ID is still playable by Soloist
        return TrackSearchResult.Results(
            listOf(
                SpotifyTrackCandidate(
                    uri = uri,
                    title = "Spotify Track ($trackId)",
                    artist = "spotify:track:$trackId",
                ),
            ),
        )
    }

    private fun searchSpotifyCatalog(
        query: String,
        clientId: String,
        clientSecret: String,
    ): TrackSearchResult {
        return try {
            var token = fetchAccessToken(clientId, clientSecret)
                ?: return TrackSearchResult.Error(
                    "Spotify authentication failed. Check your Client ID and Client Secret.",
                )

            val response = executeSearchCall(query, token)
            if (response.first == 401) {
                invalidateTokenCache()
                token = fetchAccessToken(clientId, clientSecret)
                    ?: return TrackSearchResult.Error(
                        "Spotify authentication failed. Check your Client ID and Client Secret.",
                    )
                val retry = executeSearchCall(query, token)
                return handleSearchHttpResponse(retry.first, retry.second)
            }

            handleSearchHttpResponse(response.first, response.second)
        } catch (e: Exception) {
            LogStore.warn("Search", "Error buscando en Spotify: ${e.message}")
            TrackSearchResult.Error(e.message ?: "Network error while searching Spotify.")
        }
    }

    private fun executeSearchCall(query: String, token: String): Pair<Int, String?> {
        // limit=10 respects Spotify Web API Development Mode search cap
        val url = "https://api.spotify.com/v1/search".toHttpUrl().newBuilder()
            .addQueryParameter("q", query)
            .addQueryParameter("type", "track")
            .addQueryParameter("limit", "10")
            .build()
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .get()
            .build()
        return httpClient.newCall(req).execute().use { resp ->
            resp.code to resp.body?.string()
        }
    }

    private fun handleSearchHttpResponse(code: Int, body: String?): TrackSearchResult {
        return when {
            code == 401 || code == 403 -> TrackSearchResult.Error(
                "Spotify API rejected the request (HTTP $code). Verify your Client ID, Secret, and Premium developer account.",
            )
            code == 429 -> TrackSearchResult.Error(
                "Spotify rate limit reached (HTTP 429). Wait a few seconds and try again.",
            )
            code !in 200..299 || body.isNullOrBlank() -> TrackSearchResult.Error(
                "Spotify search failed (HTTP $code).",
            )
            else -> TrackSearchResult.Results(parseSearchTracksResponse(body))
        }
    }

    private fun fetchAccessToken(clientId: String, clientSecret: String): String? {
        val credsKey = "$clientId:${clientSecret.hashCode()}"
        val now = System.currentTimeMillis()
        synchronized(tokenLock) {
            val current = cachedToken
            if (current != null && cachedCredentialsKey == credsKey && now < cachedTokenExpiresAtMs) {
                return current
            }
        }

        val basic = Base64.getEncoder()
            .encodeToString("$clientId:$clientSecret".toByteArray(Charsets.UTF_8))
        val body = FormBody.Builder()
            .add("grant_type", "client_credentials")
            .build()
        val req = Request.Builder()
            .url("https://accounts.spotify.com/api/token")
            .header("Authorization", "Basic $basic")
            .post(body)
            .build()

        return httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                LogStore.warn("Search", "Token Spotify falló: HTTP ${resp.code}")
                return@use null
            }
            val raw = resp.body?.string() ?: return@use null
            val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
                ?: return@use null
            val token = obj["access_token"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: return@use null
            val expiresInSec = obj["expires_in"]?.jsonPrimitive?.intOrNull ?: 3600
            val expiresAt = System.currentTimeMillis() + ((expiresInSec - 60).coerceAtLeast(60) * 1000L)
            synchronized(tokenLock) {
                cachedToken = token
                cachedTokenExpiresAtMs = expiresAt
                cachedCredentialsKey = credsKey
            }
            token
        }
    }

    internal fun parseOembedResponse(rawJson: String, canonicalUri: String): SpotifyTrackCandidate? {
        val obj = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return null
        val title = obj["title"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
        val thumb = obj["thumbnail_url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        val author = obj["author_name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: "Spotify"
        return SpotifyTrackCandidate(
            uri = canonicalUri,
            title = title,
            artist = author,
            coverUrl = thumb,
        )
    }

    internal fun parseSearchTracksResponse(rawJson: String): List<SpotifyTrackCandidate> {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull()
            ?: return emptyList()
        val items = root["tracks"]?.jsonObject?.get("items")?.jsonArray ?: return emptyList()
        return items.mapNotNull { elem ->
            runCatching { parseTrackObject(elem.jsonObject) }.getOrNull()
        }
    }

    private fun parseTrackObject(obj: JsonObject): SpotifyTrackCandidate? {
        val uri = obj["uri"]?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("spotify:track:") }
            ?: obj["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.length == 22 }
                ?.let { ScheduledTimeCalculator.canonicalTrackUri(it) }
            ?: return null
        val title = obj["name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
        val artists = (obj["artists"] as? JsonArray)
            ?.mapNotNull { runCatching { it.jsonObject["name"]?.jsonPrimitive?.contentOrNull }.getOrNull() }
            ?.filter { it.isNotBlank() }
            ?.joinToString(", ")
            .orEmpty()
        val albumObj = obj["album"] as? JsonObject
        val albumName = albumObj?.get("name")?.jsonPrimitive?.contentOrNull.orEmpty()
        val images = albumObj?.get("images") as? JsonArray
        val coverUrl = pickBestCoverImage(images)
        val durationMs = obj["duration_ms"]?.jsonPrimitive?.longOrNull ?: 0L

        return SpotifyTrackCandidate(
            uri = uri,
            title = title,
            artist = artists,
            album = albumName,
            coverUrl = coverUrl,
            durationMs = durationMs,
        )
    }

    private fun pickBestCoverImage(images: JsonArray?): String? {
        if (images == null || images.isEmpty()) return null
        // Prefer ~300px thumbnail (middle element) for fast, low-RAM list rendering
        val parsed = images.mapNotNull { elem ->
            runCatching {
                val obj = elem.jsonObject
                val url = obj["url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: return@runCatching null
                val width = obj["width"]?.jsonPrimitive?.intOrNull ?: 0
                url to width
            }.getOrNull()
        }
        return parsed.minByOrNull { kotlin.math.abs(it.second - 300) }?.first
            ?: parsed.firstOrNull()?.first
    }
}
