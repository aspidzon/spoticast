package dev.spoticast.app.ui.components

import android.graphics.Bitmap
import android.os.Build
import android.os.SystemClock
import android.view.View
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.spoticast.app.ui.theme.VoidBlack
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Provided by MainActivity so safe-area calculation knows whether system bars are
 * permanently hidden (immersive fullscreen) or permanently visible.
 */
val LocalFullscreenImmersive = compositionLocalOf { true }

data class CutoutSafePadding(
    val left: Dp,
    val top: Dp,
    val right: Dp,
    val bottom: Dp,
)

/**
 * Computes physical edge padding that leaves an exact 1:1 symmetric margin around the
 * hardware camera cutout ONLY on the physical screen edge where the camera currently sits:
 *  - Portrait (camera at top): top = rect.bottom + rect.top (equal space above & below camera).
 *  - Landscape 90° CCW (camera at left): left = rect.right + rect.left, top = defaultVertical.
 *  - Landscape 90° CW (camera at right): right = (winW - rect.left) + (winW - rect.right), top = defaultVertical.
 *
 * When immersive fullscreen is enabled, hidden status/navigation bars add 0 px so landscape
 * never suffers a phantom top/bottom margin.
 */
@Composable
fun rememberSpoticastSafePadding(
    defaultHorizontal: Dp = 20.dp,
    defaultVertical: Dp = 12.dp,
): CutoutSafePadding {
    val view = LocalView.current
    val density = LocalDensity.current
    val config = LocalConfiguration.current
    val immersive = LocalFullscreenImmersive.current

    // Read Compose WindowInsets getters so snapshot state automatically invalidates on
    // every orientation change (including 90° CCW <-> 90° CW landscape flips).
    val cutoutInsets = WindowInsets.displayCutout
    val cLeft = cutoutInsets.getLeft(density, LayoutDirection.Ltr)
    val cTop = cutoutInsets.getTop(density)
    val cRight = cutoutInsets.getRight(density, LayoutDirection.Ltr)
    val cBottom = cutoutInsets.getBottom(density)

    val statusTop = if (!immersive) WindowInsets.statusBars.getTop(density) else 0
    val navLeft = if (!immersive) WindowInsets.navigationBars.getLeft(density, LayoutDirection.Ltr) else 0
    val navRight = if (!immersive) WindowInsets.navigationBars.getRight(density, LayoutDirection.Ltr) else 0
    val navBottom = if (!immersive) WindowInsets.navigationBars.getBottom(density) else 0

    var layoutTick by remember { mutableIntStateOf(0) }
    DisposableEffect(view) {
        val listener = View.OnLayoutChangeListener { _, l, t, r, b, ol, ot, orr, ob ->
            if ((r - l) != (orr - ol) || (b - t) != (ob - ot)) {
                layoutTick++
            }
        }
        view.addOnLayoutChangeListener(listener)
        onDispose { view.removeOnLayoutChangeListener(listener) }
    }

    return remember(
        cLeft,
        cTop,
        cRight,
        cBottom,
        statusTop,
        navLeft,
        navRight,
        navBottom,
        immersive,
        config.orientation,
        config.screenWidthDp,
        config.screenHeightDp,
        layoutTick,
        density.density,
        defaultHorizontal,
        defaultVertical,
    ) {
        computeSymmetricSafePadding(
            view = view,
            density = density,
            immersive = immersive,
            statusTopPx = statusTop,
            navLeftPx = navLeft,
            navRightPx = navRight,
            navBottomPx = navBottom,
            defaultHorizontal = defaultHorizontal,
            defaultVertical = defaultVertical,
        )
    }
}

