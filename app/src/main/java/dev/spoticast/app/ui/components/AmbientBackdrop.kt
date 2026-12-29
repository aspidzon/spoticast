package dev.spoticast.app.ui.components

import android.graphics.Bitmap
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import dev.spoticast.app.ui.theme.VoidBlack
import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Reserves space for display cutouts (like the Galaxy S10e top-right punch-hole camera),
 * status bars, and navigation bars, plus a small minimum top clearance even when immersive
 * mode hides system bars.
 */
@Composable
fun Modifier.spoticastSafeArea(): Modifier = this
    .windowInsetsPadding(
        WindowInsets.displayCutout
            .union(WindowInsets.statusBars)
            .union(WindowInsets.navigationBars),
    )
    .padding(top = 12.dp)

/**
 * Builds a silky-smooth ambient wash bitmap (inspired by Rusty's ArtworkProcessor):
 * downscales the cover art to 36x36 and runs a fast 2-pass 3x3 box blur directly on
 * the tiny pixel array (< 0.5 ms), working identically on every Android 8.0+ device
 * without RenderScript or API 31+ RenderEffect.
 */
fun createBlurredWashBitmap(source: Bitmap, size: Int = 36): Bitmap {
    val safeSize = size.coerceIn(16, 64)
    val scaled = Bitmap.createScaledBitmap(source, safeSize, safeSize, true)
    val argb = scaled.copy(Bitmap.Config.ARGB_8888, true)
    if (scaled !== source && scaled !== argb) scaled.recycle()

    val pixels = IntArray(safeSize * safeSize)
    val out = IntArray(safeSize * safeSize)
    argb.getPixels(pixels, 0, safeSize, 0, 0, safeSize, safeSize)

    var src = pixels
    var dst = out
    repeat(2) {
        for (y in 0 until safeSize) {
            for (x in 0 until safeSize) {
                var r = 0
                var g = 0
                var b = 0
                var count = 0
                for (dy in -1..1) {
                    val ny = (y + dy).coerceIn(0, safeSize - 1)
                    val rowOffset = ny * safeSize
                    for (dx in -1..1) {
                        val nx = (x + dx).coerceIn(0, safeSize - 1)
                        val c = src[rowOffset + nx]
                        r += (c shr 16) and 0xFF
                        g += (c shr 8) and 0xFF
                        b += c and 0xFF
                        count++
                    }
                }
                dst[y * safeSize + x] = (0xFF shl 24) or
                    ((r / count) shl 16) or
                    ((g / count) shl 8) or
                    (b / count)
            }
        }
        val tmp = src
        src = dst
        dst = tmp
    }

    argb.setPixels(src, 0, safeSize, 0, 0, safeSize, safeSize)
    return argb
}

/**
 * Full-bleed Rusty-inspired ambient background combining:
 *  1) Heavily downscaled & blurred album art wash with smooth crossfade
 *  2) Slow 24-second drifting 3-blob radial color mesh
 *  3) Balanced dark cinema scrim for crisp text contrast on any cover art
 */
@Composable
fun AmbientBackdrop(
    coverWash: ImageBitmap?,
    primaryColor: Color,
    secondaryColor: Color,
    accentColor: Color,
    modifier: Modifier = Modifier,
) {
    val infinite = rememberInfiniteTransition(label = "ambient-mesh")
    val phase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 24_000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "mesh-phase",
    )

    Box(modifier = modifier.fillMaxSize().background(VoidBlack)) {
        // Layer 1: crossfaded blurred cover-art wash (scaled up to avoid edge vignetting)
        Crossfade(
            targetState = coverWash,
            animationSpec = tween(durationMillis = 900),
            label = "cover-wash",
        ) { wash ->
            if (wash != null) {
                Image(
                    bitmap = wash,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .scale(1.18f),
                )
            }
        }

        // Layer 2: drifting 3-blob radial color mesh (inspired by Rusty's AmbientMeshView)
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            if (w == 0f || h == 0f) return@Canvas
            val diag = hypot(w, h)

            fun drawBlob(
                color: Color,
                baseX: Float,
                baseY: Float,
                baseR: Float,
                travelX: Float,
                travelY: Float,
                travelR: Float,
                blobPhase: Float,
                alpha: Float,
            ) {
                val a = sin((phase + blobPhase) * 2.0 * PI).toFloat()
                val cx = (baseX + travelX * a) * w
                val cy = (baseY + travelY * a) * h
                val r = ((baseR + travelR * a) * diag * 0.55f).coerceAtLeast(1f)
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(color.copy(alpha = alpha), Color.Transparent),
                        center = Offset(cx, cy),
                        radius = r,
                    ),
                    center = Offset(cx, cy),
                    radius = r,
                )
            }

            val washPresent = coverWash != null
            val meshAlpha = if (washPresent) 0.42f else 0.52f
            drawBlob(primaryColor, 0.20f, 0.22f, 0.62f, 0.14f, 0.10f, 0.16f, 0.00f, meshAlpha)
            drawBlob(secondaryColor, 0.82f, 0.80f, 0.58f, -0.12f, -0.09f, -0.10f, 0.55f, meshAlpha * 0.95f)
            drawBlob(accentColor, 0.52f, 0.48f, 0.50f, -0.10f, 0.10f, 0.18f, 0.30f, meshAlpha * 0.72f)
        }

        // Layer 3: balanced dark cinema scrim
        val topAlpha = if (coverWash != null) 0.34f else 0.18f
        val midAlpha = if (coverWash != null) 0.56f else 0.36f
        val botAlpha = if (coverWash != null) 0.84f else 0.76f
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            VoidBlack.copy(alpha = topAlpha),
                            VoidBlack.copy(alpha = midAlpha),
                            VoidBlack.copy(alpha = botAlpha),
                        ),
                    ),
                ),
        )
    }
}
