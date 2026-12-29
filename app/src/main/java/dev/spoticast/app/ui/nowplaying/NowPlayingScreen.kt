package dev.spoticast.app.ui.nowplaying

import android.graphics.Bitmap
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Bedtime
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
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import androidx.palette.graphics.Palette
import coil.compose.AsyncImage
import coil.request.ImageRequest
import dev.spoticast.app.R
import dev.spoticast.app.service.ServiceSnapshot
import dev.spoticast.app.service.ServiceStatus
import dev.spoticast.app.ui.components.AmbientBackdrop
import dev.spoticast.app.ui.components.createBlurredWashBitmap
import dev.spoticast.app.ui.components.spoticastSafeArea
import dev.spoticast.app.ui.theme.SpotifyGreen
import dev.spoticast.app.ui.theme.TextPrimary
import dev.spoticast.app.ui.theme.TextSecondary
import dev.spoticast.app.ui.theme.WarningAmber
import dev.spoticast.app.ws.PlaybackUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

@Composable
fun NowPlayingScreen(
    deviceName: String,
    serviceSnapshot: ServiceSnapshot,
    playback: PlaybackUiState,
    onPlayPause: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onSeek: (Long) -> Unit,
    onVolumeChange: (Int) -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onOpenScreensaver: () -> Unit,
    onOpenSettings: () -> Unit,
    onUpdateExpiredBinary: () -> Unit,
    onUserInteraction: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // Rusty-style ambient wash + palette colors extracted off the main thread
    var coverWash by remember { mutableStateOf<ImageBitmap?>(null) }
    var targetPrimary by remember { mutableStateOf(Color(0xFF1A4B38)) }
    var targetSecondary by remember { mutableStateOf(Color(0xFF16324F)) }
    var targetAccent by remember { mutableStateOf(SpotifyGreen) }

    LaunchedEffect(playback.coverUrl) {
        if (playback.coverUrl == null || !playback.hasTrack) {
            coverWash = null
            targetPrimary = Color(0xFF154334)
            targetSecondary = Color(0xFF132D4A)
            targetAccent = Color(0xFF2B2250)
        }
    }

    val ambientPrimary by animateColorAsState(targetPrimary, tween(900), label = "ambient-primary")
    val ambientSecondary by animateColorAsState(targetSecondary, tween(900), label = "ambient-secondary")
    val ambientAccent by animateColorAsState(targetAccent, tween(900), label = "ambient-accent")

    // Material 3 Expressive morphing play/pause shape (squircle when playing <-> pill circle when paused)
    val playCorner by animateDpAsState(
        targetValue = if (playback.isPlaying) 24.dp else 44.dp,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "play-morph",
    )
    val playContainerColor by animateColorAsState(
        targetValue = if (playback.hasTrack) ambientAccent else Color.White,
        animationSpec = tween(700),
        label = "play-tint",
    )
    val playContentColor = if (playContainerColor.luminance() > 0.45f) Color(0xFF0A0C10) else Color.White

    // Smooth interpolated playback position from position_sync anchor
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var isSeeking by remember { mutableStateOf(false) }
    var seekSliderValue by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(playback.status, playback.positionAnchorMs, playback.positionTimestampMs, playback.positionSpeed) {
        while (true) {
            nowMs = System.currentTimeMillis()
            if (!playback.isPlaying) break
            delay(250L)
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

    Box(modifier = Modifier.fillMaxSize()) {
        // Full-bleed Rusty-grade ambient wash behind display cutouts
        AmbientBackdrop(
            coverWash = coverWash,
            primaryColor = ambientPrimary,
            secondaryColor = ambientSecondary,
            accentColor = ambientAccent,
        )

        // Safe-area foreground content clears Galaxy S10e top-right punch-hole camera
        Column(
            modifier = Modifier
                .fillMaxSize()
                .spoticastSafeArea(),
        ) {
            // Top expressive pill bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    color = Color.White.copy(alpha = 0.12f),
                    shape = CircleShape,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val dotColor = when {
                            serviceSnapshot.status == ServiceStatus.EXPIRED -> WarningAmber
                            playback.wsConnected && playback.loggedIn -> SpotifyGreen
                            serviceSnapshot.status == ServiceStatus.RUNNING -> Color(0xFF5CE1E6)
                            else -> Color(0xFFE5484D)
                        }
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

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    playback.qualityBadge?.let { badge ->
                        Surface(
                            color = Color.White.copy(alpha = 0.14f),
                            shape = CircleShape,
                        ) {
                            Text(
                                text = badge,
                                style = MaterialTheme.typography.labelMedium,
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                            )
                        }
                    }
                    FilledTonalIconButton(
                        onClick = {
                            onUserInteraction()
                            onOpenScreensaver()
                        },
                        shape = RoundedCornerShape(16.dp),
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = Color.White.copy(alpha = 0.12f),
                            contentColor = TextPrimary,
                        ),
                    ) {
                        Icon(Icons.Rounded.Bedtime, contentDescription = stringResource(R.string.np_screensaver))
                    }
                    FilledTonalIconButton(
                        onClick = {
                            onUserInteraction()
                            onOpenSettings()
                        },
                        shape = RoundedCornerShape(16.dp),
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = Color.White.copy(alpha = 0.12f),
                            contentColor = TextPrimary,
                        ),
                    ) {
                        Icon(Icons.Rounded.Settings, contentDescription = stringResource(R.string.np_settings))
                    }
                }
            }

            // Expired build banner (Exit code 10)
            if (serviceSnapshot.status == ServiceStatus.EXPIRED) {
                Surface(
                    color = WarningAmber.copy(alpha = 0.18f),
                    shape = RoundedCornerShape(24.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 4.dp)
                        .border(1.dp, WarningAmber.copy(alpha = 0.55f), RoundedCornerShape(24.dp)),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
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

            // Main content: adaptive landscape / portrait
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 24.dp, vertical = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                val isLandscape = maxWidth > maxHeight && maxWidth >= 600.dp

                val artworkBlock: @Composable (Modifier) -> Unit = { mod ->
                    Box(
                        modifier = mod,
                        contentAlignment = Alignment.Center,
                    ) {
                        if (playback.hasTrack && !playback.coverUrl.isNullOrBlank()) {
                            AsyncImage(
                                model = ImageRequest.Builder(context)
                                    .data(playback.coverUrl)
                                    .crossfade(true)
                                    .allowHardware(false)
                                    .build(),
                                contentDescription = stringResource(R.string.np_cover_cd, playback.title),
                                contentScale = ContentScale.Crop,
                                onSuccess = { result ->
                                    val bmp: Bitmap = result.result.drawable.toBitmap()
                                    scope.launch {
                                        val (wash, p, s, a) = withContext(Dispatchers.Default) {
                                            val washBmp = createBlurredWashBitmap(bmp).asImageBitmap()
                                            val palette = Palette.from(bmp).generate()
                                            val vibrant = palette.vibrantSwatch?.rgb
                                            val lightVibrant = palette.lightVibrantSwatch?.rgb
                                            val darkVibrant = palette.darkVibrantSwatch?.rgb
                                            val dominant = palette.dominantSwatch?.rgb
                                            val darkMuted = palette.darkMutedSwatch?.rgb
                                            Quad(
                                                washBmp,
                                                Color(vibrant ?: dominant ?: 0xFF1A4B38.toInt()),
                                                Color(darkMuted ?: darkVibrant ?: 0xFF132D4A.toInt()),
                                                Color(lightVibrant ?: vibrant ?: dominant ?: 0xFF1DB954.toInt()),
                                            )
                                        }
                                        coverWash = wash
                                        targetPrimary = p
                                        targetSecondary = s
                                        targetAccent = a
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(1f)
                                    .widthIn(max = 390.dp)
                                    .shadow(32.dp, RoundedCornerShape(32.dp))
                                    .clip(RoundedCornerShape(32.dp)),
                            )
                        } else {
                            IdleEmblemCard(
                                deviceName = deviceName,
                                statusMessage = serviceSnapshot.statusMessage,
                                status = serviceSnapshot.status,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(1f)
                                    .widthIn(max = 340.dp),
                            )
                        }
                    }
                }

                val controlsBlock: @Composable (Modifier) -> Unit = { mod ->
                    Column(
                        modifier = mod,
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = if (isLandscape) Alignment.Start else Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = if (playback.hasTrack) playback.title else stringResource(R.string.np_ready),
                            style = MaterialTheme.typography.headlineLarge.copy(fontSize = if (isLandscape) 34.sp else 27.sp),
                            color = TextPrimary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = if (isLandscape) TextAlign.Start else TextAlign.Center,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = when {
                                playback.hasTrack -> listOf(playback.artist, playback.album)
                                    .filter { it.isNotBlank() }
                                    .joinToString(" · ")
                                else -> stringResource(R.string.np_hint, deviceName)
                            },
                            style = MaterialTheme.typography.bodyLarge,
                            color = TextSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = if (isLandscape) TextAlign.Start else TextAlign.Center,
                        )

                        Spacer(Modifier.height(22.dp))

                        // Progress / Seek bar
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

                        Spacer(Modifier.height(16.dp))

                        // Material 3 Expressive curved transport controls (Android Auto feel)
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
                                modifier = Modifier.size(48.dp),
                            ) {
                                Icon(
                                    Icons.Rounded.Shuffle,
                                    contentDescription = stringResource(R.string.np_shuffle),
                                    modifier = Modifier.size(24.dp),
                                )
                            }

                            FilledTonalIconButton(
                                onClick = {
                                    onUserInteraction()
                                    onPrevious()
                                },
                                shape = RoundedCornerShape(22.dp),
                                colors = IconButtonDefaults.filledTonalIconButtonColors(
                                    containerColor = Color.White.copy(alpha = 0.14f),
                                    contentColor = Color.White,
                                ),
                                modifier = Modifier.size(62.dp),
                            ) {
                                Icon(
                                    Icons.Rounded.SkipPrevious,
                                    contentDescription = stringResource(R.string.np_prev),
                                    modifier = Modifier.size(36.dp),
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
                                modifier = Modifier.size(width = 88.dp, height = 78.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = if (playback.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                        contentDescription = stringResource(
                                            if (playback.isPlaying) R.string.np_pause else R.string.np_play,
                                        ),
                                        modifier = Modifier.size(44.dp),
                                    )
                                }
                            }

                            FilledTonalIconButton(
                                onClick = {
                                    onUserInteraction()
                                    onNext()
                                },
                                shape = RoundedCornerShape(22.dp),
                                colors = IconButtonDefaults.filledTonalIconButtonColors(
                                    containerColor = Color.White.copy(alpha = 0.14f),
                                    contentColor = Color.White,
                                ),
                                modifier = Modifier.size(62.dp),
                            ) {
                                Icon(
                                    Icons.Rounded.SkipNext,
                                    contentDescription = stringResource(R.string.np_next),
                                    modifier = Modifier.size(36.dp),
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
                                modifier = Modifier.size(48.dp),
                            ) {
                                Icon(
                                    imageVector = if (playback.repeatMode == "track") Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                                    contentDescription = stringResource(R.string.np_repeat),
                                    modifier = Modifier.size(24.dp),
                                )
                            }
                        }

                        Spacer(Modifier.height(14.dp))

                        // Volume pill row
                        Surface(
                            color = Color.White.copy(alpha = 0.08f),
                            shape = CircleShape,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.VolumeDown, contentDescription = null, tint = TextSecondary)
                                Slider(
                                    value = playback.volume.toFloat(),
                                    valueRange = 0f..100f,
                                    onValueChange = { v ->
                                        onUserInteraction()
                                        onVolumeChange(v.toInt())
                                    },
                                    colors = SliderDefaults.colors(
                                        thumbColor = ambientAccent,
                                        activeTrackColor = ambientAccent,
                                        inactiveTrackColor = Color.White.copy(alpha = 0.2f),
                                    ),
                                    modifier = Modifier.weight(1f),
                                )
                                Icon(Icons.AutoMirrored.Rounded.VolumeUp, contentDescription = null, tint = TextSecondary)
                                Text(
                                    "${playback.volume}%",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = TextSecondary,
                                    modifier = Modifier.width(38.dp),
                                    textAlign = TextAlign.End,
                                )
                            }
                        }
                    }
                }

                if (isLandscape) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 1080.dp),
                        horizontalArrangement = Arrangement.spacedBy(36.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        artworkBlock(
                            Modifier
                                .weight(0.45f)
                                .fillMaxHeight(),
                        )
                        controlsBlock(
                            Modifier
                                .weight(0.55f)
                                .fillMaxHeight(),
                        )
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 460.dp),
                        verticalArrangement = Arrangement.SpaceEvenly,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        artworkBlock(Modifier.padding(horizontal = 14.dp))
                        controlsBlock(Modifier.fillMaxWidth())
                    }
                }
            }
        }
    }
}

private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

@Composable
private fun IdleEmblemCard(
    deviceName: String,
    statusMessage: String,
    status: ServiceStatus,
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
                .padding(28.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .size(96.dp)
                    .clip(RoundedCornerShape(30.dp))
                    .background(SpotifyGreen.copy(alpha = 0.18f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (status == ServiceStatus.RUNNING) Icons.Rounded.GraphicEq else Icons.Rounded.Speaker,
                    contentDescription = null,
                    tint = SpotifyGreen,
                    modifier = Modifier.size(48.dp),
                )
            }
            Spacer(Modifier.height(20.dp))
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
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = statusMessage,
                style = MaterialTheme.typography.bodyMedium,
                color = TextSecondary,
                textAlign = TextAlign.Center,
            )
        }
    }
}

fun formatDuration(ms: Long): String {
    val totalSec = (ms.coerceAtLeast(0L) / 1000L)
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return String.format(Locale.US, "%d:%02d", min, sec)
}
