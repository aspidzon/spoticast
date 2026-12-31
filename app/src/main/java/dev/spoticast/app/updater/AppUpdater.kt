package dev.spoticast.app.updater

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import dev.spoticast.app.SpoticastApp
import dev.spoticast.app.runtime.LogStore
import dev.spoticast.app.runtime.SoloistAbi
import dev.spoticast.app.service.ServiceStateHolder
import dev.spoticast.app.service.ServiceStatus
import dev.spoticast.app.service.SoloistService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

@Serializable
data class ReleaseAsset(
    val name: String = "",
    @SerialName("browser_download_url") val browserDownloadUrl: String = "",
    val size: Long = 0L,
)

@Serializable
data class GitHubRelease(
    @SerialName("tag_name") val tagName: String = "",
    val name: String = "",
    val body: String = "",
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    val assets: List<ReleaseAsset> = emptyList(),
)

sealed class UpdateUiState {
    data object Idle : UpdateUiState()
    data object Checking : UpdateUiState()
    data class UpToDate(val currentVersion: String, val latestTag: String?) : UpdateUiState()
    data class Available(
        val tag: String,
        val notes: String,
        val assetName: String,
        val assetUrl: String,
        val assetSizeBytes: Long,
    ) : UpdateUiState()
    data class NeedsInstallPermission(val available: Available) : UpdateUiState()
    data class Downloading(val fraction: Float, val status: String) : UpdateUiState()
    data class Installing(
        val status: String,
        val confirmIntent: Intent? = null,
        val downloadUrl: String? = null,
    ) : UpdateUiState()
    data class Error(val message: String) : UpdateUiState()
}

data class ParsedVersion(
    val segments: List<Int>,
    val preRelease: String? = null,
) : Comparable<ParsedVersion> {
    val major: Int get() = segments.getOrElse(0) { 0 }
    val minor: Int get() = segments.getOrElse(1) { 0 }
    val patch: Int get() = segments.getOrElse(2) { 0 }

    override fun compareTo(other: ParsedVersion): Int {
        val maxSegments = maxOf(segments.size, other.segments.size)
        for (i in 0 until maxSegments) {
            val a = segments.getOrElse(i) { 0 }
            val b = other.segments.getOrElse(i) { 0 }
            if (a != b) return a.compareTo(b)
        }

        val a = preRelease
        val b = other.preRelease
        if (a == b) return 0
        // Stable release is always newer than a prerelease of the same numeric version
        if (a == null) return 1
        if (b == null) return -1

        val aParts = a.split('.', '-')
        val bParts = b.split('.', '-')
        val maxLen = maxOf(aParts.size, bParts.size)
        for (i in 0 until maxLen) {
            if (i >= aParts.size) return -1
            if (i >= bParts.size) return 1
            val pa = aParts[i]
            val pb = bParts[i]
            val na = pa.toIntOrNull()
            val nb = pb.toIntOrNull()
            val cmp = when {
                na != null && nb != null -> na.compareTo(nb)
                na != null -> -1
                nb != null -> 1
                else -> pa.compareTo(pb, ignoreCase = true)
            }
            if (cmp != 0) return cmp
        }
        return 0
    }
}

object VersionComparator {
    private val versionRegex = Regex("^[vV]?(\\d+(?:\\.\\d+)+)(?:-([0-9A-Za-z.-]+))?(?:\\+[0-9A-Za-z.-]+)?$")

    fun parse(raw: String): ParsedVersion? {
        val m = versionRegex.matchEntire(raw.trim()) ?: return null
        val segments = m.groupValues[1].split('.').map { it.toIntOrNull() ?: return null }
        return ParsedVersion(
            segments = segments,
            preRelease = m.groupValues[2].takeIf { it.isNotBlank() },
        )
    }

    fun isNewer(remoteTag: String, currentVersion: String): Boolean {
        val remote = parse(remoteTag) ?: return false
        val current = parse(currentVersion) ?: return false
        return remote > current
    }

    fun selectApkAsset(assets: List<ReleaseAsset>, abi: SoloistAbi): ReleaseAsset? {
        val apks = assets.filter {
            it.name.endsWith(".apk", ignoreCase = true) && it.browserDownloadUrl.isNotBlank()
        }
        if (apks.isEmpty()) return null

        val abiMatches = apks.filter { it.name.contains(abi.androidAbi, ignoreCase = true) }
        abiMatches.firstOrNull { it.name.contains("release", ignoreCase = true) }?.let { return it }
        abiMatches.firstOrNull()?.let { return it }

        val universal = apks.filter { it.name.contains("universal", ignoreCase = true) }
        universal.firstOrNull { it.name.contains("release", ignoreCase = true) }?.let { return it }
        universal.firstOrNull()?.let { return it }

        return apks.firstOrNull { it.name.contains("release", ignoreCase = true) } ?: apks.first()
    }
}

