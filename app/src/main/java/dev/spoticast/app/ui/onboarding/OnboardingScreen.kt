package dev.spoticast.app.ui.onboarding

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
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
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.CastConnected
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.Tv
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import dev.spoticast.app.R
import dev.spoticast.app.SpoticastApp
import dev.spoticast.app.runtime.DownloadResult
import dev.spoticast.app.runtime.SoloistInspectResult
import dev.spoticast.app.service.SoloistService
import dev.spoticast.app.ui.components.SpotifyConnectGuideAnimation
import dev.spoticast.app.ui.components.performButtonClickHaptic
import dev.spoticast.app.ui.components.spoticastSafeArea
import dev.spoticast.app.ui.theme.SpotifyGreen
import dev.spoticast.app.ui.theme.SurfaceCard
import dev.spoticast.app.ui.theme.TextPrimary
import dev.spoticast.app.ui.theme.TextSecondary
import dev.spoticast.app.ui.theme.VoidBlack
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val SOLOIST_DOCS_URL =
    "https://developer.spotify.com/dashboard/soloist"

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
    var isCheckingExisting by remember { mutableStateOf(false) }
    var didAutoInspect by remember { mutableStateOf(false) }
    var downloadProgress by remember { mutableFloatStateOf(0f) }
    var downloadStatus by remember { mutableStateOf("") }
    var downloadError by remember { mutableStateOf<String?>(null) }
    var binaryInstalled by remember { mutableStateOf(app.runtimeManager.isSoloistInstalled()) }
    var installedVersion by remember { mutableStateOf(app.preferences.settings.value.installedSoloistVersion) }

    var ignoringBattery by remember { mutableStateOf(isIgnoringBatteryOptimizations(context)) }
    var notifGranted by remember {
        mutableStateOf(NotificationManagerCompat.from(context).areNotificationsEnabled())
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                ignoringBattery = isIgnoringBatteryOptimizations(context)
                notifGranted = NotificationManagerCompat.from(context).areNotificationsEnabled()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(step) {
        if (step == 2 && !didAutoInspect && !isDownloading) {
            didAutoInspect = true
            isCheckingExisting = true
            downloadError = null
            downloadStatus = context.getString(R.string.onboarding_dl_checking)
            when (val inspect = app.downloader.inspectExisting(app.preferences.settings.value.installedSoloistFingerprint)) {
                is SoloistInspectResult.AlreadyInstalled -> {
                    binaryInstalled = true
                    installedVersion = inspect.version
                    app.preferences.setInstalledSoloistInfo(
                        inspect.version,
                        inspect.abi.androidAbi,
                        inspect.fingerprint,
                    )
                    isCheckingExisting = false
                }
                is SoloistInspectResult.NeedsReinstall -> {
                    binaryInstalled = false
                    isCheckingExisting = false
                    isDownloading = true
                    downloadStatus = context.getString(R.string.onboarding_dl_cleaning)
                    when (val result = app.downloader.downloadOfficial { frac, msg ->
                        downloadProgress = frac
                        downloadStatus = msg
                    }) {
                        is DownloadResult.Success -> {
                            binaryInstalled = true
                            installedVersion = result.version
                            app.preferences.setInstalledSoloistInfo(
                                result.version,
                                result.abi.androidAbi,
                                result.remoteFingerprint,
                            )
                        }
                        is DownloadResult.Error -> downloadError = result.message
                    }
                    isDownloading = false
                }
                is SoloistInspectResult.NotInstalled -> {
                    binaryInstalled = false
                    isCheckingExisting = false
                }
            }
        }
    }

    val abi = remember { app.runtimeManager.detectedAbi }

    BackHandler(enabled = step > 0 && !isDownloading && !isCheckingExisting) {
        step--
    }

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

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF0E1D15), VoidBlack, VoidBlack),
                ),
            )
            .spoticastSafeArea(defaultHorizontal = 24.dp, defaultVertical = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 560.dp)
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column {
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
                        text = stringResource(R.string.onboarding_step_of, step + 1, 5),
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary,
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    repeat(5) { idx ->
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(5.dp)
                                .clip(CircleShape)
                                .background(if (idx <= step) SpotifyGreen else Color.White.copy(alpha = 0.14f)),
                        )
                    }
                }
                Spacer(Modifier.height(26.dp))

                AnimatedContent(targetState = step, label = "onboarding-step") { currentStep ->
                    when (currentStep) {
                        0 -> StepApiKey(
                            termsAccepted = termsAccepted,
                            onTermsChanged = { termsAccepted = it },
                            apiKey = apiKey,
                            onApiKeyChanged = { apiKey = it },
                            showApiKey = showApiKey,
                            onToggleShowKey = { showApiKey = !showApiKey },
                            onOpenDocs = { uriHandler.openUri(SOLOIST_DOCS_URL) },
                            onShareDocs = {
                                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_TEXT, SOLOIST_DOCS_URL)
                                }
                                context.startActivity(Intent.createChooser(sendIntent, null))
                            },
                            onCopyDocs = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("Spotify Soloist Docs", SOLOIST_DOCS_URL))
                                Toast.makeText(
                                    context,
                                    context.getString(R.string.onboarding_link_copied),
                                    Toast.LENGTH_SHORT,
                                ).show()
                            },
                        )

                        1 -> StepDeviceName(
                            deviceName = deviceName,
                            onDeviceNameChanged = { deviceName = it },
                        )

                        2 -> StepDownloadBinary(
                            abiLabel = abi.soloistLabel,
                            androidAbi = abi.androidAbi,
                            isCheckingExisting = isCheckingExisting,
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
                                            app.preferences.setInstalledSoloistInfo(
                                                result.version,
                                                result.abi.androidAbi,
                                                result.remoteFingerprint,
                                            )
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
                                if (!ignoringBattery) {
                                    runCatching {
                                        context.startActivity(
                                            Intent(
                                                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                                Uri.parse("package:${context.packageName}"),
                                            ),
                                        )
                                    }.onFailure {
                                        runCatching {
                                            context.startActivity(
                                                Intent(
                                                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                                    Uri.parse("package:${context.packageName}"),
                                                ),
                                            )
                                        }
                                    }
                                } else {
                                    runCatching {
                                        context.startActivity(
                                            Intent(
                                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                                Uri.parse("package:${context.packageName}"),
                                            ),
                                        )
                                    }
                                }
                            },
                            onRefreshBattery = {
                                val updated = isIgnoringBatteryOptimizations(context)
                                ignoringBattery = updated
                                Toast.makeText(
                                    context,
                                    context.getString(
                                        if (updated) R.string.onboarding_battery_toast_ok
                                        else R.string.onboarding_battery_toast_warn,
                                    ),
                                    Toast.LENGTH_SHORT,
                                ).show()
                            },
                            notifGranted = notifGranted,
                            onRequestNotif = {
                                val newlyCreated = SoloistService.ensureNotificationChannel(context)
                                if (newlyCreated && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    scope.launch {
                                        delay(500L)
                                        notifGranted = NotificationManagerCompat.from(context).areNotificationsEnabled()
                                    }
                                } else {
                                    runCatching {
                                        context.startActivity(
                                            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                                        )
                                    }.onFailure {
                                        runCatching {
                                            context.startActivity(
                                                Intent(
                                                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                                    Uri.parse("package:${context.packageName}"),
                                                ),
                                            )
                                        }
                                    }
                                }
                            },
                        )

                        4 -> StepConnectGuide(deviceName = deviceName)
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 24.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (step > 0) {
                    TextButton(
                        onClick = {
                            if (!isDownloading) {
                                performButtonClickHaptic(context)
                                step--
                            }
                        },
                    ) {
                        Text(stringResource(R.string.common_back), color = TextSecondary)
                    }
                } else {
                    Spacer(Modifier.width(1.dp))
                }

                val canProceed = when (step) {
                    0 -> termsAccepted && apiKey.trim().length >= 8
                    1 -> deviceName.trim().isNotEmpty()
                    2 -> binaryInstalled && !isDownloading && !isCheckingExisting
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
                            3 -> step = 4
                            4 -> {
                                app.preferences.setOnboardingCompleted(true)
                                onCompleted()
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = SpotifyGreen),
                    shape = CircleShape,
                ) {
                    Text(
                        text = stringResource(if (step == 4) R.string.onboarding_start else R.string.common_continue),
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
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
    onShareDocs: () -> Unit,
    onCopyDocs: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Icon(
            imageVector = Icons.Rounded.Key,
            contentDescription = null,
            tint = SpotifyGreen,
            modifier = Modifier.size(40.dp),
        )
        Text(
            stringResource(R.string.onboarding_key_title),
            style = MaterialTheme.typography.headlineLarge,
            color = TextPrimary,
        )
        Text(
            stringResource(R.string.onboarding_key_desc),
            style = MaterialTheme.typography.bodyLarge,
            color = TextSecondary,
        )

        OutlinedButton(
            onClick = onOpenDocs,
            shape = CircleShape,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.onboarding_open_docs))
        }

        Surface(
            color = SurfaceCard,
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    stringResource(R.string.onboarding_open_other_device),
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        onClick = onShareDocs,
                        shape = CircleShape,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.onboarding_share_link))
                    }
                    OutlinedButton(
                        onClick = onCopyDocs,
                        shape = CircleShape,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.onboarding_copy_link))
                    }
                }
            }
        }

        OutlinedTextField(
            value = apiKey,
            onValueChange = onApiKeyChanged,
            label = { Text(stringResource(R.string.onboarding_key_label)) },
            placeholder = { Text("spak_...") },
            singleLine = true,
            shape = RoundedCornerShape(18.dp),
            visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                IconButton(onClick = onToggleShowKey) {
                    Icon(
                        if (showApiKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                        contentDescription = stringResource(R.string.onboarding_key_toggle),
                    )
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )

        Surface(
            color = SurfaceCard,
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = termsAccepted, onCheckedChange = onTermsChanged)
                Spacer(Modifier.width(4.dp))
                Text(
                    stringResource(R.string.onboarding_terms),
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
        Text(
            stringResource(R.string.onboarding_name_title),
            style = MaterialTheme.typography.headlineLarge,
            color = TextPrimary,
        )
        Text(
            stringResource(R.string.onboarding_name_desc),
            style = MaterialTheme.typography.bodyLarge,
            color = TextSecondary,
        )
        OutlinedTextField(
            value = deviceName,
            onValueChange = onDeviceNameChanged,
            label = { Text(stringResource(R.string.onboarding_name_label)) },
            singleLine = true,
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth(),
        )
        // Faithful Spotify Connect sheet preview
        Surface(
            color = Color(0xFF141414),
            shape = RoundedCornerShape(26.dp),
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(26.dp)),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .size(width = 36.dp, height = 4.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.25f)),
                )
                Text(
                    text = "Connect",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                    color = TextPrimary,
                )

                // Active "This phone" card
                Surface(
                    color = Color(0xFF222222),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.guide_this_phone),
                                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                                color = TextPrimary,
                            )
                            Text(
                                text = stringResource(R.string.guide_connected),
                                style = MaterialTheme.typography.bodyMedium,
                                color = SpotifyGreen,
                            )
                        }
                        Icon(
                            Icons.Rounded.Smartphone,
                            contentDescription = null,
                            tint = SpotifyGreen,
                            modifier = Modifier.size(28.dp),
                        )
                    }
                }

                // Dimmed unavailable device row
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(
                        Icons.Rounded.Tv,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.30f),
                        modifier = Modifier.size(24.dp),
                    )
                    Column {
                        Text(
                            text = stringResource(R.string.guide_other_speaker),
                            style = MaterialTheme.typography.bodyLarge,
                            color = Color.White.copy(alpha = 0.42f),
                        )
                        Text(
                            text = stringResource(R.string.onboarding_preview_unavailable),
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White.copy(alpha = 0.30f),
                        )
                    }
                }

                // Highlighted preview of user's Spoticast receiver
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(SpotifyGreen.copy(alpha = 0.12f))
                        .border(1.dp, SpotifyGreen.copy(alpha = 0.40f), RoundedCornerShape(14.dp))
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(
                        Icons.Rounded.Speaker,
                        contentDescription = null,
                        tint = TextPrimary,
                        modifier = Modifier.size(24.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = deviceName.ifBlank { "Spoticast" },
                            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = TextPrimary,
                        )
                        Text(
                            text = stringResource(R.string.onboarding_name_preview),
                            style = MaterialTheme.typography.bodyMedium,
                            color = SpotifyGreen,
                        )
                    }
                    Icon(
                        Icons.Rounded.MoreHoriz,
                        contentDescription = null,
                        tint = TextSecondary,
                    )
                }
            }
        }
    }
}

