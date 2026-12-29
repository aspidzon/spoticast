package dev.spoticast.app.ui.components

import android.graphics.Rect
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin

private data class CameraOrigin(
    val centerX: Float,
    val centerY: Float,
    val baseRadiusPx: Float,
    val hasPhysicalCutout: Boolean,
)

private fun resolveCameraOrigin(
    view: View,
    canvasWidth: Float,
    canvasHeight: Float,
    fallbackRadiusPx: Float,
): CameraOrigin {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        val cutout = view.rootWindowInsets?.displayCutout
            ?: if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) view.display?.cutout else null
        if (cutout != null) {
            val chosen: Rect? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                cutout.boundingRectTop.takeIf { !it.isEmpty }
                    ?: cutout.boundingRectLeft.takeIf { !it.isEmpty }
                    ?: cutout.boundingRectRight.takeIf { !it.isEmpty }
                    ?: cutout.boundingRectBottom.takeIf { !it.isEmpty }
                    ?: cutout.boundingRects.firstOrNull { !it.isEmpty }
            } else {
                cutout.boundingRects.minByOrNull { it.top }?.takeIf { !it.isEmpty }
            }
            if (chosen != null) {
                val cx = chosen.exactCenterX().coerceIn(0f, canvasWidth)
                val cy = chosen.exactCenterY().coerceIn(0f, canvasHeight)
                val r = (max(chosen.width(), chosen.height()) * 0.5f)
                    .coerceAtLeast(fallbackRadiusPx * 0.65f)
                return CameraOrigin(
                    centerX = cx,
                    centerY = cy,
                    baseRadiusPx = r,
                    hasPhysicalCutout = true,
                )
            }
        }
    }
    return CameraOrigin(
        centerX = canvasWidth * 0.5f,
        centerY = 0f,
        baseRadiusPx = fallbackRadiusPx,
        hasPhysicalCutout = false,
    )
}

/**
 * Full-screen non-interactive light wave inspired by iOS 17+ AirDrop / NameDrop:
 * gathers a glowing plasma halo around the exact physical camera punch-hole
 * (via Android's DisplayCutout boundingRects, e.g. top-right on Galaxy S10e or
 * top-center on Galaxy S23), contracts to a bright focal kiss, and detonates a
 * multi-band additive liquid shockwave across the entire display.
 */
