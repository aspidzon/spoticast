package dev.spoticast.app.ui.nowplaying

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.CastConnected
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.graphics.drawable.toBitmap
import androidx.palette.graphics.Palette
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import dev.spoticast.app.R
import dev.spoticast.app.service.ServiceSnapshot
import dev.spoticast.app.service.ServiceStatus
import dev.spoticast.app.ui.components.AmbientBackdrop
import dev.spoticast.app.ui.components.ConnectWaveDirection
import dev.spoticast.app.ui.components.LocalBubbleWaveState
import dev.spoticast.app.ui.components.SpotifyConnectGuideAnimation
import dev.spoticast.app.ui.components.bubbleSmoothstep
import dev.spoticast.app.ui.components.createBlurredWashBitmap
import dev.spoticast.app.ui.components.performButtonClickHaptic
import dev.spoticast.app.ui.components.rememberSpoticastSafePadding
import dev.spoticast.app.ui.components.spoticastSafeArea
import dev.spoticast.app.ui.theme.SpotifyGreen
import dev.spoticast.app.ui.theme.SurfaceCard
import dev.spoticast.app.ui.theme.TextPrimary
import dev.spoticast.app.ui.theme.TextSecondary
import dev.spoticast.app.ui.theme.WarningAmber
import dev.spoticast.app.ws.PlaybackUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

private enum class CoverGestureMode {
    PENDING,
    SWIPE,
    VOLUME,
    DONE,
}

private data class LoadedCover(
    val url: String,
    val bitmap: ImageBitmap,
)

private data class QualityOption(
    val mode: String,
    val titleRes: Int,
    val descRes: Int,
    val shortBadge: String,
)

