package dev.spoticast.app.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.SpeakerGroup
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.spoticast.app.R
import dev.spoticast.app.ui.theme.SpotifyGreen
import dev.spoticast.app.ui.theme.SurfaceCard
import dev.spoticast.app.ui.theme.TextPrimary
import dev.spoticast.app.ui.theme.TextSecondary
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Lightweight, looping animated walkthrough (GIF-like) showing how to select
 * this Spoticast receiver from Spotify Connect on another phone or PC.
 */
@Composable
fun SpotifyConnectGuideAnimation(
    deviceName: String,
    modifier: Modifier = Modifier,
) {
    val cleanName = deviceName.ifBlank { "Spoticast" }
    val infinite = rememberInfiniteTransition(label = "connect-guide")
    val progress by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 7500, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "connect-guide-progress",
    )

    val scene = when {
        progress < 0.34f -> 0
        progress < 0.70f -> 1
        else -> 2
    }

    val eqPhase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "eq-phase",
    )

    Surface(
        color = SurfaceCard,
        shape = RoundedCornerShape(28.dp),
        modifier = modifier
            .fillMaxWidth()
            .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(28.dp)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Mock phone frame
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(256.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(Color(0xFF121212))
                    .border(1.5.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(24.dp)),
            ) {
                // Subtle top speaker notch bar
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 8.dp)
                        .size(width = 44.dp, height = 4.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.18f)),
                )

                // Scene 0: Realistic Spotify mobile screen with bottom mini-player bar
                // highlighting the Connect icon directly to the left of the green tick & Pause button
                if (progress < 0.42f) {
                    val sceneAlpha = when {
                        progress < 0.32f -> 1f
                        else -> (1f - (progress - 0.32f) / 0.10f).coerceIn(0f, 1f)
                    }
                    val pulseLocal = ((progress % 0.17f) / 0.17f)
                    val tapPhase = ((progress - 0.16f) / 0.14f).coerceIn(0f, 1f)

                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .alpha(sceneAlpha)
                            .padding(top = 24.dp, bottom = 10.dp),
                        verticalArrangement = Arrangement.SpaceBetween,
                    ) {
                        // Subtle Spotify playlist / home list area
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .padding(horizontal = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(38.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(
                                            Brush.linearGradient(
                                                listOf(Color(0xFF1F5F42), Color(0xFF183459)),
                                            ),
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.MusicNote,
                                        contentDescription = null,
                                        tint = Color.White.copy(alpha = 0.8f),
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                    Box(
                                        modifier = Modifier
                                            .size(width = 110.dp, height = 9.dp)
                                            .clip(CircleShape)
                                            .background(Color.White.copy(alpha = 0.82f)),
                                    )
                                    Box(
                                        modifier = Modifier
                                            .size(width = 72.dp, height = 7.dp)
                                            .clip(CircleShape)
                                            .background(Color.White.copy(alpha = 0.30f)),
                                    )
                                }
                            }

                            Spacer(Modifier.height(2.dp))

                            repeat(3) { rowIdx ->
                                val active = rowIdx == 0
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(28.dp)
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(
                                                if (active) Color(0xFF285943) else Color.White.copy(alpha = 0.08f),
                                            ),
                                    )
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Box(
                                            modifier = Modifier
                                                .size(width = if (active) 96.dp else 118.dp, height = 7.dp)
                                                .clip(CircleShape)
                                                .background(
                                                    if (active) SpotifyGreen else Color.White.copy(alpha = 0.45f),
                                                ),
                                        )
                                        Box(
                                            modifier = Modifier
                                                .size(width = if (active) 68.dp else 80.dp, height = 6.dp)
                                                .clip(CircleShape)
                                                .background(Color.White.copy(alpha = 0.22f)),
                                        )
                                    }
                                }
                            }
                        }

                        // Spotify mini-player bar (Connect icon sits immediately left of green tick + Pause)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color(0xFF1F352B)),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 8.dp, end = 6.dp, top = 6.dp, bottom = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(30.dp)
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(
                                                Brush.linearGradient(
                                                    listOf(Color(0xFF2F6F52), Color(0xFF1A3150)),
                                                ),
                                            ),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            Icons.Rounded.MusicNote,
                                            contentDescription = null,
                                            tint = Color.White.copy(alpha = 0.8f),
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth(0.75f)
                                                .height(7.dp)
                                                .clip(CircleShape)
                                                .background(Color.White.copy(alpha = 0.9f)),
                                        )
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth(0.48f)
                                                .height(6.dp)
                                                .clip(CircleShape)
                                                .background(Color.White.copy(alpha = 0.45f)),
                                        )
                                    }

                                    // Right controls: [Connect (highlighted!)] [Green Tick] [Pause]
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier.size(38.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(34.dp)
                                                    .scale(0.85f + pulseLocal * 0.55f)
                                                    .alpha((1f - pulseLocal) * 0.9f)
                                                    .clip(CircleShape)
                                                    .border(2.dp, SpotifyGreen, CircleShape),
                                            )
                                            Box(
                                                modifier = Modifier
                                                    .size(28.dp)
                                                    .clip(CircleShape)
                                                    .background(SpotifyGreen.copy(alpha = 0.24f)),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.SpeakerGroup,
                                                    contentDescription = null,
                                                    tint = SpotifyGreen,
                                                    modifier = Modifier.size(17.dp),
                                                )
                                            }
                                            if (progress > 0.16f && progress < 0.32f) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(20.dp)
                                                        .scale(1.25f - tapPhase * 0.45f)
                                                        .alpha(sin(tapPhase * PI).toFloat().coerceIn(0f, 1f))
                                                        .clip(CircleShape)
                                                        .background(Color.White.copy(alpha = 0.6f)),
                                                )
                                            }
                                        }
                                        Icon(
                                            imageVector = Icons.Rounded.CheckCircle,
                                            contentDescription = null,
                                            tint = SpotifyGreen,
                                            modifier = Modifier.size(19.dp),
                                        )
                                        Spacer(Modifier.width(2.dp))
                                        Icon(
                                            imageVector = Icons.Rounded.Pause,
                                            contentDescription = null,
                                            tint = Color.White,
                                            modifier = Modifier.size(21.dp),
                                        )
                                    }
                                }

                                // Thin progress line along the bottom edge of mini-player
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.BottomStart)
                                        .fillMaxWidth()
                                        .height(2.dp)
                                        .background(Color.White.copy(alpha = 0.16f)),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth(0.42f)
                                            .height(2.dp)
                                            .background(Color.White.copy(alpha = 0.9f)),
                                    )
                                }
                            }

                            // Subtle bottom navigation bar
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 24.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    Icons.Rounded.Home,
                                    contentDescription = null,
                                    tint = Color.White.copy(alpha = 0.7f),
                                    modifier = Modifier.size(17.dp),
                                )
                                Icon(
                                    Icons.Rounded.Search,
                                    contentDescription = null,
                                    tint = Color.White.copy(alpha = 0.35f),
                                    modifier = Modifier.size(17.dp),
                                )
                                Icon(
                                    Icons.Rounded.LibraryMusic,
                                    contentDescription = null,
                                    tint = Color.White.copy(alpha = 0.35f),
                                    modifier = Modifier.size(17.dp),
                                )
                            }
                        }
                    }
                }

                // Scene 1: Spotify "Connect" bottom sheet sliding up and tapping deviceName
                if (progress in 0.30f..0.76f) {
                    val slideIn = ((progress - 0.30f) / 0.10f).coerceIn(0f, 1f)
                    val easedIn = 1f - (1f - slideIn) * (1f - slideIn) * (1f - slideIn)
                    val fadeOutVal = if (progress > 0.68f) (1f - (progress - 0.68f) / 0.08f).coerceIn(0f, 1f) else 1f
                    val selected = progress >= 0.52f
                    val tapLocal = ((progress - 0.46f) / 0.14f).coerceIn(0f, 1f)

                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .alpha(fadeOutVal),
                        contentAlignment = Alignment.BottomCenter,
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .offset { IntOffset(0, ((1f - easedIn) * 260f).roundToInt()) }
                                .clip(RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp))
                                .background(Color(0xFF1D1F22))
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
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
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                color = TextPrimary,
                            )

                            // "This phone" row
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(Color.White.copy(alpha = if (selected) 0.03f else 0.09f))
                                    .padding(horizontal = 12.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    Icons.Rounded.Smartphone,
                                    contentDescription = null,
                                    tint = if (selected) TextSecondary else SpotifyGreen,
                                    modifier = Modifier.size(19.dp),
                                )
                                Text(
                                    text = stringResource(R.string.guide_this_phone),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (selected) TextSecondary else SpotifyGreen,
                                    fontWeight = FontWeight.Medium,
                                )
                            }

                            // Dimmed dummy speaker row
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    Icons.Rounded.Tv,
                                    contentDescription = null,
                                    tint = Color.White.copy(alpha = 0.28f),
                                    modifier = Modifier.size(19.dp),
                                )
                                Text(
                                    text = stringResource(R.string.guide_other_speaker),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Color.White.copy(alpha = 0.35f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }

                            // User's real Spoticast device row (gets tapped!)
                            Box(modifier = Modifier.fillMaxWidth()) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(
                                            if (selected) SpotifyGreen.copy(alpha = 0.20f)
                                            else Color.White.copy(alpha = 0.05f),
                                        )
                                        .border(
                                            width = if (selected) 1.5.dp else 1.dp,
                                            color = if (selected) SpotifyGreen else SpotifyGreen.copy(alpha = 0.38f),
                                            shape = RoundedCornerShape(14.dp),
                                        )
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Icon(
                                        Icons.Rounded.Speaker,
                                        contentDescription = null,
                                        tint = if (selected) SpotifyGreen else Color.White,
                                        modifier = Modifier.size(20.dp),
                                    )
                                    Text(
                                        text = cleanName,
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = if (selected) SpotifyGreen else TextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (selected) {
                                        Icon(
                                            Icons.Rounded.CheckCircle,
                                            contentDescription = null,
                                            tint = SpotifyGreen,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }

                                // Tap dot on the row
                                if (progress in 0.46f..0.62f) {
                                    val rippleAlpha = sin(tapLocal * PI).toFloat().coerceIn(0f, 1f)
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.CenterEnd)
                                            .padding(end = 26.dp)
                                            .size(26.dp)
                                            .scale(0.65f + tapLocal * 0.65f)
                                            .alpha(rippleAlpha)
                                            .clip(CircleShape)
                                            .background(SpotifyGreen.copy(alpha = 0.7f)),
                                    )
                                }
                            }
                        }
                    }
                }

                // Scene 2: Connected confirmation with equalizer animation
                if (progress >= 0.66f) {
                    val alphaIn = ((progress - 0.66f) / 0.10f).coerceIn(0f, 1f)
                    val fadeEnd = if (progress > 0.94f) (1f - (progress - 0.94f) / 0.06f).coerceIn(0f, 1f) else 1f
                    val ringScale = 0.9f + ((progress - 0.66f) / 0.34f).coerceIn(0f, 1f) * 0.65f
                    val ringAlpha = (1f - ((progress - 0.66f) / 0.34f).coerceIn(0f, 1f)) * 0.55f

                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .alpha(alphaIn * fadeEnd)
                            .padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(84.dp)) {
                            Box(
                                modifier = Modifier
                                    .size(72.dp)
                                    .scale(ringScale)
                                    .alpha(ringAlpha)
                                    .clip(CircleShape)
                                    .border(2.dp, SpotifyGreen, CircleShape),
                            )
                            Box(
                                modifier = Modifier
                                    .size(64.dp)
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(SpotifyGreen.copy(alpha = 0.18f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                // 3 animated equalizer bars
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    verticalAlignment = Alignment.Bottom,
                                    modifier = Modifier.height(28.dp),
                                ) {
                                    listOf(0f, 1.8f, 3.4f).forEach { phaseOffset ->
                                        val frac = (0.35f + 0.65f * ((sin(eqPhase + phaseOffset) + 1f) / 2f))
                                        Box(
                                            modifier = Modifier
                                                .width(6.dp)
                                                .height((26f * frac).dp)
                                                .clip(CircleShape)
                                                .background(SpotifyGreen),
                                        )
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(14.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                tint = SpotifyGreen,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = stringResource(R.string.guide_connected),
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 0.8.sp,
                                ),
                                color = SpotifyGreen,
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = cleanName,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }

            // Step indicator pills
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                repeat(3) { idx ->
                    val w by animateDpAsState(
                        targetValue = if (idx == scene) 22.dp else 7.dp,
                        label = "guide-pill-$idx",
                    )
                    Box(
                        modifier = Modifier
                            .size(width = w, height = 7.dp)
                            .clip(CircleShape)
                            .background(if (idx == scene) SpotifyGreen else Color.White.copy(alpha = 0.22f)),
                    )
                }
            }

            // Localized caption synced to active scene
            AnimatedContent(
                targetState = scene,
                transitionSpec = { fadeIn(tween(260)) togetherWith fadeOut(tween(200)) },
                label = "guide-caption",
            ) { currentScene ->
                val textRes = when (currentScene) {
                    0 -> R.string.guide_step_1
                    1 -> R.string.guide_step_2
                    else -> R.string.guide_step_3
                }
                Text(
                    text = stringResource(textRes, cleanName),
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextPrimary.copy(alpha = 0.90f),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}