@Composable
fun CameraConnectWaveOverlay(
    triggerNonce: Long,
    modifier: Modifier = Modifier,
) {
    if (triggerNonce <= 0L) return

    val view = LocalView.current
    val density = LocalDensity.current
    val fallbackRadiusPx = with(density) { 28.dp.toPx() }
    val minBandWidthPx = with(density) { 120.dp.toPx() }
    val haloRingStrokePx = with(density) { 3.2.dp.toPx() }

    val progress = remember { Animatable(1f) }
    var isRunning by remember { mutableStateOf(false) }

    LaunchedEffect(triggerNonce) {
        isRunning = true
        var firedPeakHaptic = false
        // Soft initial proximity tick when the glow begins gathering at the camera
        runCatching {
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
        progress.snapTo(0f)
        progress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 1950, easing = LinearEasing),
        ) {
            if (!firedPeakHaptic && value >= 0.30f) {
                firedPeakHaptic = true
                runCatching {
                    val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        HapticFeedbackConstants.CONFIRM
                    } else {
                        HapticFeedbackConstants.LONG_PRESS
                    }
                    view.performHapticFeedback(code)
                }
            }
        }
        isRunning = false
    }

    if (!isRunning) return

    val t = progress.value
    val spotifyNeon = Color(0xFF1DDA63)
    val electricMint = Color(0xFFB8FFD8)
    val aquaCyan = Color(0xFF38E8DF)
    val deepEmerald = Color(0xFF0E9F47)

    Canvas(modifier = modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas

        val origin = resolveCameraOrigin(view, w, h, fallbackRadiusPx)
        val center = Offset(origin.centerX, origin.centerY)
        val baseR = origin.baseRadiusPx

        val maxDist = maxOf(
            hypot(origin.centerX, origin.centerY),
            hypot(w - origin.centerX, origin.centerY),
            hypot(origin.centerX, h - origin.centerY),
            hypot(w - origin.centerX, h - origin.centerY),
        ).coerceAtLeast(baseR * 4f)

        // 1) Nearest-edge aurora bleed (builds tension along the camera's edge before burst)
        if (t < 0.76f) {
            val edgeAlpha = if (t < 0.32f) {
                val u = (t / 0.32f).coerceIn(0f, 1f)
                1f - (1f - u).pow(2.4f)
            } else {
                val u = ((t - 0.32f) / 0.44f).coerceIn(0f, 1f)
                (1f - u).pow(1.8f)
            }
            val edgeRadius = (baseR * 5.2f + maxDist * 0.22f * (t / 0.76f)).coerceAtLeast(8f)
            drawCircle(
                brush = Brush.radialGradient(
                    0.00f to electricMint.copy(alpha = 0.52f * edgeAlpha),
                    0.32f to spotifyNeon.copy(alpha = 0.38f * edgeAlpha),
                    0.68f to aquaCyan.copy(alpha = 0.16f * edgeAlpha),
                    1.00f to Color.Transparent,
                    center = center,
                    radius = edgeRadius,
                ),
                radius = edgeRadius,
                center = center,
                blendMode = BlendMode.Plus,
            )
        }

        // 2) Phase 1: Inward pinch-in ring + camera cutout plasma halo (0.00 -> 0.32)
        if (t < 0.36f) {
            val u = (t / 0.32f).coerceIn(0f, 1f)
            val pinchEase = u.pow(1.7f)
            val pinchRadius = (baseR * 3.6f * (1f - pinchEase) + baseR * 1.05f * pinchEase)
                .coerceAtLeast(4f)
            val pinchAlpha = sin(u * PI).toFloat().coerceIn(0f, 1f)
            drawCircle(
                color = electricMint.copy(alpha = 0.75f * pinchAlpha),
                radius = pinchRadius,
                center = center,
                style = Stroke(width = haloRingStrokePx * (1.35f - 0.5f * u)),
                blendMode = BlendMode.Plus,
            )
        }

        // 3) Tight luminous ring hugging the camera punch-hole + detonation flash bloom
        if (t < 0.86f) {
            val ringAlpha = when {
                t < 0.28f -> (t / 0.28f).coerceIn(0f, 1f)
                t < 0.40f -> 1f
                else -> (1f - (t - 0.40f) / 0.46f).coerceIn(0f, 1f).pow(1.6f)
            }
            val breathe = if (t < 0.30f) {
                1.02f + 0.22f * (t / 0.30f)
            } else {
                1.24f - 0.16f * ((t - 0.30f) / 0.56f).coerceIn(0f, 1f)
            }
            val cutoutHaloR = (baseR * 2.1f * breathe).coerceAtLeast(6f)
            drawCircle(
                brush = Brush.radialGradient(
                    0.00f to Color.White.copy(alpha = 0.85f * ringAlpha),
                    0.42f to electricMint.copy(alpha = 0.70f * ringAlpha),
                    0.74f to spotifyNeon.copy(alpha = 0.35f * ringAlpha),
                    1.00f to Color.Transparent,
                    center = center,
                    radius = cutoutHaloR,
                ),
                radius = cutoutHaloR,
                center = center,
                blendMode = BlendMode.Plus,
            )
            drawCircle(
                color = Color.White.copy(alpha = 0.80f * ringAlpha),
                radius = (baseR * 1.12f * breathe).coerceAtLeast(3f),
                center = center,
                style = Stroke(width = haloRingStrokePx),
                blendMode = BlendMode.Plus,
            )
        }

        // 4) Phase 2: Primary iOS NameDrop liquid refractive shockwave (0.28 -> 1.00)
        if (t >= 0.28f) {
            val u = ((t - 0.28f) / 0.72f).coerceIn(0f, 1f)
            // Fast liquid launch, silky deceleration across the screen
            val waveEase = 1f - (1f - u).pow(2.55f)
            val outerR = (baseR * 1.1f + (maxDist * 1.22f - baseR) * waveEase).coerceAtLeast(12f)
            val bandPx = max(minBandWidthPx, outerR * 0.30f)
            val innerStop = ((outerR - bandPx) / outerR).coerceIn(0f, 0.90f)
            val span = (1f - innerStop).coerceAtLeast(0.08f)

            val waveFade = when {
                u < 0.08f -> (u / 0.08f).coerceIn(0f, 1f)
                u < 0.55f -> 1f
                else -> (1f - (u - 0.55f) / 0.45f).coerceIn(0f, 1f).pow(1.45f)
            }

            val s1 = (innerStop + span * 0.25f).coerceIn(0.01f, 0.95f)
            val s2 = (innerStop + span * 0.62f).coerceIn(s1 + 0.01f, 0.97f)
            val s3 = (innerStop + span * 0.84f).coerceIn(s2 + 0.01f, 0.985f)
            val s4 = (innerStop + span * 0.94f).coerceIn(s3 + 0.005f, 0.995f)

            drawCircle(
                brush = Brush.radialGradient(
                    0.00f to Color.Transparent,
                    innerStop to Color.Transparent,
                    s1 to aquaCyan.copy(alpha = 0.18f * waveFade),
                    s2 to spotifyNeon.copy(alpha = 0.46f * waveFade),
                    s3 to electricMint.copy(alpha = 0.66f * waveFade),
                    s4 to Color.White.copy(alpha = 0.54f * waveFade),
                    1.00f to Color.Transparent,
                    center = center,
                    radius = outerR,
                ),
                radius = outerR,
                center = center,
                blendMode = BlendMode.Plus,
            )
        }

        // 5) Secondary harmonic trailing ripple + warm emerald ambient sweep (0.38 -> 1.00)
        if (t >= 0.38f) {
            val u2 = ((t - 0.38f) / 0.62f).coerceIn(0f, 1f)
            val ease2 = 1f - (1f - u2).pow(2.2f)
            val r2 = (baseR * 1.1f + (maxDist * 1.04f - baseR) * ease2).coerceAtLeast(12f)
            val band2 = max(minBandWidthPx * 0.8f, r2 * 0.24f)
            val inner2 = ((r2 - band2) / r2).coerceIn(0f, 0.90f)
            val span2 = (1f - inner2).coerceAtLeast(0.08f)
            val fade2 = sin(u2 * PI).toFloat().coerceIn(0f, 1f) * 0.72f

            val m1 = (inner2 + span2 * 0.45f).coerceIn(0.01f, 0.96f)
            val m2 = (inner2 + span2 * 0.82f).coerceIn(m1 + 0.01f, 0.99f)

            drawCircle(
                brush = Brush.radialGradient(
                    0.00f to deepEmerald.copy(alpha = 0.11f * fade2),
                    inner2 to deepEmerald.copy(alpha = 0.06f * fade2),
                    m1 to spotifyNeon.copy(alpha = 0.26f * fade2),
                    m2 to aquaCyan.copy(alpha = 0.32f * fade2),
                    1.00f to Color.Transparent,
                    center = center,
                    radius = r2,
                ),
                radius = r2,
                center = center,
                blendMode = BlendMode.Plus,
            )
        }
    }
}