private fun computeSymmetricSafePadding(
    view: View,
    density: Density,
    immersive: Boolean,
    statusTopPx: Int,
    navLeftPx: Int,
    navRightPx: Int,
    navBottomPx: Int,
    defaultHorizontal: Dp,
    defaultVertical: Dp,
): CutoutSafePadding {
    val dm = view.resources.displayMetrics
    val winW = if (view.width > 0) view.width else dm.widthPixels
    val winH = if (view.height > 0) view.height else dm.heightPixels
    val minFlushGapPx = with(density) { 8.dp.roundToPx() }

    var cutoutLeftPx = 0
    var cutoutTopPx = 0
    var cutoutRightPx = 0
    var cutoutBottomPx = 0

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        val cutout = view.rootWindowInsets?.displayCutout
            ?: if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) view.display?.cutout else null

        if (cutout != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val topR = cutout.boundingRectTop
                if (!topR.isEmpty) {
                    val edgeGap = topR.top.coerceAtLeast(0)
                    val symGap = if (edgeGap > 0) edgeGap else minFlushGapPx
                    cutoutTopPx = topR.bottom + symGap
                }
                val leftR = cutout.boundingRectLeft
                if (!leftR.isEmpty) {
                    val edgeGap = leftR.left.coerceAtLeast(0)
                    val symGap = if (edgeGap > 0) edgeGap else minFlushGapPx
                    cutoutLeftPx = leftR.right + symGap
                }
                val rightR = cutout.boundingRectRight
                if (!rightR.isEmpty && winW > 0) {
                    val edgeGap = (winW - rightR.right).coerceAtLeast(0)
                    val symGap = if (edgeGap > 0) edgeGap else minFlushGapPx
                    cutoutRightPx = (winW - rightR.left).coerceAtLeast(0) + symGap
                }
                val botR = cutout.boundingRectBottom
                if (!botR.isEmpty && winH > 0) {
                    val edgeGap = (winH - botR.bottom).coerceAtLeast(0)
                    val symGap = if (edgeGap > 0) edgeGap else minFlushGapPx
                    cutoutBottomPx = (winH - botR.top).coerceAtLeast(0) + symGap
                }
            } else {
                for (r in cutout.boundingRects) {
                    if (r.isEmpty) continue
                    val dTop = r.top.coerceAtLeast(0)
                    val dLeft = r.left.coerceAtLeast(0)
                    val dRight = if (winW > 0) (winW - r.right).coerceAtLeast(0) else Int.MAX_VALUE
                    val dBottom = if (winH > 0) (winH - r.bottom).coerceAtLeast(0) else Int.MAX_VALUE
                    when (minOf(dTop, dLeft, dRight, dBottom)) {
                        dTop -> {
                            val symGap = if (dTop > 0) dTop else minFlushGapPx
                            cutoutTopPx = maxOf(cutoutTopPx, r.bottom + symGap)
                        }
                        dLeft -> {
                            val symGap = if (dLeft > 0) dLeft else minFlushGapPx
                            cutoutLeftPx = maxOf(cutoutLeftPx, r.right + symGap)
                        }
                        dRight -> {
                            val symGap = if (dRight > 0) dRight else minFlushGapPx
                            cutoutRightPx = maxOf(cutoutRightPx, (winW - r.left).coerceAtLeast(0) + symGap)
                        }
                        else -> {
                            val symGap = if (dBottom > 0) dBottom else minFlushGapPx
                            cutoutBottomPx = maxOf(cutoutBottomPx, (winH - r.top).coerceAtLeast(0) + symGap)
                        }
                    }
                }
            }
        }
    }

    val defHPx = with(density) { defaultHorizontal.roundToPx() }
    val defVPx = with(density) { defaultVertical.roundToPx() }
    val barExtraPx = with(density) { 6.dp.roundToPx() }

    fun resolveEdge(cutoutPx: Int, barPx: Int, defaultPx: Int): Dp {
        val barCleared = if (!immersive && barPx > 0) barPx + barExtraPx else 0
        val px = if (cutoutPx > 0) {
            maxOf(cutoutPx, barCleared)
        } else {
            maxOf(defaultPx, barCleared)
        }
        return with(density) { px.toDp() }
    }

    return CutoutSafePadding(
        left = resolveEdge(cutoutLeftPx, navLeftPx, defHPx),
        top = resolveEdge(cutoutTopPx, statusTopPx, defVPx),
        right = resolveEdge(cutoutRightPx, navRightPx, defHPx),
        bottom = resolveEdge(cutoutBottomPx, navBottomPx, defVPx),
    )
}

/**
 * Applies physical edge padding respecting only the edge where the camera cutout
 * currently sits (with 1:1 symmetric distance around the camera), using clean
 * [defaultHorizontal] / [defaultVertical] margins on all other edges.
 */
@Composable
fun Modifier.spoticastSafeArea(
    defaultHorizontal: Dp = 20.dp,
    defaultVertical: Dp = 12.dp,
): Modifier {
    val safe = rememberSpoticastSafePadding(defaultHorizontal, defaultVertical)
    return this.absolutePadding(
        left = safe.left,
        top = safe.top,
        right = safe.right,
        bottom = safe.bottom,
    )
}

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
 *  2) Slow 24-second drifting 3-blob radial color mesh (cached brushes, 0 recompositions,
 *     15fps sub-pixel cadence only while playing & visible, 0fps when paused/screensaver/off)
 *  3) Balanced dark cinema scrim for crisp text contrast on any cover art
 */