private val QUALITY_OPTIONS = listOf(
    QualityOption("auto", R.string.quality_auto, R.string.quality_auto_desc, "AUTO"),
    QualityOption("lossless", R.string.quality_lossless, R.string.quality_lossless_desc, "LOSSLESS"),
    QualityOption("very_high", R.string.quality_very_high, R.string.quality_very_high_desc, "320 KBPS"),
    QualityOption("high", R.string.quality_high, R.string.quality_high_desc, "160 KBPS"),
    QualityOption("normal", R.string.quality_normal, R.string.quality_normal_desc, "96 KBPS"),
    QualityOption("low", R.string.quality_low, R.string.quality_low_desc, "24 KBPS"),
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun NowPlayingScreen(
    deviceName: String,
    audioQuality: String,
    serviceSnapshot: ServiceSnapshot,
    playback: PlaybackUiState,
    isUiActive: Boolean = true,
    onPlayPause: () -> Unit,
    onPrevious: () -> Unit,
    onPreviousTrack: () -> Unit = onPrevious,
    onNext: () -> Unit,
    onSeek: (Long) -> Unit,
    onVolumeChange: (Int) -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onRenameDevice: (String) -> Unit,
    onSelectAudioQuality: (String) -> Unit,
    onOpenScreensaver: () -> Unit,
    onOpenSettings: () -> Unit,
    onUpdateExpiredBinary: () -> Unit,
    onUserInteraction: () -> Unit,
    onActivateThisDevice: () -> Unit = {},
    onPreviewConnectWave: () -> Unit = {},
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val swipeThresholdPx = with(density) { 72.dp.toPx() }

    // Dialog states
    var showRenameDialog by remember { mutableStateOf(false) }
    var renameDraft by remember { mutableStateOf(deviceName) }
    var showQualityDialog by remember { mutableStateOf(false) }
    var showConnectGuideDialog by remember { mutableStateOf(false) }

    // Cover crossfade + Rusty-style ambient wash + palette colors extracted off the main thread
    var loadedCover by remember { mutableStateOf<LoadedCover?>(null) }
    var coverWash by remember { mutableStateOf<ImageBitmap?>(null) }
    var targetPrimary by remember { mutableStateOf(Color(0xFF1A4B38)) }
    var targetSecondary by remember { mutableStateOf(Color(0xFF16324F)) }
    var targetAccent by remember { mutableStateOf(SpotifyGreen) }

    LaunchedEffect(playback.coverUrl, playback.hasTrack) {
        val url = playback.coverUrl
        if (!playback.hasTrack || url.isNullOrBlank()) {
            loadedCover = null
            coverWash = null
            targetPrimary = Color(0xFF154334)
            targetSecondary = Color(0xFF132D4A)
            targetAccent = Color(0xFF2B2250)
            return@LaunchedEffect
        }
        if (loadedCover?.url == url) return@LaunchedEffect

        val request = ImageRequest.Builder(context)
            .data(url)
            .size(512)
            .allowHardware(false)
            .allowRgb565(true)
            .build()
        val result = context.imageLoader.execute(request)
        if (result is SuccessResult) {
            val bmp: Bitmap = result.drawable.toBitmap()
            val (imgBmp, wash, p, s, a) = withContext(Dispatchers.Default) {
                val mainImg = bmp.asImageBitmap()
                val washBmp = createBlurredWashBitmap(bmp).asImageBitmap()
                val palette = Palette.from(bmp)
                    .maximumColorCount(8)
                    .resizeBitmapArea(48 * 48)
                    .generate()
                val vibrant = palette.vibrantSwatch?.rgb
                val lightVibrant = palette.lightVibrantSwatch?.rgb
                val darkVibrant = palette.darkVibrantSwatch?.rgb
                val dominant = palette.dominantSwatch?.rgb
                val darkMuted = palette.darkMutedSwatch?.rgb
                Quint(
                    mainImg,
                    washBmp,
                    Color(vibrant ?: dominant ?: 0xFF1A4B38.toInt()),
                    Color(darkMuted ?: darkVibrant ?: 0xFF132D4A.toInt()),
                    Color(lightVibrant ?: vibrant ?: dominant ?: 0xFF1DB954.toInt()),
                )
            }
            loadedCover = LoadedCover(url, imgBmp)
            coverWash = wash
            targetPrimary = p
            targetSecondary = s
            targetAccent = a
        }
    }

    val ambientPrimary by animateColorAsState(targetPrimary, tween(900), label = "ambient-primary")
    val ambientSecondary by animateColorAsState(targetSecondary, tween(900), label = "ambient-secondary")
    val ambientAccent by animateColorAsState(targetAccent, tween(900), label = "ambient-accent")

    // Sync cover accent tints (Play/Pause button, volume bar) with the camera bubble wave
    val bubbleState = LocalBubbleWaveState.current
    val bubbleAccentPresence = when {
        bubbleState.isRunning && bubbleState.direction == ConnectWaveDirection.INCOMING ->
            bubbleSmoothstep(0.24f, 0.70f, bubbleState.progress)
        bubbleState.isRunning && bubbleState.direction == ConnectWaveDirection.OUTGOING ->
            1f - bubbleSmoothstep(0.18f, 0.64f, bubbleState.progress)
        bubbleState.colorsRetracted -> 0f
        else -> 1f
    }
    val bubbleSyncedAccent = lerp(Color.White, ambientAccent, bubbleAccentPresence)

    // Material 3 Expressive morphing play/pause shape (squircle when playing <-> pill circle when paused)
    val playCorner by animateDpAsState(
        targetValue = if (playback.isPlaying) 24.dp else 44.dp,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "play-morph",
    )
    val playContainerColor = if (playback.hasTrack) bubbleSyncedAccent else Color.White
    val playContentColor = if (playContainerColor.luminance() > 0.45f) Color(0xFF0A0C10) else Color.White

    // Cover swipe, tap-to-pause visual feedback, and press-and-hold morphing volume slider state
    var dragOffsetX by remember { mutableFloatStateOf(0f) }
    val animatedDragX by animateFloatAsState(
        targetValue = dragOffsetX,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "cover-drag",
    )
    var isVolumeGestureActive by remember { mutableStateOf(false) }
    var volumeGestureLevel by remember { mutableFloatStateOf(playback.volume.toFloat()) }
    val volumeMorphProgress by animateFloatAsState(
        targetValue = if (isVolumeGestureActive) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 400f),
        label = "volume-cover-morph",
    )
    var rootBoundsInRoot by remember { mutableStateOf<Rect?>(null) }
    var coverBoundsInRoot by remember { mutableStateOf<Rect?>(null) }

    val isCoverPaused = playback.hasTrack && !playback.isPlaying
    val coverPauseScale by animateFloatAsState(
        targetValue = if (isCoverPaused) 0.90f else 1f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 360f),
        label = "cover-pause-scale",
    )
    val coverShadowElevation by animateDpAsState(
        targetValue = if (isCoverPaused) 10.dp else 28.dp,
        animationSpec = tween(280),
        label = "cover-pause-shadow",
    )
    val coverDimAlpha by animateFloatAsState(
        targetValue = if (isCoverPaused) 0.42f else 0f,
        animationSpec = tween(260),
        label = "cover-pause-dim",
    )
    val coverScale = if (isVolumeGestureActive) coverPauseScale * 0.96f else coverPauseScale
    val displayedVolume = if (isVolumeGestureActive) {
        volumeGestureLevel.roundToInt().coerceIn(0, 100)
    } else {
        playback.volume
    }
    val latestHasTrack by rememberUpdatedState(playback.hasTrack)
    val latestPlayPause by rememberUpdatedState(onPlayPause)
    val latestNext by rememberUpdatedState(onNext)
    val latestPreviousTrack by rememberUpdatedState(onPreviousTrack)
    val latestVolume by rememberUpdatedState(playback.volume)
    val latestVolumeChange by rememberUpdatedState(onVolumeChange)
    val latestUserInteraction by rememberUpdatedState(onUserInteraction)
    val latestHaptic by rememberUpdatedState(haptic)

    val displayedQuality = playback.qualityBadge
        ?: QUALITY_OPTIONS.firstOrNull { it.mode == audioQuality }?.shortBadge
        ?: "AUTO"

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { coords ->
                rootBoundsInRoot = coords.boundsInRoot()
            },
    ) {
        // Full-bleed Rusty-grade ambient wash behind display cutouts
        AmbientBackdrop(
            coverWash = coverWash,
            primaryColor = ambientPrimary,
            secondaryColor = ambientSecondary,
            accentColor = ambientAccent,
            isAnimating = playback.isPlaying && isUiActive,
        )

        // Safe-area foreground clears only the physical edge owning the camera cutout
        // with 1:1 symmetry around the lens, and clean margins on all other edges.
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    alpha = if (bubbleState.hideLiveForegroundForMesh) 0f else 1f
                }
                .spoticastSafeArea(defaultHorizontal = 20.dp, defaultVertical = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            val isLandscape = maxWidth > maxHeight
            val latestVolumeDragRangePx by rememberUpdatedState(
                with(density) {
                    minOf(maxHeight * 0.52f, 260.dp).coerceAtLeast(150.dp).toPx()
                },
            )

            val dotColor = when {
                serviceSnapshot.status == ServiceStatus.EXPIRED -> WarningAmber
                playback.wsConnected && playback.loggedIn -> SpotifyGreen
                serviceSnapshot.status == ServiceStatus.RUNNING -> Color(0xFF5CE1E6)
                else -> Color(0xFFE5484D)
            }

            val deviceNamePill: @Composable (Modifier) -> Unit = { pillModifier ->
                Surface(
                    color = Color.White.copy(alpha = 0.12f),
                    shape = CircleShape,
                    modifier = pillModifier
                        .height(38.dp)
                        .clip(CircleShape)
                        .combinedClickable(
                            onClick = {
                                onUserInteraction()
                                if (!playback.isActiveDevice) {
                                    onActivateThisDevice()
                                } else {
                                    onPreviewConnectWave()
                                }
                            },
                            onLongClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onUserInteraction()
                                renameDraft = deviceName
                                showRenameDialog = true
                            },
                        ),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(9.dp)
                                .clip(CircleShape)
                                .background(dotColor),
                        )
                        Text(
                            text = deviceName,
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                            color = TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            val qualityPill: @Composable () -> Unit = {
                Surface(
                    color = Color.White.copy(alpha = 0.14f),
                    shape = CircleShape,
                    modifier = Modifier
                        .height(38.dp)
                        .clip(CircleShape)
                        .combinedClickable(
                            onClick = { onUserInteraction() },
                            onLongClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onUserInteraction()
                                showQualityDialog = true
                            },
                        ),
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = displayedQuality,
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White,
                        )
                    }
                }
            }

            val screensaverButton: @Composable () -> Unit = {
                Surface(
                    color = Color.White.copy(alpha = 0.12f),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable {
                            onUserInteraction()
                            onOpenScreensaver()
                        },
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Rounded.Bedtime,
                            contentDescription = stringResource(R.string.np_screensaver),
                            tint = TextPrimary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }

            val settingsButton: @Composable () -> Unit = {
                Surface(
                    color = Color.White.copy(alpha = 0.12f),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable {
                            performButtonClickHaptic(context)
                            onUserInteraction()
                            onOpenSettings()
                        },
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Rounded.Settings,
                            contentDescription = stringResource(R.string.np_settings),
                            tint = TextPrimary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }

            val expiredBanner: @Composable (Modifier) -> Unit = { bannerModifier ->
                Surface(
                    color = WarningAmber.copy(alpha = 0.18f),
                    shape = RoundedCornerShape(22.dp),
                    modifier = bannerModifier
                        .fillMaxWidth()
                        .border(1.dp, WarningAmber.copy(alpha = 0.55f), RoundedCornerShape(22.dp)),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = WarningAmber)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                stringResource(R.string.np_expired_title),
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                            )
                            Text(
                                stringResource(R.string.np_expired_desc),
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color.White.copy(alpha = 0.85f),
                            )
                        }
                        Button(
                            onClick = onUpdateExpiredBinary,
                            colors = ButtonDefaults.buttonColors(containerColor = WarningAmber, contentColor = Color.Black),
                            shape = CircleShape,
                        ) {
                            Text(stringResource(R.string.common_update), fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }

            val artworkCard: @Composable (Modifier) -> Unit = { cardModifier ->
                val coverTarget = loadedCover.takeIf { playback.hasTrack }
                val hideForVolumeMorph = volumeMorphProgress > 0.01f && coverBoundsInRoot != null
                Box(
                    modifier = cardModifier
                        .onGloballyPositioned { coords ->
                            coverBoundsInRoot = coords.boundsInRoot()
                        }
                        .graphicsLayer {
                            translationX = animatedDragX * 0.45f
                            rotationZ = (animatedDragX / 40f).coerceIn(-6f, 6f)
                            scaleX = coverScale
                            scaleY = coverScale
                            alpha = if (hideForVolumeMorph) 0f else 1f
                        }
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                if (!latestHasTrack) return@awaitEachGesture

                                val touchSlop = viewConfiguration.touchSlop
                                val holdTimeoutMs = 180L
                                val downUptimeMs = SystemClock.uptimeMillis()
                                var mode = CoverGestureMode.PENDING
                                var initialVerticalDelta = 0f

                                try {
                                    while (mode == CoverGestureMode.PENDING) {
                                        val remaining = holdTimeoutMs - (SystemClock.uptimeMillis() - downUptimeMs)
                                        if (remaining <= 0L) {
                                            mode = CoverGestureMode.VOLUME
                                            break
                                        }
                                        val event = withTimeoutOrNull(remaining) {
                                            awaitPointerEvent()
                                        }
                                        if (event == null) {
                                            mode = CoverGestureMode.VOLUME
                                            break
                                        }
                                        val change = event.changes.firstOrNull { it.id == down.id }
                                        if (change == null || !change.pressed) {
                                            if (change != null && !change.isConsumed) {
                                                change.consume()
                                                latestHaptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                latestUserInteraction()
                                                latestPlayPause()
                                            }
                                            mode = CoverGestureMode.DONE
                                            break
                                        }
                                        val totalDx = change.position.x - down.position.x
                                        val totalDy = change.position.y - down.position.y
                                        val dist = hypot(totalDx.toDouble(), totalDy.toDouble()).toFloat()
                                        if (dist > touchSlop) {
                                            if (abs(totalDx) >= abs(totalDy)) {
                                                mode = CoverGestureMode.SWIPE
                                                change.consume()
                                                dragOffsetX = totalDx.coerceIn(-220f, 220f)
                                            } else {
                                                mode = CoverGestureMode.VOLUME
                                                initialVerticalDelta = totalDy
                                                change.consume()
                                            }
                                        }
                                    }

                                    when (mode) {
                                        CoverGestureMode.SWIPE -> {
                                            while (true) {
                                                val event = awaitPointerEvent()
                                                val change = event.changes.firstOrNull { it.id == down.id }
                                                if (change == null || !change.pressed) {
                                                    val completedCleanly = change != null && !change.isConsumed
                                                    if (completedCleanly) {
                                                        change.consume()
                                                        if (latestHasTrack) {
                                                            when {
                                                                dragOffsetX < -swipeThresholdPx -> {
                                                                    latestUserInteraction()
                                                                    latestNext()
                                                                }
                                                                dragOffsetX > swipeThresholdPx -> {
                                                                    latestUserInteraction()
                                                                    latestPreviousTrack()
                                                                }
                                                            }
                                                        }
                                                    }
                                                    break
                                                }
                                                val deltaX = change.position.x - change.previousPosition.x
                                                change.consume()
                                                dragOffsetX = (dragOffsetX + deltaX).coerceIn(-220f, 220f)
                                            }
                                        }

                                        CoverGestureMode.VOLUME -> {
                                            val startRangePx = latestVolumeDragRangePx.coerceAtLeast(1f)
                                            var currentVol = (
                                                latestVolume.toFloat() -
                                                    (initialVerticalDelta / startRangePx) * 100f
                                                ).coerceIn(0f, 100f)
                                            volumeGestureLevel = currentVol
                                            isVolumeGestureActive = true
                                            latestUserInteraction()
                                            latestHaptic.performHapticFeedback(HapticFeedbackType.LongPress)

                                            var lastSentVol = latestVolume
                                            var lastSendUptimeMs = 0L

                                            fun dispatchVolume(force: Boolean) {
                                                val rounded = currentVol.roundToInt().coerceIn(0, 100)
                                                val now = SystemClock.uptimeMillis()
                                                if (rounded != lastSentVol && (force || now - lastSendUptimeMs >= 40L)) {
                                                    val hitBoundary = (rounded == 0 && lastSentVol > 0) ||
                                                        (rounded == 100 && lastSentVol < 100)
                                                    if (hitBoundary) {
                                                        latestHaptic.performHapticFeedback(
                                                            HapticFeedbackType.TextHandleMove,
                                                        )
                                                    }
                                                    lastSentVol = rounded
                                                    lastSendUptimeMs = now
                                                    latestUserInteraction()
                                                    latestVolumeChange(rounded)
                                                }
                                            }

                                            if (initialVerticalDelta != 0f) {
                                                dispatchVolume(force = true)
                                            }

                                            while (true) {
                                                val event = awaitPointerEvent()
                                                val change = event.changes.firstOrNull { it.id == down.id }
                                                if (change == null || !change.pressed) {
                                                    if (change != null && !change.isConsumed) {
                                                        change.consume()
                                                    }
                                                    dispatchVolume(force = true)
                                                    latestUserInteraction()
                                                    break
                                                }
                                                val deltaY = change.position.y - change.previousPosition.y
                                                change.consume()
                                                if (deltaY != 0f) {
                                                    val activeRangePx = latestVolumeDragRangePx.coerceAtLeast(1f)
                                                    currentVol = (
                                                        currentVol - (deltaY / activeRangePx) * 100f
                                                        ).coerceIn(0f, 100f)
                                                    volumeGestureLevel = currentVol
                                                    dispatchVolume(force = false)
                                                }
                                            }
                                        }

                                        CoverGestureMode.PENDING, CoverGestureMode.DONE -> Unit
                                    }
                                } finally {
                                    dragOffsetX = 0f
                                    isVolumeGestureActive = false
                                }
                            }
                        },
                ) {
                    Crossfade(
                        targetState = coverTarget,
                        animationSpec = tween(650),
                        label = "cover-crossfade",
                        modifier = Modifier.fillMaxSize(),
                    ) { cover ->
                        if (cover != null) {
                            val coverShape = RoundedCornerShape(32.dp)
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .shadow(coverShadowElevation, coverShape)
                                    .clip(coverShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                Image(
                                    bitmap = cover.bitmap,
                                    contentDescription = stringResource(R.string.np_cover_cd, playback.title),
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                )
                                // Dark veil when paused so tapping the cover gives unmistakable feedback
                                if (coverDimAlpha > 0.005f) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .background(Color.Black.copy(alpha = coverDimAlpha)),
                                    )
                                }
                            }
                        } else {
                            IdleEmblemCard(
                                deviceName = deviceName,
                                statusMessage = serviceSnapshot.statusMessage,
                                status = serviceSnapshot.status,
                                onHowToConnect = {
                                    onUserInteraction()
                                    showConnectGuideDialog = true
                                },
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                }
            }

            val seekBarSection: @Composable () -> Unit = {
                PlaybackSeekSection(
                    playback = playback,
                    isUiActive = isUiActive,
                    onSeek = onSeek,
                    onUserInteraction = onUserInteraction,
                )
            }

            val transportControlsRow: @Composable (Boolean) -> Unit = { compact ->
                val sideSize = if (compact) 44.dp else 48.dp
                val skipSize = if (compact) 54.dp else 62.dp
                val skipIconSize = if (compact) 32.dp else 36.dp
                val playWidth = if (compact) 80.dp else 88.dp
                val playHeight = if (compact) 66.dp else 78.dp
                val playIconSize = if (compact) 38.dp else 44.dp

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilledTonalIconButton(
                        onClick = {
                            onUserInteraction()
                            onToggleShuffle()
                        },
                        shape = RoundedCornerShape(16.dp),
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = if (playback.shuffle) SpotifyGreen.copy(alpha = 0.24f) else Color.White.copy(alpha = 0.10f),
                            contentColor = if (playback.shuffle) SpotifyGreen else TextPrimary,
                        ),
                        modifier = Modifier.size(sideSize),
                    ) {
                        Icon(
                            Icons.Rounded.Shuffle,
                            contentDescription = stringResource(R.string.np_shuffle),
                            modifier = Modifier.size(22.dp),
                        )
                    }

                    FilledTonalIconButton(
                        onClick = {
                            onUserInteraction()
                            onPrevious()
                        },
                        shape = RoundedCornerShape(20.dp),
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = Color.White.copy(alpha = 0.14f),
                            contentColor = Color.White,
                        ),
                        modifier = Modifier.size(skipSize),
                    ) {
                        Icon(
                            Icons.Rounded.SkipPrevious,
                            contentDescription = stringResource(R.string.np_prev),
                            modifier = Modifier.size(skipIconSize),
                        )
                    }

                    Surface(
                        onClick = {
                            onUserInteraction()
                            onPlayPause()
                        },
                        shape = RoundedCornerShape(playCorner),
                        color = playContainerColor,
                        contentColor = playContentColor,
                        shadowElevation = 12.dp,
                        modifier = Modifier.size(width = playWidth, height = playHeight),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (playback.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = stringResource(
                                    if (playback.isPlaying) R.string.np_pause else R.string.np_play,
                                ),
                                modifier = Modifier.size(playIconSize),
                            )
                        }
                    }

                    FilledTonalIconButton(
                        onClick = {
                            onUserInteraction()
                            onNext()
                        },
                        shape = RoundedCornerShape(20.dp),
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = Color.White.copy(alpha = 0.14f),
                            contentColor = Color.White,
                        ),
                        modifier = Modifier.size(skipSize),
                    ) {
                        Icon(
                            Icons.Rounded.SkipNext,
                            contentDescription = stringResource(R.string.np_next),
                            modifier = Modifier.size(skipIconSize),
                        )
                    }

                    FilledTonalIconButton(
                        onClick = {
                            onUserInteraction()
                            onCycleRepeat()
                        },
                        shape = RoundedCornerShape(16.dp),
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = if (playback.repeatMode != "off") SpotifyGreen.copy(alpha = 0.24f) else Color.White.copy(alpha = 0.10f),
                            contentColor = if (playback.repeatMode != "off") SpotifyGreen else TextPrimary,
                        ),
                        modifier = Modifier.size(sideSize),
                    ) {
                        Icon(
                            imageVector = if (playback.repeatMode == "track") Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                            contentDescription = stringResource(R.string.np_repeat),
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
            }

            val volumeBarPill: @Composable (Boolean) -> Unit = { compact ->
                Surface(
                    color = Color.White.copy(alpha = 0.08f),
                    shape = CircleShape,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(
                            horizontal = 14.dp,
                            vertical = if (compact) 0.dp else 4.dp,
                        ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.VolumeDown, contentDescription = null, tint = TextSecondary)
                        Slider(
                            value = displayedVolume.toFloat(),
                            valueRange = 0f..100f,
                            onValueChange = { v ->
                                onUserInteraction()
                                val rounded = v.roundToInt().coerceIn(0, 100)
                                if (rounded != displayedVolume) {
                                    onVolumeChange(rounded)
                                }
                            },
                            colors = SliderDefaults.colors(
                                thumbColor = bubbleSyncedAccent,
                                activeTrackColor = bubbleSyncedAccent,
                                inactiveTrackColor = Color.White.copy(alpha = 0.2f),
                            ),
                            modifier = Modifier.weight(1f),
                        )
                        Icon(Icons.AutoMirrored.Rounded.VolumeUp, contentDescription = null, tint = TextSecondary)
                        Text(
                            "${displayedVolume}%",
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextSecondary,
                            modifier = Modifier.width(38.dp),
                            textAlign = TextAlign.End,
                        )
                    }
                }
            }

            val subtitleText = when {
                playback.hasTrack -> listOf(playback.artist, playback.album)
                    .filter { it.isNotBlank() }
                    .joinToString(" · ")
                else -> stringResource(R.string.np_hint, deviceName)
            }

            if (isLandscape) {
                // Landscape: lock left cover and right column to the EXACT same height (coverSize)
                // so the top of the cover & top of the 4 buttons (and bottom of cover & volume pill)
                // are always perfectly aligned in every orientation and aspect ratio.
                val rowGap = 28.dp
                val maxRowWidth = minOf(maxWidth, 1180.dp)
                val coverSize = minOf(maxHeight, (maxRowWidth - rowGap) * 0.48f).coerceAtLeast(180.dp)

                Row(
                    modifier = Modifier
                        .width(maxRowWidth)
                        .height(coverSize),
                    horizontalArrangement = Arrangement.spacedBy(rowGap),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    artworkCard(
                        Modifier.size(coverSize),
                    )

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        verticalArrangement = Arrangement.SpaceBetween,
                        horizontalAlignment = Alignment.Start,
                    ) {
                        // All 4 top actions grouped together at top-right
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                deviceNamePill(Modifier.weight(1f, fill = false))
                                if (playback.qualityBadge != null || playback.wsConnected) {
                                    qualityPill()
                                }
                                screensaverButton()
                                settingsButton()
                            }
                            if (serviceSnapshot.status == ServiceStatus.EXPIRED) {
                                expiredBanner(Modifier)
                            }
                        }

                        // Raised track title, artist, and seek slider
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.Start,
                        ) {
                            Text(
                                text = if (playback.hasTrack) playback.title else stringResource(R.string.np_ready),
                                style = MaterialTheme.typography.headlineLarge.copy(
                                    fontSize = 30.sp,
                                    lineHeight = 35.sp,
                                ),
                                color = TextPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Start,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = subtitleText,
                                style = MaterialTheme.typography.bodyLarge,
                                color = TextSecondary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Start,
                            )
                            Spacer(Modifier.height(8.dp))
                            seekBarSection()
                        }

                        // Transport & volume cleanly anchored with breathing room
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            transportControlsRow(true)
                            volumeBarPill(true)
                        }
                    }
                }
            } else {
                // Portrait: top bar starts immediately at the symmetric camera line
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .widthIn(max = 480.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        deviceNamePill(Modifier.weight(1f, fill = false))
                        Spacer(Modifier.width(8.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (playback.qualityBadge != null || playback.wsConnected) {
                                qualityPill()
                            }
                            screensaverButton()
                            settingsButton()
                        }
                    }

                    if (serviceSnapshot.status == ServiceStatus.EXPIRED) {
                        expiredBanner(Modifier.padding(top = 8.dp))
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .padding(horizontal = 4.dp),
                        verticalArrangement = Arrangement.SpaceEvenly,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            val coverTarget = loadedCover.takeIf { playback.hasTrack }
                            artworkCard(
                                Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(1f)
                                    .widthIn(max = if (coverTarget != null) 390.dp else 340.dp),
                            )
                        }

                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = if (playback.hasTrack) playback.title else stringResource(R.string.np_ready),
                                style = MaterialTheme.typography.headlineLarge.copy(fontSize = 27.sp),
                                color = TextPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = subtitleText,
                                style = MaterialTheme.typography.bodyLarge,
                                color = TextSecondary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(20.dp))
                            seekBarSection()
                            Spacer(Modifier.height(14.dp))
                            transportControlsRow(false)
                            Spacer(Modifier.height(14.dp))
                            volumeBarPill(false)
                        }
                    }
                }
            }
        }

        // Cover-to-volume-slider morph overlay while holding the album cover
        if (isVolumeGestureActive || volumeMorphProgress > 0.005f) {
            val rootRect = rootBoundsInRoot
            val localCoverRect = if (rootRect != null && coverBoundsInRoot != null) {
                val c = coverBoundsInRoot!!
                Rect(
                    left = c.left - rootRect.left,
                    top = c.top - rootRect.top,
                    right = c.right - rootRect.left,
                    bottom = c.bottom - rootRect.top,
                )
            } else {
                null
            }
            VolumeGestureOverlay(
                volumeFloat = volumeGestureLevel,
                morphProgress = volumeMorphProgress,
                coverBitmap = loadedCover?.bitmap,
                coverRectPx = localCoverRect,
                accentColor = bubbleSyncedAccent,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }

    // Rename device popup (triggered by long-pressing the top-left name pill)
    if (showRenameDialog) {
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            containerColor = SurfaceCard,
            shape = RoundedCornerShape(28.dp),
            title = { Text(stringResource(R.string.np_rename_title), color = TextPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        stringResource(R.string.np_rename_hint),
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary,
                    )
                    OutlinedTextField(
                        value = renameDraft,
                        onValueChange = { renameDraft = it },
                        label = { Text(stringResource(R.string.settings_device_name_label)) },
                        singleLine = true,
                        shape = RoundedCornerShape(18.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = renameDraft.trim().isNotEmpty() && renameDraft.trim() != deviceName,
                    onClick = {
                        val cleaned = renameDraft.trim()
                        showRenameDialog = false
                        onRenameDevice(cleaned)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = SpotifyGreen),
                    shape = CircleShape,
                ) {
                    Text(stringResource(R.string.settings_save_restart))
                }
            },
            dismissButton = {
                TextButton(onClick = { showRenameDialog = false }) {
                    Text(stringResource(R.string.common_cancel), color = TextSecondary)
                }
            },
        )
    }

    // Audio quality selector popup (triggered by long-pressing the quality pill)
    if (showQualityDialog) {
        AlertDialog(
            onDismissRequest = { showQualityDialog = false },
            containerColor = SurfaceCard,
            shape = RoundedCornerShape(28.dp),
            title = { Text(stringResource(R.string.np_quality_title), color = TextPrimary) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    playback.qualityBadge?.let { activeBadge ->
                        Surface(
                            color = SpotifyGreen.copy(alpha = 0.14f),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = stringResource(R.string.np_quality_real_active, activeBadge),
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                color = SpotifyGreen,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            )
                        }
                    }

                    QUALITY_OPTIONS.forEach { option ->
                        val selected = audioQuality == option.mode
                        Surface(
                            color = if (selected) SpotifyGreen.copy(alpha = 0.18f) else Color.White.copy(alpha = 0.05f),
                            shape = RoundedCornerShape(18.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(18.dp))
                                .clickable {
                                    showQualityDialog = false
                                    if (option.mode != audioQuality) {
                                        onSelectAudioQuality(option.mode)
                                    }
                                },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = stringResource(option.titleRes),
                                        style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                                        color = if (selected) SpotifyGreen else TextPrimary,
                                    )
                                    Text(
                                        text = stringResource(option.descRes),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = TextSecondary,
                                    )
                                }
                                if (selected) {
                                    Icon(
                                        Icons.Rounded.Check,
                                        contentDescription = null,
                                        tint = SpotifyGreen,
                                    )
                                }
                            }
                        }
                    }

                    Text(
                        text = stringResource(R.string.np_quality_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showQualityDialog = false }) {
                    Text(stringResource(R.string.common_cancel), color = TextSecondary)
                }
            },
        )
    }

    // Idle "How to connect" animated guide dialog (full-width custom Dialog)
    if (showConnectGuideDialog) {
        Dialog(
            onDismissRequest = { showConnectGuideDialog = false },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            Surface(
                color = Color(0xFF14171D),
                shape = RoundedCornerShape(32.dp),
                modifier = Modifier
                    .fillMaxWidth(0.92f)
                    .widthIn(max = 480.dp),
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = stringResource(R.string.guide_dialog_title),
                        style = MaterialTheme.typography.headlineMedium,
                        color = TextPrimary,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    SpotifyConnectGuideAnimation(deviceName = deviceName)
                    Button(
                        onClick = { showConnectGuideDialog = false },
                        colors = ButtonDefaults.buttonColors(containerColor = SpotifyGreen),
                        shape = CircleShape,
                        modifier = Modifier.align(Alignment.End),
                    ) {
                        Text("OK", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 12.dp))
                    }
                }
            }
        }
    }
}