@Composable
private fun StepDownloadBinary(
    abiLabel: String,
    androidAbi: String,
    isCheckingExisting: Boolean,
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
        Text(
            stringResource(R.string.onboarding_dl_title),
            style = MaterialTheme.typography.headlineLarge,
            color = TextPrimary,
        )
        Text(
            stringResource(R.string.onboarding_dl_desc, abiLabel, androidAbi),
            style = MaterialTheme.typography.bodyLarge,
            color = TextSecondary,
        )

        if (isCheckingExisting) {
            Surface(
                color = SurfaceCard,
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = SpotifyGreen)
                    Text(status.ifBlank { stringResource(R.string.onboarding_dl_checking) }, color = TextSecondary)
                }
            }
        }

        if (binaryInstalled && !isCheckingExisting) {
            Surface(
                color = SpotifyGreen.copy(alpha = 0.14f),
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = SpotifyGreen)
                    Column {
                        Text(
                            stringResource(R.string.onboarding_dl_ready),
                            fontWeight = FontWeight.SemiBold,
                            color = TextPrimary,
                        )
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
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = error,
                    color = Color(0xFFFFB4AB),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(14.dp),
                )
            }
        }

        Button(
            enabled = !isDownloading && !isCheckingExisting,
            onClick = onDownloadOfficial,
            colors = ButtonDefaults.buttonColors(containerColor = SpotifyGreen),
            shape = CircleShape,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Rounded.CloudDownload, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(
                if (binaryInstalled) stringResource(R.string.onboarding_dl_redownload)
                else stringResource(R.string.onboarding_dl_btn, abiLabel),
            )
        }

        OutlinedButton(
            enabled = !isDownloading && !isCheckingExisting,
            onClick = onPickManualTar,
            shape = CircleShape,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Rounded.FolderOpen, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.onboarding_dl_manual))
        }

        Text(
            stringResource(R.string.onboarding_dl_note),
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
        Text(
            stringResource(R.string.onboarding_battery_title),
            style = MaterialTheme.typography.headlineLarge,
            color = TextPrimary,
        )
        Text(
            stringResource(R.string.onboarding_battery_desc),
            style = MaterialTheme.typography.bodyLarge,
            color = TextSecondary,
        )

        Surface(
            color = SurfaceCard,
            shape = RoundedCornerShape(28.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(
                        if (ignoringBattery) Icons.Rounded.CheckCircle else Icons.Rounded.BatteryChargingFull,
                        contentDescription = null,
                        tint = if (ignoringBattery) SpotifyGreen else TextSecondary,
                    )
                    Text(
                        stringResource(
                            if (ignoringBattery) R.string.onboarding_battery_ok else R.string.onboarding_battery_warn,
                        ),
                        fontWeight = FontWeight.SemiBold,
                        color = TextPrimary,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = onRequestBattery,
                        colors = ButtonDefaults.buttonColors(containerColor = SpotifyGreen),
                        shape = CircleShape,
                    ) {
                        Text(
                            stringResource(
                                if (ignoringBattery) R.string.onboarding_battery_review else R.string.onboarding_battery_allow,
                            ),
                        )
                    }
                    TextButton(onClick = onRefreshBattery) {
                        Text(stringResource(R.string.common_verify))
                    }
                }
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU || !notifGranted) {
            Surface(
                color = SurfaceCard,
                shape = RoundedCornerShape(28.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(18.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            if (notifGranted) Icons.Rounded.CheckCircle else Icons.Rounded.NotificationsActive,
                            contentDescription = null,
                            tint = if (notifGranted) SpotifyGreen else TextSecondary,
                        )
                        Text(
                            stringResource(
                                if (notifGranted) R.string.onboarding_notif_enabled else R.string.onboarding_notif_label,
                            ),
                            fontWeight = FontWeight.SemiBold,
                            color = TextPrimary,
                        )
                    }
                    TextButton(onClick = onRequestNotif) {
                        Text(
                            stringResource(
                                if (notifGranted) R.string.onboarding_battery_review else R.string.common_allow,
                            ),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StepConnectGuide(deviceName: String) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Icon(
            imageVector = Icons.Rounded.CastConnected,
            contentDescription = null,
            tint = SpotifyGreen,
            modifier = Modifier.size(40.dp),
        )
        Text(
            stringResource(R.string.onboarding_connect_title),
            style = MaterialTheme.typography.headlineLarge,
            color = TextPrimary,
        )
        Text(
            stringResource(R.string.onboarding_connect_desc),
            style = MaterialTheme.typography.bodyLarge,
            color = TextSecondary,
        )
        SpotifyConnectGuideAnimation(deviceName = deviceName)
    }
}

private fun isIgnoringBatteryOptimizations(context: Context): Boolean {
    val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    return pm.isIgnoringBatteryOptimizations(context.packageName)
}