@Composable
fun AmbientBackdrop(
    coverWash: ImageBitmap?,
    primaryColor: Color,
    secondaryColor: Color,
    accentColor: Color,
    isAnimating: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val bubbleState = LocalBubbleWaveState.current
    // During the 1-frame transparent foreground mesh capture on API 26-32, skip drawing
    // the opaque backdrop so AmbientBackdrop stays live underneath the deformed foreground.
    if (bubbleState.isCapturingMeshForeground) return

    val lifecycleOwner = LocalLifecycleOwner.current
    val density = LocalDensity.current
    val minFeatherPx = with(density) { 170.dp.toPx() }
    val showCoverColors = bubbleState.isRunning || !bubbleState.colorsRetracted

    // Driven at ~15 FPS only when playing & visible (24s cycle = <0.8px/frame on a giant soft glow),
    // and read strictly inside onDrawBehind so AmbientBackdrop never recomposes per frame.
    val phaseState = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(isAnimating, showCoverColors, lifecycleOwner) {
        if (!isAnimating || !showCoverColors) return@LaunchedEffect
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var lastTickMs = SystemClock.uptimeMillis()
            while (true) {
                delay(66L)
                val now = SystemClock.uptimeMillis()
                val dt = (now - lastTickMs).coerceIn(0L, 500L)
                lastTickMs = now
                phaseState.floatValue = (phaseState.floatValue + dt / 24_000f) % 1f
            }
        }
    }

    Box(modifier = modifier.fillMaxSize().clipToBounds().background(VoidBlack)) {
        // Base calm obsidian sheen visible outside the bubble / when colors are retracted
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color(0xFF101318),
                            VoidBlack,
                        ),
                    ),
                ),
        )

        if (showCoverColors) {
            val revealModifier = if (bubbleState.isRunning) {
                Modifier
                    .fillMaxSize()
                    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                    .drawWithContent {
                        drawContent()
                        val reverse = bubbleState.direction == ConnectWaveDirection.OUTGOING
                        val waveT = if (reverse) 1f - bubbleState.progress else bubbleState.progress
                        val presence = bubbleSmoothstep(0.0f, 0.10f, waveT)
                        val r = bubbleState.bubbleRadiusPx.coerceAtLeast(2f)
                        val feather = maxOf(minFeatherPx, r * 0.42f)
                        val innerStop = ((r - feather) / r).coerceIn(0f, 0.78f)
                        val span = (1f - innerStop).coerceAtLeast(0.15f)
                        val mid1 = (innerStop + span * 0.38f).coerceIn(0.01f, 0.94f)
                        val mid2 = (innerStop + span * 0.72f).coerceIn(mid1 + 0.01f, 0.98f)

                        drawRect(
                            brush = Brush.radialGradient(
                                0.00f to Color.White.copy(alpha = presence),
                                innerStop to Color.White.copy(alpha = presence),
                                mid1 to Color.White.copy(alpha = 0.62f * presence),
                                mid2 to Color.White.copy(alpha = 0.20f * presence),
                                1.00f to Color.Transparent,
                                center = Offset(bubbleState.originX, bubbleState.originY),
                                radius = r,
                            ),
                            blendMode = BlendMode.DstIn,
                        )
                    }
            } else {
                Modifier.fillMaxSize()
            }

            Box(modifier = revealModifier) {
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

                // Layer 2: drifting 3-blob radial color mesh with cached Brush shaders (0 allocs/frame)
                val washPresent = coverWash != null
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .drawWithCache {
                            val w = size.width
                            val h = size.height
                            val diag = hypot(w, h).coerceAtLeast(1f)
                            val unitR = (diag * 0.55f).coerceAtLeast(1f)
                            val meshAlpha = if (washPresent) 0.42f else 0.52f
                            val brush1 = Brush.radialGradient(
                                colors = listOf(primaryColor.copy(alpha = meshAlpha), Color.Transparent),
                                center = Offset.Zero,
                                radius = unitR,
                            )
                            val brush2 = Brush.radialGradient(
                                colors = listOf(secondaryColor.copy(alpha = meshAlpha * 0.95f), Color.Transparent),
                                center = Offset.Zero,
                                radius = unitR,
                            )
                            val brush3 = Brush.radialGradient(
                                colors = listOf(accentColor.copy(alpha = meshAlpha * 0.72f), Color.Transparent),
                                center = Offset.Zero,
                                radius = unitR,
                            )

                            onDrawBehind {
                                if (w == 0f || h == 0f) return@onDrawBehind
                                val phase = phaseState.floatValue

                                fun drawBlob(
                                    brush: Brush,
                                    baseX: Float,
                                    baseY: Float,
                                    baseR: Float,
                                    travelX: Float,
                                    travelY: Float,
                                    travelR: Float,
                                    blobPhase: Float,
                                ) {
                                    val a = sin((phase + blobPhase) * 2.0 * PI).toFloat()
                                    val cx = (baseX + travelX * a) * w
                                    val cy = (baseY + travelY * a) * h
                                    val scaleR = (baseR + travelR * a).coerceAtLeast(0.05f)
                                    withTransform({
                                        translate(cx, cy)
                                        scale(scaleR, scaleR, pivot = Offset.Zero)
                                    }) {
                                        drawCircle(brush = brush, radius = unitR, center = Offset.Zero)
                                    }
                                }

                                drawBlob(brush1, 0.20f, 0.22f, 0.62f, 0.14f, 0.10f, 0.16f, 0.00f)
                                drawBlob(brush2, 0.82f, 0.80f, 0.58f, -0.12f, -0.09f, -0.10f, 0.55f)
                                drawBlob(brush3, 0.52f, 0.48f, 0.50f, -0.10f, 0.10f, 0.18f, 0.30f)
                            }
                        },
                )

                // Layer 3: balanced dark cinema scrim
                val topAlpha = if (washPresent) 0.34f else 0.18f
                val midAlpha = if (washPresent) 0.56f else 0.36f
                val botAlpha = if (washPresent) 0.84f else 0.76f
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
    }
}