/**
 * Isolated playback seek slider & elapsed timer so per-second progress ticks ONLY
 * recompose this tiny strip (0 recompositions on NowPlayingScreen/AmbientBackdrop/artwork)
 * and pause completely whenever playback is paused, screensaver is visible, or screen is off.
 */
@Composable
private fun PlaybackSeekSection(
    playback: PlaybackUiState,
    isUiActive: Boolean,
    onSeek: (Long) -> Unit,
    onUserInteraction: () -> Unit,
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var isSeeking by remember { mutableStateOf(false) }
    var seekSliderValue by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(
        playback.status,
        playback.positionAnchorMs,
        playback.positionTimestampMs,
        playback.positionSpeed,
        isUiActive,
        lifecycleOwner,
    ) {
        nowMs = System.currentTimeMillis()
        if (!playback.isPlaying || !isUiActive) return@LaunchedEffect
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val now = System.currentTimeMillis()
                nowMs = now
                val pos = playback.currentPositionMs(now)
                val waitMs = (1000L - (pos % 1000L)).coerceIn(250L, 1000L)
                delay(waitMs)
            }
        }
    }

    val effectivePosMs = playback.currentPositionMs(nowMs)
    val durationMs = playback.durationMs.coerceAtLeast(0L)
    val displaySlider = if (isSeeking) {
        seekSliderValue
    } else if (durationMs > 0L) {
        (effectivePosMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

    Slider(
        value = displaySlider,
        enabled = playback.hasTrack && durationMs > 0L,
        onValueChange = { frac ->
            onUserInteraction()
            isSeeking = true
            seekSliderValue = frac
        },
        onValueChangeFinished = {
            if (durationMs > 0L) {
                onSeek((seekSliderValue * durationMs).toLong())
            }
            isSeeking = false
        },
        colors = SliderDefaults.colors(
            thumbColor = Color.White,
            activeTrackColor = Color.White,
            inactiveTrackColor = Color.White.copy(alpha = 0.24f),
        ),
        modifier = Modifier.fillMaxWidth(),
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        val shownPos = if (isSeeking && durationMs > 0L) {
            (seekSliderValue * durationMs).toLong()
        } else {
            effectivePosMs
        }
        Text(formatDuration(shownPos), style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
        Text(formatDuration(durationMs), style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
    }
}

private data class Quint<A, B, C, D, E>(
    val first: A,
    val second: B,
    val third: C,
    val fourth: D,
    val fifth: E,
)

@Composable
private fun VolumeGestureOverlay(
    volumeFloat: Float,
    morphProgress: Float,
    coverBitmap: ImageBitmap?,
    coverRectPx: Rect?,
    accentColor: Color,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val safePadding = rememberSpoticastSafePadding(defaultHorizontal = 24.dp, defaultVertical = 16.dp)
    val clamped = volumeFloat.coerceIn(0f, 100f)
    val volumeInt = clamped.roundToInt().coerceIn(0, 100)
    val animatedFill by animateFloatAsState(
        targetValue = (clamped / 100f).coerceIn(0f, 1f),
        animationSpec = spring(dampingRatio = 0.80f, stiffness = 580f),
        label = "volume-liquid-fill",
    )
    val fillColor = if (accentColor.luminance() < 0.28f) {
        Color.White.copy(alpha = 0.92f)
    } else {
        accentColor
    }
    val lightFill = fillColor.luminance() > 0.45f
    val bottomIconTint = if (animatedFill > 0.16f && lightFill) {
        Color(0xFF0A0C10)
    } else {
        Color.White
    }
    val topIconTint = if (animatedFill > 0.84f && lightFill) {
        Color(0xFF0A0C10).copy(alpha = 0.65f)
    } else {
        Color.White.copy(alpha = 0.38f)
    }
    val volumeIcon = when {
        volumeInt == 0 -> Icons.AutoMirrored.Rounded.VolumeOff
        volumeInt <= 45 -> Icons.AutoMirrored.Rounded.VolumeDown
        else -> Icons.AutoMirrored.Rounded.VolumeUp
    }
    val iconTier = when {
        volumeInt == 0 -> 0
        volumeInt <= 45 -> 1
        else -> 2
    }
    val iconPopScale by animateFloatAsState(
        targetValue = if (iconTier == 0) 0.92f else 1f,
        animationSpec = spring(dampingRatio = 0.60f, stiffness = 480f),
        label = "volume-icon-pop",
    )
    val boundaryStretchY by animateFloatAsState(
        targetValue = when {
            volumeInt >= 100 -> 1.032f
            volumeInt <= 0 -> 0.972f
            else -> 1f
        },
        animationSpec = spring(dampingRatio = 0.62f, stiffness = 440f),
        label = "volume-boundary-stretch",
    )

    val m = morphProgress.coerceIn(0f, 1.08f)
    val mClamped = m.coerceIn(0f, 1f)
    val coverFade = (1f - mClamped * 1.45f).coerceIn(0f, 1f)
    val sliderFade = ((mClamped - 0.16f) / 0.84f).coerceIn(0f, 1f)
    val labelFade = ((mClamped - 0.32f) / 0.68f).coerceIn(0f, 1f)

    BoxWithConstraints(
        modifier = modifier.fillMaxSize(),
    ) {
        val totalW = with(density) { maxWidth.toPx() }
        val totalH = with(density) { maxHeight.toPx() }
        val safeLeftPx = with(density) { safePadding.left.toPx() }
        val safeTopPx = with(density) { safePadding.top.toPx() }
        val safeRightPx = with(density) { safePadding.right.toPx() }
        val safeBottomPx = with(density) { safePadding.bottom.toPx() }

        val availW = (totalW - safeLeftPx - safeRightPx).coerceAtLeast(1f)
        val availH = (totalH - safeTopPx - safeBottomPx).coerceAtLeast(1f)
        val isLandscape = availW > availH

        val targetW = with(density) { (if (isLandscape) 98.dp else 118.dp).toPx() }
        val targetH = with(density) {
            val availHDp = availH.toDp()
            if (isLandscape) {
                minOf(availHDp * 0.62f, 236.dp).coerceAtLeast(150.dp).toPx()
            } else {
                minOf(availHDp * 0.44f, 340.dp).coerceAtLeast(220.dp).toPx()
            }
        }
        val labelGapPx = with(density) { (if (isLandscape) 12.dp else 18.dp).toPx() }
        val labelEstHeightPx = with(density) { (if (isLandscape) 38.dp else 48.dp).toPx() }

        // Target slider rect centered inside the safe area (leaving room for the % label above)
        val centerX = safeLeftPx + availW * 0.5f
        val centerY = safeTopPx + availH * 0.5f + (labelEstHeightPx + labelGapPx) * 0.35f
        val targetLeft = centerX - targetW * 0.5f
        val targetTop = centerY - targetH * 0.5f

        val startRect = coverRectPx ?: Rect(
            left = centerX - targetW * 0.5f,
            top = centerY - targetH * 0.5f,
            right = centerX + targetW * 0.5f,
            bottom = centerY + targetH * 0.5f,
        )

        val curLeft = startRect.left + (targetLeft - startRect.left) * m
        val curTop = startRect.top + (targetTop - startRect.top) * m
        val curW = (startRect.width + (targetW - startRect.width) * m).coerceAtLeast(24f)
        val curH = (startRect.height + (targetH - startRect.height) * m).coerceAtLeast(24f)

        val startCornerDp = 32f
        val targetCornerDp = if (isLandscape) 32f else 40f
        val curCorner = (startCornerDp + (targetCornerDp - startCornerDp) * mClamped).dp
        val shape = RoundedCornerShape(curCorner)

        // Full-screen smooth dimming scrim + reactive radial halo behind the morphed slider
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.80f * mClamped)),
        )
        if (sliderFade > 0.01f) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val glowR = (maxOf(curW, curH) * (1.15f + 0.55f * animatedFill)).coerceAtLeast(40f)
                val cx = curLeft + curW * 0.5f
                val cy = curTop + curH * 0.5f
                drawCircle(
                    brush = Brush.radialGradient(
                        0.0f to fillColor.copy(alpha = (0.14f + 0.16f * animatedFill) * sliderFade),
                        0.55f to fillColor.copy(alpha = (0.05f + 0.06f * animatedFill) * sliderFade),
                        1.0f to Color.Transparent,
                        center = Offset(cx, cy),
                        radius = glowR,
                    ),
                    radius = glowR,
                    center = Offset(cx, cy),
                )
            }
        }

        // Percentage readout floating cleanly above the morphed slider
        if (labelFade > 0.01f) {
            val labelBottomY = (curTop - labelGapPx).coerceAtLeast(safeTopPx)
            val labelWidthDp = 160.dp
            val labelWidthPx = with(density) { labelWidthDp.toPx() }
            val labelTopPx = (labelBottomY - labelEstHeightPx).coerceAtLeast(safeTopPx)
            val labelLeftPx = (curLeft + curW * 0.5f - labelWidthPx * 0.5f)
                .coerceIn(0f, (totalW - labelWidthPx).coerceAtLeast(0f))
            val slideUpPx = with(density) { 14.dp.toPx() } * (1f - labelFade)

            Box(
                modifier = Modifier
                    .offset { IntOffset(labelLeftPx.roundToInt(), (labelTopPx + slideUpPx).roundToInt()) }
                    .width(labelWidthDp)
                    .graphicsLayer { alpha = labelFade },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "${volumeInt}%",
                    style = MaterialTheme.typography.headlineLarge.copy(
                        fontSize = if (isLandscape) 30.sp else 38.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    color = Color.White,
                    textAlign = TextAlign.Center,
                )
            }
        }

        // The cover shape physically morphing into the giant vertical volume slider pill
        Box(
            modifier = Modifier
                .offset { IntOffset(curLeft.roundToInt(), curTop.roundToInt()) }
                .size(
                    width = with(density) { curW.toDp() },
                    height = with(density) { curH.toDp() },
                )
                .graphicsLayer {
                    scaleY = 1f + (boundaryStretchY - 1f) * sliderFade
                }
                .clip(shape)
                .background(Color.White.copy(alpha = 0.14f * sliderFade))
                .border(1.dp, Color.White.copy(alpha = 0.22f * sliderFade), shape),
        ) {
            // Cover art smoothly dissolving out as its bounds morph into the fader
            if (coverBitmap != null && coverFade > 0.005f) {
                Image(
                    bitmap = coverBitmap,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = coverFade },
                )
            }

            // Smooth spring-animated volume fill cleanly clipped to the pill shape
            if (animatedFill > 0.002f && sliderFade > 0.005f) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .fillMaxHeight(animatedFill.coerceIn(0f, 1f))
                        .align(Alignment.BottomCenter)
                        .background(fillColor.copy(alpha = sliderFade)),
                )
            }

            if (sliderFade > 0.02f) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.VolumeUp,
                    contentDescription = null,
                    tint = topIconTint.copy(alpha = topIconTint.alpha * sliderFade),
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = if (isLandscape) 14.dp else 20.dp)
                        .size(if (isLandscape) 22.dp else 26.dp),
                )

                Icon(
                    imageVector = volumeIcon,
                    contentDescription = null,
                    tint = bottomIconTint.copy(alpha = bottomIconTint.alpha * sliderFade),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = if (isLandscape) 16.dp else 24.dp)
                        .size(if (isLandscape) 34.dp else 42.dp)
                        .graphicsLayer {
                            scaleX = iconPopScale
                            scaleY = iconPopScale
                        },
                )
            }
        }
    }
}

