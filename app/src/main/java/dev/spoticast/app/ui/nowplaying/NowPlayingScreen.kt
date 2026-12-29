package dev.spoticast.app.ui.nowplaying

import android.graphics.Bitmap
import androidx.compose.animation.animateColorAsState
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
import androidx.compose.material.icons.rounded.VolumeDown
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import androidx.palette.graphics.Palette
import coil.compose.AsyncImage
import coil.request.ImageRequest
import dev.spoticast.app.service.ServiceSnapshot
import dev.spoticast.app.service.ServiceStatus
import dev.spoticast.app.ui.theme.SpotifyGreen
import dev.spoticast.app.ui.theme.TextPrimary
import dev.spoticast.app.ui.theme.TextSecondary
import dev.spoticast.app.ui.theme.VoidBlack
import dev.spoticast.app.ui.theme.WarningAmber
import dev.spoticast.app.ws.PlaybackUiState
import kotlinx.coroutines.delay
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

    // Dynamic ambient colors extracted from album art (inspired by Rusty)
    var targetPrimary by remember { mutableStateOf(Color(0xFF1A3A2C)) }
    var targetSecondary by remember { mutableStateOf(Color(0xFF0E131B)) }

    LaunchedEffect(playback.coverUrl) {
        if (playback.coverUrl == null) {
            targetPrimary = Color(0xFF132D22)
            targetSecondary = Color(0xFF0B0E14)
        }
    }

    val ambientPrimary by animateColorAsState(targetPrimary, tween(900), label = "ambient-primary")
    val ambientSecondary by animateColorAsState(targetSecondary, tween(900), label = "ambient-secondary")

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

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(VoidBlack)
            .background(
                Brush.radialGradient(
                    colors = listOf(ambientPrimary.copy(alpha = 0.78f), Color.Transparent),
                    center = Offset(300f, 260f),
                    radius = 1200f,
                ),
            )
            .background(
                Brush.linearGradient(
                    colors = listOf(
                        ambientPrimary.copy(alpha = 0.25f),
                        ambientSecondary.copy(alpha = 0.85f),
                        VoidBlack,
                    ),
                ),
            ),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top ambient bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    color = Color.White.copy(alpha = 0.08f),
                    shape = RoundedCornerShape(50),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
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
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(dotColor),
                        )
                        Text(
                            text = deviceName,
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    playback.qualityBadge?.let { badge ->
                        Surface(
                            color = Color.White.copy(alpha = 0.12f),
                            shape = RoundedCornerShape(50),
                            modifier = Modifier.padding(end = 8.dp),
                        ) {
                            Text(
                                text = badge,
                                style = MaterialTheme.typography.labelMedium,
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            )
                        }
                    }
                    IconButton(onClick = {
                        onUserInteraction()
                        onOpenScreensaver()
                    }) {
                        Icon(Icons.Rounded.Bedtime, contentDescription = "Modo reposo", tint = TextPrimary)
                    }
                    IconButton(onClick = {
                        onUserInteraction()
                        onOpenSettings()
                    }) {
                        Icon(Icons.Rounded.Settings, contentDescription = "Ajustes", tint = TextPrimary)
                    }
                }
            }

            // Expired build banner (Exit code 10)
            if (serviceSnapshot.status == ServiceStatus.EXPIRED) {
                Surface(
                    color = WarningAmber.copy(alpha = 0.18f),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 4.dp)
                        .border(1.dp, WarningAmber.copy(alpha = 0.55f), RoundedCornerShape(14.dp)),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = WarningAmber)
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Soloist expirado (90 días)", fontWeight = FontWeight.SemiBold, color = Color.White)
                            Text(
                                "Código de salida 10. Actualiza el binario sin perder tu configuración.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color.White.copy(alpha = 0.85f),
                            )
                        }
                        Button(
                            onClick = onUpdateExpiredBinary,
                            colors = ButtonDefaults.buttonColors(containerColor = WarningAmber, contentColor = Color.Black),
                            shape = RoundedCornerShape(50),
                        ) {
                            Text("Actualizar", fontWeight = FontWeight.SemiBold)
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
                                    // Must disable hardware bitmaps so Palette can read pixels
                                    .allowHardware(false)
                                    .build(),
                                contentDescription = "Carátula de ${playback.title}",
                                contentScale = ContentScale.Crop,
                                onSuccess = { result ->
                                    val bmp: Bitmap = result.result.drawable.toBitmap()
                                    Palette.from(bmp).generate { palette ->
                                        val vibrant = palette?.getVibrantColor(0xFF1A3A2C.toInt())
                                        val dominant = palette?.getDominantColor(0xFF1A3A2C.toInt())
                                        val darkMuted = palette?.getDarkMutedColor(0xFF0E131B.toInt())
                                        targetPrimary = Color(vibrant ?: dominant ?: 0xFF1A3A2C.toInt())
                                        targetSecondary = Color(darkMuted ?: 0xFF0E131B.toInt())
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(1f)
                                    .widthIn(max = 380.dp)
                                    .shadow(28.dp, RoundedCornerShape(24.dp))
                                    .clip(RoundedCornerShape(24.dp)),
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
                            text = if (playback.hasTrack) playback.title else "Listo para reproducir",
                            style = MaterialTheme.typography.headlineLarge.copy(fontSize = if (isLandscape) 32.sp else 26.sp),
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
                                else -> "Abre Spotify en tu teléfono o PC y elige \"$deviceName\""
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
                                inactiveTrackColor = Color.White.copy(alpha = 0.22f),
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

                        Spacer(Modifier.height(14.dp))

                        // Large transport controls
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(
                                onClick = {
                                    onUserInteraction()
                                    onToggleShuffle()
                                },
                                modifier = Modifier.size(48.dp),
                            ) {
                                Icon(
                                    Icons.Rounded.Shuffle,
                                    contentDescription = "Aleatorio",
                                    tint = if (playback.shuffle) SpotifyGreen else TextSecondary,
                                    modifier = Modifier.size(26.dp),
                                )
                            }

                            IconButton(
                                onClick = {
                                    onUserInteraction()
                                    onPrevious()
                                },
                                modifier = Modifier.size(60.dp),
                            ) {
                                Icon(
                                    Icons.Rounded.SkipPrevious,
                                    contentDescription = "Anterior",
                                    tint = Color.White,
                                    modifier = Modifier.size(40.dp),
                                )
                            }

                            FloatingActionButton(
                                onClick = {
                                    onUserInteraction()
                                    onPlayPause()
                                },
                                containerColor = Color.White,
                                contentColor = Color.Black,
                                shape = CircleShape,
                                modifier = Modifier.size(74.dp),
                            ) {
                                Icon(
                                    imageVector = if (playback.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                    contentDescription = if (playback.isPlaying) "Pausar" else "Reproducir",
                                    modifier = Modifier.size(42.dp),
                                )
                            }

                            IconButton(
                                onClick = {
                                    onUserInteraction()
                                    onNext()
                                },
                                modifier = Modifier.size(60.dp),
                            ) {
                                Icon(
                                    Icons.Rounded.SkipNext,
                                    contentDescription = "Siguiente",
                                    tint = Color.White,
                                    modifier = Modifier.size(40.dp),
                                )
                            }

                            IconButton(
                                onClick = {
                                    onUserInteraction()
                                    onCycleRepeat()
                                },
                                modifier = Modifier.size(48.dp),
                            ) {
                                Icon(
                                    imageVector = if (playback.repeatMode == "track") Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                                    contentDescription = "Repetir",
                                    tint = if (playback.repeatMode != "off") SpotifyGreen else TextSecondary,
                                    modifier = Modifier.size(26.dp),
                                )
                            }
                        }

                        Spacer(Modifier.height(14.dp))

                        // Volume slider
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(Icons.Rounded.VolumeDown, contentDescription = null, tint = TextSecondary)
                            Slider(
                                value = playback.volume.toFloat(),
                                valueRange = 0f..100f,
                                onValueChange = { v ->
                                    onUserInteraction()
                                    onVolumeChange(v.toInt())
                                },
                                colors = SliderDefaults.colors(
                                    thumbColor = SpotifyGreen,
                                    activeTrackColor = SpotifyGreen,
                                    inactiveTrackColor = Color.White.copy(alpha = 0.2f),
                                ),
                                modifier = Modifier.weight(1f),
                            )
                            Icon(Icons.Rounded.VolumeUp, contentDescription = null, tint = TextSecondary)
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
                        artworkBlock(Modifier.padding(horizontal = 16.dp))
                        controlsBlock(Modifier.fillMaxWidth())
                    }
                }
            }
        }
    }
}

@Composable
private fun IdleEmblemCard(
    deviceName: String,
    statusMessage: String,
    status: ServiceStatus,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = Color.White.copy(alpha = 0.05f),
        shape = RoundedCornerShape(28.dp),
        modifier = modifier.border(1.dp, Color.White.copy(alpha = 0.1f), RoundedCornerShape(28.dp)),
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
                    .size(92.dp)
                    .clip(CircleShape)
                    .background(SpotifyGreen.copy(alpha = 0.15f)),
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