object AppUpdater {
    const val RELEASES_API_URL = "https://api.github.com/repos/aspidzon/spoticast/releases?per_page=10"
    private const val CACHED_APK_NAME = "spoticast-update.apk"

    private val json by lazy {
        Json {
            ignoreUnknownKeys = true
            isLenient = true
        }
    }

    private fun clientFor(baseClient: OkHttpClient?): OkHttpClient {
        val builder = baseClient?.newBuilder() ?: OkHttpClient.Builder().followRedirects(true)
        return builder
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .build()
    }

    private val _state = MutableStateFlow<UpdateUiState>(UpdateUiState.Idle)
    val state: StateFlow<UpdateUiState> = _state.asStateFlow()

    fun reset() {
        _state.value = UpdateUiState.Idle
    }

    suspend fun checkForUpdates(
        currentVersion: String,
        abi: SoloistAbi,
        baseClient: OkHttpClient? = null,
    ) = withContext(Dispatchers.IO) {
        _state.value = UpdateUiState.Checking
        LogStore.info("Updater", "Buscando actualizaciones en GitHub (actual=v$currentVersion, abi=${abi.androidAbi})...")
        try {
            val req = Request.Builder()
                .url(RELEASES_API_URL)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "Spoticast-Android/$currentVersion")
                .build()

            clientFor(baseClient).newCall(req).execute().use { response ->
                if (!response.isSuccessful) {
                    val msg = "GitHub respondió HTTP ${response.code} al buscar actualizaciones."
                    LogStore.warn("Updater", msg)
                    _state.value = UpdateUiState.Error(msg)
                    return@withContext
                }
                val body = response.body?.string().orEmpty()
                val releases = json.decodeFromString<List<GitHubRelease>>(body)
                    .filter { !it.draft }

                val candidatesWithApk = releases.mapNotNull { release ->
                    VersionComparator.selectApkAsset(release.assets, abi)?.let { asset -> release to asset }
                }

                if (candidatesWithApk.isEmpty()) {
                    _state.value = UpdateUiState.UpToDate(currentVersion, null)
                    LogStore.info("Updater", "No hay releases publicados con APKs todavía.")
                    return@withContext
                }

                val (latestWithApk, asset) = candidatesWithApk
                    .maxWithOrNull(compareBy { VersionComparator.parse(it.first.tagName) })
                    ?: candidatesWithApk.first()

                val remoteParsed = VersionComparator.parse(latestWithApk.tagName)
                val currentParsed = VersionComparator.parse(currentVersion)
                if (remoteParsed == null || currentParsed == null) {
                    val normalizedRemote = latestWithApk.tagName.trim().removePrefix("v").removePrefix("V")
                    val normalizedCurrent = currentVersion.trim().removePrefix("v").removePrefix("V")
                    if (normalizedRemote.equals(normalizedCurrent, ignoreCase = true)) {
                        _state.value = UpdateUiState.UpToDate(currentVersion, latestWithApk.tagName)
                        LogStore.info("Updater", "Spoticast está al día (${latestWithApk.tagName}).")
                    } else {
                        val msg = "No se pudo comparar la versión instalada ($currentVersion) con ${latestWithApk.tagName}."
                        LogStore.warn("Updater", msg)
                        _state.value = UpdateUiState.Error(msg)
                    }
                } else if (remoteParsed > currentParsed) {
                    _state.value = UpdateUiState.Available(
                        tag = latestWithApk.tagName,
                        notes = latestWithApk.body.trim(),
                        assetName = asset.name,
                        assetUrl = asset.browserDownloadUrl,
                        assetSizeBytes = asset.size,
                    )
                    LogStore.info("Updater", "Nueva versión disponible: ${latestWithApk.tagName} (${asset.name})")
                } else {
                    _state.value = UpdateUiState.UpToDate(currentVersion, latestWithApk.tagName)
                    LogStore.info("Updater", "Spoticast está al día (${latestWithApk.tagName}).")
                }
            }
        } catch (e: Exception) {
            val msg = "Error buscando actualizaciones: ${e.message ?: "sin conexión"}"
            LogStore.error("Updater", msg)
            _state.value = UpdateUiState.Error(msg)
        }
    }

    suspend fun downloadAndInstall(context: Context, available: UpdateUiState.Available) =
        withContext(Dispatchers.IO) {
            val appCtx = context.applicationContext
            if (!appCtx.packageManager.canRequestPackageInstalls()) {
                _state.value = UpdateUiState.NeedsInstallPermission(available)
                return@withContext
            }

            val apkFile = File(appCtx.cacheDir, CACHED_APK_NAME)
            apkFile.delete()

            try {
                _state.value = UpdateUiState.Downloading(0f, "Conectando con GitHub Releases...")
                val req = Request.Builder()
                    .url(available.assetUrl)
                    .header("Accept", "application/octet-stream")
                    .header("User-Agent", "Spoticast-Android")
                    .build()

                val baseClient = (appCtx as? SpoticastApp)?.sharedHttpClient
                clientFor(baseClient).newCall(req).execute().use { response ->
                    if (!response.isSuccessful) {
                        throw IllegalStateException("HTTP ${response.code} al descargar ${available.assetName}")
                    }
                    val body = response.body ?: throw IllegalStateException("Respuesta vacía al descargar APK")
                    val total = if (body.contentLength() > 0L) body.contentLength() else available.assetSizeBytes

                    body.byteStream().use { input ->
                        FileOutputStream(apkFile).use { output ->
                            val buf = ByteArray(64 * 1024)
                            var copied = 0L
                            var lastReportMs = 0L
                            while (true) {
                                val read = input.read(buf)
                                if (read <= 0) break
                                output.write(buf, 0, read)
                                copied += read
                                val now = System.currentTimeMillis()
                                if (now - lastReportMs >= 100L || (total > 0L && copied >= total)) {
                                    lastReportMs = now
                                    val frac = if (total > 0L) (copied.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0.5f
                                    val mb = copied / (1024f * 1024f)
                                    val label = if (total > 0L) {
                                        "Descargando %.1f / %.1f MB...".format(mb, total / (1024f * 1024f))
                                    } else {
                                        "Descargando %.1f MB...".format(mb)
                                    }
                                    _state.value = UpdateUiState.Downloading(frac, label)
                                }
                            }
                        }
                    }
                }

                // Stop Soloist cleanly and wait until the service actually stops so native libs are released
                _state.value = UpdateUiState.Installing("Deteniendo Soloist y preparando instalador...")
                LogStore.info("Updater", "APK descargado (${apkFile.length()} bytes). Deteniendo Soloist...")
                runCatching { SoloistService.stop(appCtx) }
                var waited = 0
                while (waited < 25 && ServiceStateHolder.snapshot.value.status != ServiceStatus.STOPPED) {
                    delay(100L)
                    waited++
                }

                val apkUri = FileProvider.getUriForFile(
                    appCtx,
                    "${appCtx.packageName}.fileprovider",
                    apkFile,
                )
                // Always launch PackageInstaller in its own detached task so Android killing
                // our process during self-update never tears down the installer UI.
                val installIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(apkUri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }

                _state.value = UpdateUiState.Installing(
                    status = "Instalador listo. Confirma \"Actualizar\" en el diálogo del sistema.",
                    confirmIntent = installIntent,
                    downloadUrl = available.assetUrl,
                )

                withContext(Dispatchers.Main) {
                    appCtx.startActivity(installIntent)
                    LogStore.info("Updater", "Instalador del sistema abierto para ${available.assetName}")
                }
            } catch (e: Exception) {
                apkFile.delete()
                val msg = "No se pudo actualizar: ${e.message ?: "error desconocido"}"
                LogStore.error("Updater", msg)
                _state.value = UpdateUiState.Error(msg)
            }
        }

    fun clearCachedApk(context: Context) {
        File(context.cacheDir, CACHED_APK_NAME).delete()
    }
}

class AppUpdatedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        runCatching { AppUpdater.clearCachedApk(context) }
        LogStore.info("Updater", "Spoticast actualizado correctamente.")
        val app = context.applicationContext as? SpoticastApp ?: return
        val s = app.preferences.settings.value
        if (s.onboardingCompleted && s.hasApiKey && app.runtimeManager.isSoloistInstalled()) {
            runCatching { SoloistService.start(context) }
        }
    }
}