@Composable
private fun IdleEmblemCard(
    deviceName: String,
    statusMessage: String,
    status: ServiceStatus,
    onHowToConnect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = Color.White.copy(alpha = 0.06f),
        shape = RoundedCornerShape(36.dp),
        modifier = modifier.border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(36.dp)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .size(86.dp)
                    .clip(RoundedCornerShape(28.dp))
                    .background(SpotifyGreen.copy(alpha = 0.18f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (status == ServiceStatus.RUNNING) Icons.Rounded.GraphicEq else Icons.Rounded.Speaker,
                    contentDescription = null,
                    tint = SpotifyGreen,
                    modifier = Modifier.size(44.dp),
                )
            }
            Spacer(Modifier.height(16.dp))
            Text(
                text = "SPOTIFY CONNECT",
                style = MaterialTheme.typography.labelMedium,
                color = SpotifyGreen,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = deviceName,
                style = MaterialTheme.typography.titleLarge,
                color = TextPrimary,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = statusMessage,
                style = MaterialTheme.typography.bodyMedium,
                color = TextSecondary,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(16.dp))
            FilledTonalButton(
                onClick = onHowToConnect,
                shape = CircleShape,
            ) {
                Icon(
                    Icons.Rounded.CastConnected,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.guide_btn_how_to_connect))
            }
        }
    }
}

fun formatDuration(ms: Long): String {
    val totalSec = (ms.coerceAtLeast(0L) / 1000L)
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return String.format(Locale.US, "%d:%02d", min, sec)
}
