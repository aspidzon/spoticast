package dev.spoticast.app.runtime

import android.content.Context
import android.net.Uri
import android.system.Os
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

sealed class DownloadResult {
    data class Success(
        val version: String?,
        val abi: SoloistAbi,
        val remoteFingerprint: String? = null,
    ) : DownloadResult()
    data class Error(val message: String) : DownloadResult()
}

sealed class SoloistInspectResult {
    data class AlreadyInstalled(
        val version: String?,
        val abi: SoloistAbi,
        val fingerprint: String?,
    ) : SoloistInspectResult()
    data class NeedsReinstall(val reason: String) : SoloistInspectResult()
    data object NotInstalled : SoloistInspectResult()
}

class SoloistDownloader(
    private val context: Context,
    private val runtimeManager: RuntimeManager,
    baseHttpClient: OkHttpClient,
) {
    private val httpClient = baseHttpClient.newBuilder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .build()

    private val headClient = baseHttpClient.newBuilder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .build()

    private fun computeRemoteFingerprint(response: Response): String? {
        val etag = response.header("ETag")?.trim()?.takeIf { it.isNotBlank() }
        if (etag != null) return etag
        val lastMod = response.header("Last-Modified")?.trim().orEmpty()
        val len = response.header("Content-Length")?.trim().orEmpty()
        return if (lastMod.isNotBlank() || len.isNotBlank()) "$lastMod|$len" else null
    }

    private fun fetchRemoteFingerprint(url: String): String? {
        return runCatching {
            val req = Request.Builder()
                .url(url)
                .head()
                .header("User-Agent", "Spoticast-Android/1.0")
                .build()
            headClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) computeRemoteFingerprint(resp) else null
            }
        }.getOrNull()
    }

    suspend fun inspectExisting(savedFingerprint: String?): SoloistInspectResult = withContext(Dispatchers.IO) {
        val abi = runtimeManager.detectedAbi
        val soloistDir = runtimeManager.soloistDir
        val soloistFiles = soloistDir.listFiles()
            ?.filter { it.isFile && it.name.startsWith("soloist") }
            .orEmpty()
        val staleTars = context.cacheDir.listFiles()
            ?.filter { it.isFile && it.name.startsWith("soloist_download") && it.name.endsWith(".tar.gz") }
            .orEmpty()

        val installedValid = runtimeManager.isSoloistInstalled() &&
            runCatching { validateElfArchitecture(runtimeManager.soloistBinary, abi); true }
                .getOrDefault(false)

        if (soloistFiles.size > 1) {
            LogStore.warn("Downloader", "Múltiples archivos de Soloist detectados (${soloistFiles.size}); limpiando...")
            soloistFiles.forEach { runCatching { it.delete() } }
            staleTars.forEach { runCatching { it.delete() } }
            return@withContext SoloistInspectResult.NeedsReinstall("duplicate")
        }

        if (!installedValid && (staleTars.isNotEmpty() || soloistFiles.isNotEmpty())) {
            LogStore.warn("Downloader", "Descarga previa sin instalar detectada; limpiando para reinstalar...")
            staleTars.forEach { runCatching { it.delete() } }
            soloistFiles.forEach { runCatching { it.delete() } }
            return@withContext SoloistInspectResult.NeedsReinstall("stale_download")
        }

        if (installedValid) {
            staleTars.forEach { runCatching { it.delete() } }
            val remoteFp = fetchRemoteFingerprint(abi.downloadUrl)
            val version = runtimeManager.readSoloistVersion()
            if (savedFingerprint != null && remoteFp != null && savedFingerprint != remoteFp) {
                LogStore.info("Downloader", "Nueva build oficial disponible; limpiando para actualizar...")
                soloistFiles.forEach { runCatching { it.delete() } }
                return@withContext SoloistInspectResult.NeedsReinstall("outdated")
            }
            LogStore.info("Downloader", "Soloist válido ya instalado: ${version ?: abi.soloistLabel}")
            return@withContext SoloistInspectResult.AlreadyInstalled(
                version = version,
                abi = abi,
                fingerprint = remoteFp ?: savedFingerprint,
            )
        }

        SoloistInspectResult.NotInstalled
    }

    suspend fun downloadOfficial(
        onProgress: (fraction: Float, status: String) -> Unit,
    ): DownloadResult = withContext(Dispatchers.IO) {
        val abi = runtimeManager.detectedAbi
        val url = abi.downloadUrl
        LogStore.info("Downloader", "Descargando Soloist oficial para ${abi.soloistLabel}: $url")
        onProgress(0f, "Conectando con Spotify CDN...")

        try {
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", "Spoticast-Android/1.0")
                .build()

            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext DownloadResult.Error("Error HTTP ${response.code} al descargar Soloist.")
                }
                val body = response.body
                    ?: return@withContext DownloadResult.Error("Respuesta vacía del servidor de Spotify.")

                val totalBytes = body.contentLength()
                val remoteFingerprint = computeRemoteFingerprint(response)
                val tmpTar = File(context.cacheDir, "soloist_download.tar.gz")
                try {
                    body.byteStream().use { input ->
                        FileOutputStream(tmpTar).use { output ->
                            val buf = ByteArray(32 * 1024)
                            var copied = 0L
                            var lastReportMs = 0L
                            while (true) {
                                val read = input.read(buf)
                                if (read <= 0) break
                                output.write(buf, 0, read)
                                copied += read
                                val now = System.currentTimeMillis()
                                if (now - lastReportMs >= 100L || (totalBytes > 0L && copied >= totalBytes)) {
                                    lastReportMs = now
                                    if (totalBytes > 0L) {
                                        val frac = (copied.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                                        val mb = copied / (1024f * 1024f)
                                        val totalMb = totalBytes / (1024f * 1024f)
                                        onProgress(
                                            frac * 0.85f,
                                            "Descargando %.1f / %.1f MB...".format(mb, totalMb),
                                        )
                                    } else {
                                        val mb = copied / (1024f * 1024f)
                                        onProgress(0.4f, "Descargando %.1f MB...".format(mb))
                                    }
                                }
                            }
                        }
                    }

                    onProgress(0.88f, "Extrayendo y verificando binario...")
                    tmpTar.inputStream().use { tarIn ->
                        installFromTarGzStream(tarIn, abi)
                    }
                } finally {
                    tmpTar.delete()
                }

                onProgress(0.96f, "Comprobando versión instalada...")
                val version = runtimeManager.readSoloistVersion()
                onProgress(1f, "Soloist listo (${version ?: abi.soloistLabel})")
                LogStore.info("Downloader", "Soloist instalado correctamente: ${version ?: "desconocida"}")
                return@withContext DownloadResult.Success(version, abi, remoteFingerprint)
            }
        } catch (e: Exception) {
            LogStore.error("Downloader", "Error instalando Soloist: ${e.message}")
            DownloadResult.Error(e.message ?: "Error desconocido al descargar Soloist.")
        }
    }

    suspend fun importFromUri(
        uri: Uri,
        onProgress: (fraction: Float, status: String) -> Unit,
    ): DownloadResult = withContext(Dispatchers.IO) {
        val abi = runtimeManager.detectedAbi
        LogStore.info("Downloader", "Importando archivo manual: $uri")
        onProgress(0.15f, "Leyendo archivo .tar.gz seleccionado...")

        try {
            val stream = context.contentResolver.openInputStream(uri)
                ?: return@withContext DownloadResult.Error("No se pudo abrir el archivo seleccionado.")
            stream.use { tarIn ->
                onProgress(0.55f, "Extrayendo y validando arquitectura (${abi.soloistLabel})...")
                installFromTarGzStream(tarIn, abi)
            }
            onProgress(0.92f, "Comprobando versión instalada...")
            val version = runtimeManager.readSoloistVersion()
            onProgress(1f, "Soloist importado (${version ?: abi.soloistLabel})")
            DownloadResult.Success(version, abi)
        } catch (e: Exception) {
            LogStore.error("Downloader", "Error importando archivo: ${e.message}")
            DownloadResult.Error(e.message ?: "El archivo no es un paquete válido de Spotify Soloist.")
        }
    }

    private fun installFromTarGzStream(rawStream: InputStream, expectedAbi: SoloistAbi) {
        val soloistDir = runtimeManager.soloistDir.apply { mkdirs() }
        val tmpBinary = File(soloistDir, "soloist.tmp")
        var found = false

        try {
            GZIPInputStream(BufferedInputStream(rawStream, 32 * 1024)).use { gz ->
                TarArchiveInputStream(gz).use { tar ->
                    while (true) {
                        val entry = tar.nextEntry ?: break
                        if (entry.isDirectory) continue
                        val baseName = File(entry.name).name
                        if (baseName == "soloist") {
                            FileOutputStream(tmpBinary).use { out ->
                                tar.copyTo(out, bufferSize = 32 * 1024)
                            }
                            found = true
                            break
                        }
                    }
                }
            }

            if (!found || tmpBinary.length() < 100_000L) {
                throw IllegalArgumentException("No se encontró el ejecutable 'soloist' dentro del .tar.gz.")
            }

            validateElfArchitecture(tmpBinary, expectedAbi)
            Os.chmod(tmpBinary.absolutePath, 493 /* 0755 */)

            val dest = runtimeManager.soloistBinary
            // Clean any duplicate/stale soloist files before installing the fresh binary
            soloistDir.listFiles()
                ?.filter { it.isFile && it.name.startsWith("soloist") && it.absolutePath != tmpBinary.absolutePath }
                ?.forEach { runCatching { it.delete() } }

            if (!tmpBinary.renameTo(dest)) {
                tmpBinary.copyTo(dest, overwrite = true)
                tmpBinary.delete()
                Os.chmod(dest.absolutePath, 493 /* 0755 */)
            }
        } catch (e: Throwable) {
            tmpBinary.delete()
            throw e
        }
    }

    private fun validateElfArchitecture(file: File, expectedAbi: SoloistAbi) {
        val hdr = ByteArray(20)
        file.inputStream().use { fis ->
            val n = fis.read(hdr)
            if (n < 20) throw IllegalArgumentException("El binario extraído está truncado.")
        }
        val isElf = hdr[0] == 0x7F.toByte() &&
            hdr[1] == 'E'.code.toByte() &&
            hdr[2] == 'L'.code.toByte() &&
            hdr[3] == 'F'.code.toByte()
        if (!isElf) {
            throw IllegalArgumentException("El archivo 'soloist' no es un binario ELF de Linux válido.")
        }
        val eiClass = hdr[4].toInt() and 0xFF
        val eMachine = (hdr[18].toInt() and 0xFF) or ((hdr[19].toInt() and 0xFF) shl 8)
        if (eiClass != expectedAbi.elfClass || eMachine != expectedAbi.elfMachine) {
            val found = when (eMachine) {
                183 -> "ARM64 (aarch64)"
                40 -> "ARMv7 (arm32)"
                62 -> "x86_64"
                else -> "arquitectura desconocida ($eMachine)"
            }
            throw IllegalArgumentException(
                "Arquitectura incompatible: el archivo es para $found, pero este dispositivo usa ${expectedAbi.soloistLabel}."
            )
        }
    }
}
