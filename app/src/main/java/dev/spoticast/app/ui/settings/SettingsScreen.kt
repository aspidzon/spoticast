package dev.spoticast.app.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.spoticast.app.BuildConfig
import dev.spoticast.app.SpoticastApp
import dev.spoticast.app.data.AppSettings
import dev.spoticast.app.runtime.DownloadResult
import dev.spoticast.app.runtime.LogStore
import dev.spoticast.app.service.ServiceSnapshot
import dev.spoticast.app.service.ServiceStatus
import dev.spoticast.app.service.SoloistService
import dev.spoticast.app.ui.theme.DangerRed
import dev.spoticast.app.ui.theme.SpotifyGreen
import dev.spoticast.app.ui.theme.SurfaceCard
import dev.spoticast.app.ui.theme.TextPrimary
import dev.spoticast.app.ui.theme.TextSecondary
import dev.spoticast.app.ui.theme.VoidBlack
import dev.spoticast.app.ui.theme.WarningAmber
import dev.spoticast.app.updater.AppUpdater
import dev.spoticast.app.updater.UpdateUiState
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    app: SpoticastApp,
    settings: AppSettings,
    serviceSnapshot: ServiceSnapshot,
    autoTriggerBinaryUpdate: Boolean,
    onConsumeAutoTrigger: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val logLines by LogStore.lines.collectAsState()
    val updateState by AppUpdater.state.collectAsState()

    var deviceNameDraft by remember(settings.deviceName) { mutableStateOf(settings.deviceName) }
    var showApiKeyDialog by remember { mutableStateOf(false) }
    var apiKeyDraft by remember { mutableStateOf("") }

    var isUpdating by remember { mutableStateOf(false) }
    var updateProgress by remember { mutableFloatStateOf(0f) }
    var updateStatus by remember { mutableStateOf<String?>(null) }
    var updateError by remember { mutableStateOf<String?>(null) }

    val startOfficialUpdate: () -> Unit = {
        if (!isUpdating) {
            scope.launch {
                isUpdating = true
                updateError = null
                updateStatus = "Deteniendo Soloist antes de actualizar..."
                SoloistService.stop(context)
                when (val result = app.downloader.downloadOfficial { frac, msg ->
                    updateProgress = frac
                    updateStatus = msg
                }) {
                    is DownloadResult.Success -> {
                        app.preferences.setInstalledSoloistInfo(result.version, result.abi.androidAbi)
                        updateStatus = "Actualizado (${result.version ?: result.abi.soloistLabel}). Reiniciando servicio..."
                        SoloistService.start(context)
                    }
                    is DownloadResult.Error -> {
                        updateError = result.message
                        updateStatus = null
                    }
                }
                isUpdating = false
            }
        }
    }

    LaunchedEffect(autoTriggerBinaryUpdate) {
        if (autoTriggerBinaryUpdate) {
            onConsumeAutoTrigger()
            startOfficialUpdate()
        }
    }

    val tarPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null && !isUpdating) {
            scope.launch {
                isUpdating = true
                updateError = null
                SoloistService.stop(context)
                when (val result = app.downloader.importFromUri(uri) { frac, msg ->
                    updateProgress = frac
                    updateStatus = msg
                }) {
                    is DownloadResult.Success -> {
                        app.preferences.setInstalledSoloistInfo(result.version, result.abi.androidAbi)
                        updateStatus = "Importado (${result.version ?: result.abi.soloistLabel}). Reiniciando..."
                        SoloistService.start(context)
                    }
                    is DownloadResult.Error -> {
                        updateError = result.message
                        updateStatus = null
                    }
                }
                isUpdating = false
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(VoidBlack),
    ) {
        // Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Volver", tint = TextPrimary)
            }
            Text("Ajustes y Diagnóstico", style = MaterialTheme.typography.headlineMedium, color = TextPrimary)
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Service Status Card
            SectionCard(title = "Estado del servicio") {
                val badgeColor = when (serviceSnapshot.status) {
                    ServiceStatus.RUNNING -> SpotifyGreen
                    ServiceStatus.STARTING, ServiceStatus.RESTARTING -> Color(0xFF5CE1E6)
                    ServiceStatus.EXPIRED -> WarningAmber
                    ServiceStatus.ERROR -> DangerRed
                    ServiceStatus.STOPPED -> TextSecondary
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(modifier = Modifier.size(10.dp).clip(CircleShape).background(badgeColor))
                    Text(serviceSnapshot.status.name, fontWeight = FontWeight.Bold, color = badgeColor)
                    serviceSnapshot.wsPort?.let { port ->
                        Text("· WS 127.0.0.1:$port", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
                    }
                }
                Text(serviceSnapshot.statusMessage, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
                Text(
                    "ABI: ${app.runtimeManager.detectedAbi.soloistLabel} · " +
                        "Soloist: ${settings.installedSoloistVersion ?: "sin versión leída"}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary,
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { SoloistService.start(context) },
                        colors = ButtonDefaults.buttonColors(containerColor = SpotifyGreen),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Iniciar")
                    }
                    OutlinedButton(
                        onClick = { SoloistService.restart(context) },
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Reiniciar")
                    }
                    OutlinedButton(
                        onClick = { SoloistService.stop(context) },
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Detener")
                    }
                }
            }

            // Receiver Config Card
            SectionCard(title = "Receptor Spotify Connect") {
                OutlinedTextField(
                    value = deviceNameDraft,
                    onValueChange = { deviceNameDraft = it },
                    label = { Text("Nombre del dispositivo (--device-name)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        enabled = deviceNameDraft.trim().isNotEmpty() && deviceNameDraft.trim() != settings.deviceName,
                        onClick = {
                            app.preferences.setDeviceName(deviceNameDraft)
                            SoloistService.restart(context)
                            Toast.makeText(context, "Nombre actualizado y servicio reiniciado", Toast.LENGTH_SHORT).show()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = SpotifyGreen),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Text("Guardar y reiniciar")
                    }
                    OutlinedButton(
                        onClick = {
                            apiKeyDraft = ""
                            showApiKeyDialog = true
                        },
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Icon(Icons.Rounded.Key, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Actualizar API key")
                    }
                }

                Spacer(Modifier.height(4.dp))
                Text(
                    "Normalización de volumen (--volume-normalization)",
                    style = MaterialTheme.typography.bodyLarge,
                    color = TextPrimary,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    listOf(
                        "auto" to "Auto",
                        "off" to "Off",
                        "quiet" to "Suave",
                        "normal" to "Normal",
                        "loud" to "Alto",
                    ).forEach { (mode, label) ->
                        FilterChip(
                            selected = settings.volumeNormalization == mode,
                            onClick = {
                                if (settings.volumeNormalization != mode) {
                                    app.preferences.setVolumeNormalization(mode)
                                    SoloistService.restart(context)
                                    Toast.makeText(
                                        context,
                                        "Normalización: $label (reiniciando servicio)",
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                }
                            },
                            label = { Text(label) },
                        )
                    }
                }

                Spacer(Modifier.height(4.dp))
                if (isUpdating) {
                    LinearProgressIndicator(
                        progress = { updateProgress },
                        color = SpotifyGreen,
                        modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
                    )
                }
                updateStatus?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = SpotifyGreen)
                }
                updateError?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = Color(0xFFFFB4AB))
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = !isUpdating,
                        onClick = startOfficialUpdate,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF28303D), contentColor = Color.White),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Actualizar binario de Soloist")
                    }
                    OutlinedButton(
                        enabled = !isUpdating,
                        onClick = {
                            tarPickerLauncher.launch(
                                arrayOf("application/gzip", "application/x-gzip", "application/x-tar", "*/*"),
                            )
                        },
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                }
            }

            // App Self-Update Card (GitHub Releases)
            SectionCard(title = "Actualizaciones de Spoticast") {
                Text(
                    "Versión instalada: v${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary,
                )

                when (val u = updateState) {
                    is UpdateUiState.Idle -> {
                        Button(
                            onClick = {
                                scope.launch {
                                    AppUpdater.checkForUpdates(
                                        currentVersion = BuildConfig.VERSION_NAME,
                                        abi = app.runtimeManager.detectedAbi,
                                    )
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = SpotifyGreen),
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Icon(Icons.Rounded.SystemUpdate, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Buscar actualizaciones")
                        }
                    }

                    is UpdateUiState.Checking -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = SpotifyGreen)
                            Text("Consultando GitHub Releases...", color = TextSecondary)
                        }
                    }

                    is UpdateUiState.UpToDate -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = SpotifyGreen)
                            Text(
                                if (u.latestTag != null) "Ya tienes la última versión (${u.latestTag})"
                                else "No hay versiones más nuevas publicadas",
                                color = SpotifyGreen,
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    AppUpdater.checkForUpdates(BuildConfig.VERSION_NAME, app.runtimeManager.detectedAbi)
                                }
                            },
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Text("Volver a buscar")
                        }
                    }

                    is UpdateUiState.Available -> {
                        val sizeMb = u.assetSizeBytes / (1024f * 1024f)
                        Surface(
                            color = SpotifyGreen.copy(alpha = 0.14f),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Nueva versión: ${u.tag}", fontWeight = FontWeight.Bold, color = TextPrimary)
                                Text(
                                    "${u.assetName} · %.1f MB".format(sizeMb),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = TextSecondary,
                                )
                                if (u.notes.isNotBlank()) {
                                    Text(
                                        u.notes.take(280),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = TextPrimary.copy(alpha = 0.85f),
                                    )
                                }
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    scope.launch { AppUpdater.downloadAndInstall(context, u) }
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = SpotifyGreen),
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                Icon(Icons.Rounded.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Descargar e instalar")
                            }
                            TextButton(onClick = { AppUpdater.reset() }) {
                                Text("Más tarde")
                            }
                        }
                    }

                    is UpdateUiState.NeedsInstallPermission -> {
                        Text(
                            "Permite a Spoticast instalar sus propias actualizaciones para continuar.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = WarningAmber,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    runCatching {
                                        context.startActivity(
                                            Intent(
                                                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                                Uri.parse("package:${context.packageName}"),
                                            ),
                                        )
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = WarningAmber, contentColor = Color.Black),
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                Text("Permitir")
                            }
                            OutlinedButton(
                                onClick = {
                                    scope.launch { AppUpdater.downloadAndInstall(context, u.available) }
                                },
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                Text("Ya lo habilité, instalar")
                            }
                        }
                    }

                    is UpdateUiState.Downloading -> {
                        LinearProgressIndicator(
                            progress = { u.fraction },
                            color = SpotifyGreen,
                            modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
                        )
                        Text(u.status, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
                    }

                    is UpdateUiState.Installing -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = SpotifyGreen)
                            Text(u.status, style = MaterialTheme.typography.bodyMedium, color = SpotifyGreen)
                        }
                    }

                    is UpdateUiState.Error -> {
                        Text(u.message, style = MaterialTheme.typography.bodyMedium, color = Color(0xFFFFB4AB))
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    AppUpdater.checkForUpdates(BuildConfig.VERSION_NAME, app.runtimeManager.detectedAbi)
                                }
                            },
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Text("Reintentar")
                        }
                    }
                }
            }

            // Behavior Toggles Card
            SectionCard(title = "Comportamiento y pantalla") {
                ToggleRow(
                    title = "Arrancar al iniciar el teléfono",
                    subtitle = "Inicia Soloist automáticamente al encender el equipo",
                    checked = settings.startOnBoot,
                    onCheckedChange = { app.preferences.setStartOnBoot(it) },
                )
                ToggleRow(
                    title = "Mantener pantalla encendida",
                    subtitle = "Déjalo apagado si quieres apagar la pantalla (la música sigue sonando 24/7)",
                    checked = settings.keepScreenOn,
                    onCheckedChange = { app.preferences.setKeepScreenOn(it) },
                )
                ToggleRow(
                    title = "Modo pantalla completa",
                    subtitle = "Oculta las barras del sistema para estética de reproductor dedicado",
                    checked = settings.fullscreenImmersive,
                    onCheckedChange = { app.preferences.setFullscreenImmersive(it) },
                )
                ToggleRow(
                    title = "Screensaver automático (reloj)",
                    subtitle = "Pasa al reloj minimalista tras inactividad sin música",
                    checked = settings.screensaverEnabled,
                    onCheckedChange = { app.preferences.setScreensaverEnabled(it) },
                )
                if (settings.screensaverEnabled) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(15 to "15s", 30 to "30s", 60 to "1m", 120 to "2m", 300 to "5m").forEach { (sec, label) ->
                            FilterChip(
                                selected = settings.screensaverTimeoutSec == sec,
                                onClick = { app.preferences.setScreensaverTimeoutSec(sec) },
                                label = { Text(label) },
                            )
                        }
                    }
                }
                ToggleRow(
                    title = "Fondo negro puro OLED",
                    subtitle = "Negro #000000 con desplazamiento anti-quemado en el reloj",
                    checked = settings.oledBlackScreensaver,
                    onCheckedChange = { app.preferences.setOledBlackScreensaver(it) },
                )
                ToggleRow(
                    title = "Logs detallados (--verbose)",
                    subtitle = "Actívalo solo para depurar; desactivado conserva horas de errores y eventos de audio",
                    checked = settings.verboseLogs,
                    onCheckedChange = {
                        app.preferences.setVerboseLogs(it)
                        Toast.makeText(context, "Reinicia el servicio para aplicar --verbose", Toast.LENGTH_SHORT).show()
                    },
                )
                OutlinedButton(
                    onClick = {
                        runCatching {
                            val intent = Intent(
                                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                Uri.parse("package:${context.packageName}"),
                            )
                            context.startActivity(intent)
                        }
                    },
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Icon(Icons.Rounded.BatteryChargingFull, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Revisar exención de batería")
                }
            }

            // Live Logs Console Card
            SectionCard(title = "Consola de logs en vivo (${logLines.size})") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("Spoticast Logs", LogStore.exportLastAsText(200)))
                            Toast.makeText(context, "Últimas 200 líneas copiadas", Toast.LENGTH_SHORT).show()
                        },
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Copiar últimos 200")
                    }
                    OutlinedButton(
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("Spoticast Logs", LogStore.exportAsText()))
                            Toast.makeText(context, "Todos los logs copiados", Toast.LENGTH_SHORT).show()
                        },
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Text("Todo")
                    }
                    OutlinedButton(
                        onClick = { LogStore.clear() },
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                }

                val listState = rememberLazyListState()
                LaunchedEffect(logLines.size) {
                    if (logLines.isNotEmpty()) {
                        listState.animateScrollToItem(logLines.lastIndex)
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 180.dp, max = 300.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF07080A))
                        .padding(10.dp),
                ) {
                    if (logLines.isEmpty()) {
                        Text("Sin eventos todavía...", color = TextSecondary, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                    } else {
                        LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            items(logLines) { line ->
                                val color = when {
                                    line.contains("[E/") -> Color(0xFFFF8A80)
                                    line.contains("[W/") -> Color(0xFFFFD180)
                                    else -> Color(0xFFB7C2D0)
                                }
                                Text(
                                    text = line,
                                    color = color,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    lineHeight = 15.sp,
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(24.dp))
        }
    }

    if (showApiKeyDialog) {
        AlertDialog(
            onDismissRequest = { showApiKeyDialog = false },
            title = { Text("Actualizar API Key") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Pega tu nueva clave spak_... de Spotify for Developers. Se guardará cifrada con EncryptedSharedPreferences.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary,
                    )
                    OutlinedTextField(
                        value = apiKeyDraft,
                        onValueChange = { apiKeyDraft = it },
                        placeholder = { Text("spak_...") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = apiKeyDraft.trim().length >= 8,
                    onClick = {
                        app.preferences.saveApiKey(apiKeyDraft)
                        showApiKeyDialog = false
                        SoloistService.restart(context)
                        Toast.makeText(context, "API key guardada y servicio reiniciado", Toast.LENGTH_SHORT).show()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = SpotifyGreen),
                ) {
                    Text("Guardar")
                }
            },
            dismissButton = {
                TextButton(onClick = { showApiKeyDialog = false }) { Text("Cancelar") }
            },
        )
    }
}

@Composable
private fun SectionCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Surface(
        color = SurfaceCard,
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge, color = TextPrimary)
            content()
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = TextPrimary)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(checkedTrackColor = SpotifyGreen),
        )
    }
}
