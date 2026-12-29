package dev.spoticast.app.ui.onboarding

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import dev.spoticast.app.SpoticastApp
import dev.spoticast.app.runtime.DownloadResult
import dev.spoticast.app.ui.theme.SpotifyGreen
import dev.spoticast.app.ui.theme.SurfaceCard
import dev.spoticast.app.ui.theme.TextSecondary
import dev.spoticast.app.ui.theme.VoidBlack
import kotlinx.coroutines.launch

@Composable
fun OnboardingScreen(
    app: SpoticastApp,
    onCompleted: () -> Unit,
) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val scope = rememberCoroutineScope()

    var step by remember { mutableIntStateOf(0) }
    var termsAccepted by remember { mutableStateOf(app.preferences.settings.value.termsAccepted) }
    var apiKey by remember { mutableStateOf(app.preferences.getApiKey().orEmpty()) }
    var showApiKey by remember { mutableStateOf(false) }
    var deviceName by remember { mutableStateOf(app.preferences.settings.value.deviceName) }

    var isDownloading by remember { mutableStateOf(false) }
    var downloadProgress by remember { mutableFloatStateOf(0f) }
    var downloadStatus by remember { mutableStateOf("") }
    var downloadError by remember { mutableStateOf<String?>(null) }
    var binaryInstalled by remember { mutableStateOf(app.runtimeManager.isSoloistInstalled()) }
    var installedVersion by remember { mutableStateOf(app.preferences.settings.value.installedSoloistVersion) }

    var ignoringBattery by remember { mutableStateOf(isIgnoringBatteryOptimizations(context)) }
    var notifGranted by remember { mutableStateOf(Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) }

    val abi = remember { app.runtimeManager.detectedAbi }

    val tarPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                isDownloading = true
                downloadError = null
                when (val result = app.downloader.importFromUri(uri) { frac, msg ->
                    downloadProgress = frac
                    downloadStatus = msg
                }) {
                    is DownloadResult.Success -> {
                        binaryInstalled = true
                        installedVersion = result.version
                        app.preferences.setInstalledSoloistInfo(result.version, result.abi.androidAbi)
                    }
                    is DownloadResult.Error -> downloadError = result.message
                }
                isDownloading = false
            }
        }
    }

    val notifPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted -> notifGranted = granted }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF0E1D15), VoidBlack, VoidBlack),
                ),
            ),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 560.dp)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column {
                // Header & stepper dots
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "SPOTICAST",
                        style = MaterialTheme.typography.labelMedium,
                        color = SpotifyGreen,
                    )
                    Text(
                        text = "Paso ${step + 1} de 4",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary,
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    repeat(4) { idx ->
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(4.dp)
                                .clip(CircleShape)
                                .background(if (idx <= step) SpotifyGreen else Color.White.copy(alpha = 0.14f)),
                        )
                    }
                }
                Spacer(Modifier.height(28.dp))

                AnimatedContent(targetState = step, label = "onboarding-step") { currentStep ->
                    when (currentStep) {
                        0 -> StepApiKey(
                            termsAccepted = termsAccepted,
                            onTermsChanged = { termsAccepted = it },
                            apiKey = apiKey,
                            onApiKeyChanged = { apiKey = it },
                            showApiKey = showApiKey,
                            onToggleShowKey = { showApiKey = !showApiKey },
                            onOpenDocs = {
                                uriHandler.openUri("https://developer.spotify.com/documentation/soloist/tutorials/getting-started")
                            },
                        )

                        1 -> StepDeviceName(
                            deviceName = deviceName,
                            onDeviceNameChanged = { deviceName = it },
                        )

                        2 -> StepDownloadBinary(
                            abiLabel = abi.soloistLabel,
                            androidAbi = abi.androidAbi,
                            isDownloading = isDownloading,
                            progress = downloadProgress,
                            status = downloadStatus,
                            error = downloadError,
                            binaryInstalled = binaryInstalled,
                            installedVersion = installedVersion,
                            onDownloadOfficial = {
                                scope.launch {
                                    isDownloading = true
                                    downloadError = null
                                    when (val result = app.downloader.downloadOfficial { frac, msg ->
                                        downloadProgress = frac
                                        downloadStatus = msg
                                    }) {
                                        is DownloadResult.Success -> {
                                            binaryInstalled = true
                                            installedVersion = result.version
                                            app.preferences.setInstalledSoloistInfo(result.version, result.abi.androidAbi)
                                        }
                                        is DownloadResult.Error -> downloadError = result.message
                                    }
                                    isDownloading = false
                                }
                            },
                            onPickManualTar = {
                                tarPickerLauncher.launch(
                                    arrayOf("application/gzip", "application/x-gzip", "application/x-tar", "*/*"),
                                )
                            },
                        )

                        3 -> StepAlwaysOn(
                            ignoringBattery = ignoringBattery,
                            onRequestBattery = {
                                runCatching {
                                    val intent = Intent(
                                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                        Uri.parse("package:${context.packageName}"),
                                    )
                                    context.startActivity(intent)
                                }
                                ignoringBattery = isIgnoringBatteryOptimizations(context)
                            },
                            onRefreshBattery = {
                                ignoringBattery = isIgnoringBatteryOptimizations(context)
                            },
                            notifGranted = notifGranted,
                            onRequestNotif = {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                }
                            },
                        )
                    }
                }
            }

            // Bottom navigation buttons
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 24.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (step > 0) {
                    TextButton(onClick = { if (!isDownloading) step-- }) {
                        Text("Atrás", color = TextSecondary)
                    }
                } else {
                    Spacer(Modifier.width(1.dp))
                }

                val canProceed = when (step) {
                    0 -> termsAccepted && apiKey.trim().length >= 8
                    1 -> deviceName.trim().isNotEmpty()
                    2 -> binaryInstalled && !isDownloading
                    else -> true
                }

                Button(
                    enabled = canProceed,
                    onClick = {
                        when (step) {
                            0 -> {
                                app.preferences.setTermsAccepted(true)
                                app.preferences.saveApiKey(apiKey)
                                step = 1
                            }
                            1 -> {
                                app.preferences.setDeviceName(deviceName)
                                step = 2
                            }
                            2 -> step = 3
                            3 -> {
                                app.preferences.setOnboardingCompleted(true)
                                onCompleted()
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = SpotifyGreen),
                    shape = RoundedCornerShape(50),
                ) {
                    Text(
                        text = if (step == 3) "Iniciar Spoticast" else "Continuar",
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun StepApiKey(
    termsAccepted: Boolean,
    onTermsChanged: (Boolean) -> Unit,
    apiKey: String,
    onApiKeyChanged: (String) -> Unit,
    showApiKey: Boolean,
    onToggleShowKey: () -> Unit,
    onOpenDocs: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Icon(
            imageVector = Icons.Rounded.Key,
            contentDescription = null,
            tint = SpotifyGreen,
            modifier = Modifier.size(40.dp),
        )
        Text("Convierte este equipo en receptor Spotify Connect", style = MaterialTheme.typography.headlineLarge)
        Text(
            "Spoticast ejecuta el binario oficial de Spotify Soloist sin root ni Termux. " +
                "Por razones legales no incluimos el binario ni claves API: todo se guarda cifrado en tu dispositivo.",
            style = MaterialTheme.typography.bodyLarge,
            color = TextSecondary,
        )

        OutlinedButton(onClick = onOpenDocs, shape = RoundedCornerShape(12.dp)) {
            Icon(Icons.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Obtener API key (spak_...) en Spotify for Developers")
        }

        OutlinedTextField(
            value = apiKey,
            onValueChange = onApiKeyChanged,
            label = { Text("API Key de Spotify Soloist (spak_...)") },
            placeholder = { Text("spak_...") },
            singleLine = true,
            visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                IconButton(onClick = onToggleShowKey) {
                    Icon(
                        if (showApiKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                        contentDescription = "Mostrar/ocultar clave",
                    )
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )

        Surface(
            color = SurfaceCard,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = termsAccepted, onCheckedChange = onTermsChanged)
                Spacer(Modifier.width(4.dp))
                Text(
                    "Acepto los términos de uso de Spotify Soloist y entiendo que usaré mi propia cuenta y API key.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

@Composable
private fun StepDeviceName(
    deviceName: String,
    onDeviceNameChanged: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Icon(
            imageVector = Icons.Rounded.Speaker,
            contentDescription = null,
            tint = SpotifyGreen,
            modifier = Modifier.size(40.dp),
        )
        Text("Nombre del receptor", style = MaterialTheme.typography.headlineLarge)
        Text(
            "Este es el nombre que aparecerá en Spotify Connect en tu teléfono, PC o tablet.",
            style = MaterialTheme.typography.bodyLarge,
            color = TextSecondary,
        )
        OutlinedTextField(
            value = deviceName,
            onValueChange = onDeviceNameChanged,
            label = { Text("Nombre en Spotify Connect") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Surface(
            color = SurfaceCard,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, SpotifyGreen.copy(alpha = 0.35f), RoundedCornerShape(16.dp)),
        ) {
            Row(
                modifier = Modifier.padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(Icons.Rounded.Speaker, contentDescription = null, tint = SpotifyGreen)
                Column {
                    Text(deviceName.ifBlank { "Mi Spoticast" }, style = MaterialTheme.typography.titleLarge)
                    Text("Spotify Connect · Vista previa", style = MaterialTheme.typography.bodyMedium, color = SpotifyGreen)
                }
            }
        }
    }
}

@Composable
private fun StepDownloadBinary(
    abiLabel: String,
    androidAbi: String,
    isDownloading: Boolean,
    progress: Float,
    status: String,
    error: String?,
    binaryInstalled: Boolean,
    installedVersion: String?,
    onDownloadOfficial: () -> Unit,
    onPickManualTar: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Icon(
            imageVector = Icons.Rounded.CloudDownload,
            contentDescription = null,
            tint = SpotifyGreen,
            modifier = Modifier.size(40.dp),
        )
        Text("Descargar Spotify Soloist", style = MaterialTheme.typography.headlineLarge)
        Text(
            "Se descargará directamente desde el CDN oficial de Spotify para la arquitectura detectada en este dispositivo ($abiLabel · $androidAbi).",
            style = MaterialTheme.typography.bodyLarge,
            color = TextSecondary,
        )

        if (binaryInstalled) {
            Surface(
                color = SpotifyGreen.copy(alpha = 0.14f),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = SpotifyGreen)
                    Column {
                        Text("Binario oficial listo", fontWeight = FontWeight.SemiBold)
                        Text(
                            installedVersion ?: abiLabel,
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextSecondary,
                        )
                    }
                }
            }
        }

        if (isDownloading) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp)
                        .clip(CircleShape),
                    color = SpotifyGreen,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = SpotifyGreen)
                    Text(status, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
                }
            }
        }

        if (error != null) {
            Surface(
                color = MaterialTheme.colorScheme.error.copy(alpha = 0.16f),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = error,
                    color = Color(0xFFFFB4AB),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }

        Button(
            enabled = !isDownloading,
            onClick = onDownloadOfficial,
            colors = ButtonDefaults.buttonColors(containerColor = SpotifyGreen),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Rounded.CloudDownload, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(if (binaryInstalled) "Volver a descargar última versión" else "Descargar Soloist oficial ($abiLabel)")
        }

        OutlinedButton(
            enabled = !isDownloading,
            onClick = onPickManualTar,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Rounded.FolderOpen, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Seleccionar .tar.gz descargado manualmente")
        }

        Text(
            "Nota: los builds de Spotify Soloist expiran cada 90 días. Spoticast te avisará automáticamente para actualizarlo con un toque sin perder tu configuración.",
            style = MaterialTheme.typography.bodyMedium,
            color = TextSecondary,
        )
    }
}

@Composable
private fun StepAlwaysOn(
    ignoringBattery: Boolean,
    onRequestBattery: () -> Unit,
    onRefreshBattery: () -> Unit,
    notifGranted: Boolean,
    onRequestNotif: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Icon(
            imageVector = Icons.Rounded.BatteryChargingFull,
            contentDescription = null,
            tint = SpotifyGreen,
            modifier = Modifier.size(40.dp),
        )
        Text("Activo 24/7 incluso con pantalla apagada", style = MaterialTheme.typography.headlineLarge)
        Text(
            "Para que Android no cierre el receptor cuando apagues la pantalla o entre en modo Doze, desactiva la optimización de batería para Spoticast.",
            style = MaterialTheme.typography.bodyLarge,
            color = TextSecondary,
        )

        Surface(
            color = SurfaceCard,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(
                        if (ignoringBattery) Icons.Rounded.CheckCircle else Icons.Rounded.BatteryChargingFull,
                        contentDescription = null,
                        tint = if (ignoringBattery) SpotifyGreen else TextSecondary,
                    )
                    Text(
                        if (ignoringBattery) "Sin restricciones de batería" else "Optimización de batería activa",
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = onRequestBattery,
                        colors = ButtonDefaults.buttonColors(containerColor = SpotifyGreen),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Text(if (ignoringBattery) "Revisar permiso" else "Permitir ejecución 24/7")
                    }
                    TextButton(onClick = onRefreshBattery) {
                        Text("Verificar")
                    }
                }
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Surface(
                color = SurfaceCard,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(
                            if (notifGranted) Icons.Rounded.CheckCircle else Icons.Rounded.NotificationsActive,
                            contentDescription = null,
                            tint = if (notifGranted) SpotifyGreen else TextSecondary,
                        )
                        Text("Notificación de reproducción", fontWeight = FontWeight.SemiBold)
                    }
                    if (!notifGranted) {
                        TextButton(onClick = onRequestNotif) { Text("Permitir") }
                    }
                }
            }
        }
    }
}

private fun isIgnoringBatteryOptimizations(context: Context): Boolean {
    val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    return pm.isIgnoringBatteryOptimizations(context.packageName)
}
