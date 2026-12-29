package dev.spoticast.app.updater

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import dev.spoticast.app.runtime.LogStore
import dev.spoticast.app.runtime.SoloistAbi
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
    ) : UpdateUiState()
    data class Error(val message: String) : UpdateUiState()
}

data class ParsedVersion(
    val major: Int,
    val minor: Int,
    val patch: Int,
    val preRelease: String? = null,
) : Comparable<ParsedVersion> {
    override fun compareTo(other: ParsedVersion): Int {
        if (major != other.major) return major.compareTo(other.major)
        if (minor != other.minor) return minor.compareTo(other.minor)
        if (patch != other.patch) return patch.compareTo(other.patch)

        val a = preRelease
        val b = other.preRelease
        if (a == b) return 0
        // Stable release is always newer than a prerelease of the same X.Y.Z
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
    private val semverRegex = Regex("^v?(\\d+)\\.(\\d+)\\.(\\d+)(?:-([0-9A-Za-z.-]+))?$")

    fun parse(raw: String): ParsedVersion? {
        val m = semverRegex.matchEntire(raw.trim()) ?: return null
        return ParsedVersion(
            major = m.groupValues[1].toInt(),
            minor = m.groupValues[2].toInt(),
            patch = m.groupValues[3].toInt(),
            preRelease = m.groupValues[4].takeIf { it.isNotBlank() },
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

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val _state = MutableStateFlow<UpdateUiState>(UpdateUiState.Idle)
    val state: StateFlow<UpdateUiState> = _state.asStateFlow()

    internal fun setState(newState: UpdateUiState) {
        _state.value = newState
    }

    fun reset() {
        _state.value = UpdateUiState.Idle
    }

    suspend fun checkForUpdates(currentVersion: String, abi: SoloistAbi) = withContext(Dispatchers.IO) {
        _state.value = UpdateUiState.Checking
        LogStore.info("Updater", "Buscando actualizaciones en GitHub (actual=v$currentVersion, abi=${abi.androidAbi})...")
        try {
            val req = Request.Builder()
                .url(RELEASES_API_URL)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "Spoticast-Android/$currentVersion")
                .build()

            httpClient.newCall(req).execute().use { response ->
                if (!response.isSuccessful) {
                    val msg = "GitHub respondió HTTP ${response.code} al buscar actualizaciones."
                    LogStore.warn("Updater", msg)
                    _state.value = UpdateUiState.Error(msg)
                    return@withContext
                }
                val body = response.body?.string().orEmpty()
                val releases = json.decodeFromString<List<GitHubRelease>>(body)
                    .filter { !it.draft }

                val latestWithApk = releases.firstOrNull { release ->
                    VersionComparator.selectApkAsset(release.assets, abi) != null
                }

                if (latestWithApk == null) {
                    _state.value = UpdateUiState.UpToDate(currentVersion, null)
                    LogStore.info("Updater", "No hay releases publicados con APKs todavía.")
                    return@withContext
                }

                val asset = VersionComparator.selectApkAsset(latestWithApk.assets, abi)!!
                if (VersionComparator.isNewer(latestWithApk.tagName, currentVersion)) {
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

                httpClient.newCall(req).execute().use { response ->
                    if (!response.isSuccessful) {
                        throw IllegalStateException("HTTP ${response.code} al descargar ${available.assetName}")
                    }
                    val body = response.body ?: throw IllegalStateException("Respuesta vacía al descargar APK")
                    val total = if (body.contentLength() > 0L) body.contentLength() else available.assetSizeBytes

                    body.byteStream().use { input ->
                        FileOutputStream(apkFile).use { output ->
                            val buf = ByteArray(64 * 1024)
                            var copied = 0L
                            while (true) {
                                val read = input.read(buf)
                                if (read <= 0) break
                                output.write(buf, 0, read)
                                copied += read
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

                // Stop Soloist cleanly before committing so native libs are released promptly
                _state.value = UpdateUiState.Installing("Deteniendo Soloist y preparando instalador...")
                LogStore.info("Updater", "APK descargado (${apkFile.length()} bytes). Deteniendo Soloist...")
                runCatching { SoloistService.stop(appCtx) }
                delay(450L)

                commitPackageInstallerSession(appCtx, apkFile)
                _state.value = UpdateUiState.Installing("Confirma la actualización en el diálogo del sistema")
            } catch (e: Exception) {
                apkFile.delete()
                val msg = "No se pudo actualizar: ${e.message ?: "error desconocido"}"
                LogStore.error("Updater", msg)
                _state.value = UpdateUiState.Error(msg)
            }
        }

    private fun commitPackageInstallerSession(context: Context, apkFile: File) {
        val pi = context.packageManager.packageInstaller
        runCatching {
            pi.mySessions.forEach { stale ->
                runCatching { pi.abandonSession(stale.sessionId) }
            }
        }
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(apkFile.length())
        }
        val sessionId = pi.createSession(params)
        try {
            pi.openSession(sessionId).use { session ->
                session.openWrite(CACHED_APK_NAME, 0, apkFile.length()).use { out ->
                    apkFile.inputStream().use { input -> input.copyTo(out, bufferSize = 64 * 1024) }
                    session.fsync(out)
                }
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
                val pending = PendingIntent.getBroadcast(
                    context,
                    sessionId,
                    Intent(context, UpdateInstallReceiver::class.java),
                    flags,
                )
                session.commit(pending.intentSender)
            }
        } catch (t: Throwable) {
            runCatching { pi.abandonSession(sessionId) }
            throw t
        }
    }

    internal fun clearCachedApk(context: Context) {
        File(context.cacheDir, CACHED_APK_NAME).delete()
    }
}

class UpdateInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val rawMsg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()

        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirmIntent: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                if (confirmIntent != null) {
                    confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    AppUpdater.setState(
                        UpdateUiState.Installing(
                            status = "Confirma la actualización en el diálogo del sistema",
                            confirmIntent = confirmIntent,
                        ),
                    )
                    runCatching { context.startActivity(confirmIntent) }
                }
            }

            PackageInstaller.STATUS_SUCCESS -> {
                AppUpdater.clearCachedApk(context)
                LogStore.info("Updater", "Actualización completada con éxito.")
                AppUpdater.reset()
            }

            else -> {
                AppUpdater.clearCachedApk(context)
                val friendly = when (status) {
                    PackageInstaller.STATUS_FAILURE_CONFLICT ->
                        "Conflicto de firma con la versión instalada. Si venías de un build debug antiguo, desinstala una única vez e instala este release."
                    PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                        "El APK no es compatible con este dispositivo."
                    PackageInstaller.STATUS_FAILURE_STORAGE ->
                        "Espacio insuficiente para instalar la actualización."
                    PackageInstaller.STATUS_FAILURE_ABORTED ->
                        "Actualización cancelada."
                    else ->
                        "Error del instalador (código $status)."
                }
                val detail = if (rawMsg.isNotBlank()) "$friendly ($rawMsg)" else friendly
                LogStore.error("Updater", detail)
                AppUpdater.setState(UpdateUiState.Error(detail))
            }
        }
    }
}
