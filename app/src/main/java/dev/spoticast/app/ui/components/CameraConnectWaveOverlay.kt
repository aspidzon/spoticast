package dev.spoticast.app.ui.components

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RenderEffect as AndroidRenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import android.view.View
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

enum class ConnectWaveDirection {
    INCOMING,
    OUTGOING,
}

data class ConnectWaveEvent(
    val nonce: Long = 0L,
    val direction: ConnectWaveDirection = ConnectWaveDirection.INCOMING,
    val playFeedbackLocally: Boolean = false,
)

/**
 * Live state of the camera-origin bubble wave shared with [AmbientBackdrop] and
 * [NowPlayingScreen] so cover wash, palette blobs, and accent tints physically
 * enter and leave inside the expanding/retracting bubble.
 */
data class BubbleWaveState(
    val isRunning: Boolean = false,
    val direction: ConnectWaveDirection = ConnectWaveDirection.INCOMING,
    val progress: Float = 1f,
    val originX: Float = 0f,
    val originY: Float = 0f,
    val bubbleRadiusPx: Float = 0f,
    val maxRadiusPx: Float = 1f,
    val colorsRetracted: Boolean = false,
    val isCapturingMeshForeground: Boolean = false,
    val hideLiveForegroundForMesh: Boolean = false,
)

val LocalBubbleWaveState = compositionLocalOf { BubbleWaveState() }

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

internal fun bubbleSmoothstep(edge0: Float, edge1: Float, x: Float): Float {
    if (edge1 <= edge0) return if (x >= edge1) 1f else 0f
    val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

private fun computeBubbleRadiusPx(
    baseRadius: Float,
    maxRadius: Float,
    progress: Float,
    reverse: Boolean,
): Float {
    val u = progress.coerceIn(0f, 1f)
    val waveT = if (reverse) 1f - u else u
    val radiusEase = 1f - (1f - waveT).pow(1.85f)
    return (baseRadius * 1.15f + (maxRadius * 1.36f - baseRadius) * radiusEase)
        .coerceAtLeast(baseRadius * 1.15f)
}

/**
 * Shared spherical soap-bubble displacement formula used identically by both the
 * API 33+ AGSL RuntimeShader and the API 26-32 hardware drawBitmapMesh renderer.
 */
private fun computeBubbleDisplacementPx(
    px: Float,
    py: Float,
    w: Float,
    h: Float,
    originX: Float,
    originY: Float,
    progress: Float,
    baseRadius: Float,
    maxRadius: Float,
    reverse: Boolean,
): Float {
    val dx = px - originX
    val dy = py - originY
    val dist = hypot(dx, dy)
    if (dist < 0.001f) return 0f

    val minDim = min(w, h).coerceAtLeast(1f)
    val u = progress.coerceIn(0f, 1f)
    val bubbleR = computeBubbleRadiusPx(baseRadius, maxRadius, u, reverse)

    val fadeIn = bubbleSmoothstep(0.0f, 0.14f, u)
    val fadeOut = (1f - bubbleSmoothstep(0.68f, 1.0f, u)).pow(1.35f)
    val env = fadeIn * fadeOut
    if (env <= 0.0005f) return 0f

    val rNorm = dist / bubbleR
    val dome = if (rNorm < 1.18f) {
        val s = sin((rNorm / 1.18f) * PI).toFloat().coerceAtLeast(0f)
        s.pow(1.25f) * (1f - 0.18f * rNorm)
    } else {
        0f
    }

    val rimWidth = max(minDim * 0.24f, bubbleR * 0.30f)
    val rimDelta = (dist - bubbleR * 0.84f) / rimWidth
    val rim = exp(-(rimDelta * rimDelta) * 1.6f)

    val edgeMargin = minDim * 0.09f
    val edgeDist = min(min(px, w - px), min(py, h - py)).coerceAtLeast(0f)
    val edgePin = bubbleSmoothstep(0f, edgeMargin, edgeDist)

    val maxDisp = minDim * 0.165f
    val rawDisp = (dome * 0.72f + rim * 0.44f) * maxDisp * env * edgePin
    return if (reverse) -rawDisp else rawDisp
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private object Api33BubbleShader {
    private const val AGSL_SOURCE = """
        uniform shader content;
        uniform float2 resolution;
        uniform float2 origin;
        uniform float progress;
        uniform float baseRadius;
        uniform float maxRadius;
        uniform float reverseFlag;

        float sstep(float e0, float e1, float x) {
            float t = clamp((x - e0) / max(e1 - e0, 0.0001), 0.0, 1.0);
            return t * t * (3.0 - 2.0 * t);
        }

        half4 main(float2 fragCoord) {
            float2 toPixel = fragCoord - origin;
            float dist = length(toPixel);
            float2 dir = dist > 0.001 ? (toPixel / dist) : float2(0.0, 1.0);

            float minDim = max(min(resolution.x, resolution.y), 1.0);
            float u = clamp(progress, 0.0, 1.0);
            float waveT = mix(u, 1.0 - u, reverseFlag);

            float invW = max(1.0 - waveT, 0.0001);
            float radiusEase = 1.0 - pow(invW, 1.85);
            float bubbleR = max(mix(baseRadius * 1.15, maxRadius * 1.36, radiusEase), baseRadius * 1.15);

            float fadeIn = sstep(0.0, 0.14, u);
            float fadeOutBase = max(1.0 - sstep(0.68, 1.0, u), 0.0001);
            float env = fadeIn * pow(fadeOutBase, 1.35);

            float rNorm = dist / bubbleR;
            float dome = 0.0;
            if (rNorm < 1.18) {
                float s = max(sin((rNorm / 1.18) * 3.14159265), 0.0);
                dome = pow(s, 1.25) * (1.0 - 0.18 * rNorm);
            }

            float rimWidth = max(minDim * 0.24, bubbleR * 0.30);
            float rimDelta = (dist - bubbleR * 0.84) / rimWidth;
            float rim = exp(-(rimDelta * rimDelta) * 1.6);

            float edgeMargin = minDim * 0.09;
            float edgeDist = min(min(fragCoord.x, resolution.x - fragCoord.x),
                                 min(fragCoord.y, resolution.y - fragCoord.y));
            float edgePin = sstep(0.0, edgeMargin, max(edgeDist, 0.0));

            float signDir = mix(1.0, -1.0, reverseFlag);
            float maxDisp = minDim * 0.165;
            float dispPx = (dome * 0.72 + rim * 0.44) * maxDisp * env * edgePin * signDir;

            float2 maxCoord = max(resolution - float2(1.0), float2(1.0));
            float2 sampleCoord = clamp(fragCoord - dir * dispPx, float2(0.0), maxCoord);

            float chromaPx = dispPx * 0.045;
            float2 rCoord = clamp(sampleCoord - dir * chromaPx, float2(0.0), maxCoord);
            float2 bCoord = clamp(sampleCoord + dir * chromaPx, float2(0.0), maxCoord);

            half4 cR = content.eval(rCoord);
            half4 cG = content.eval(sampleCoord);
            half4 cB = content.eval(bCoord);
            half3 color = half3(cR.r, cG.g, cB.b);

            float sheen = (rim * 0.65 + dome * 0.35) * env * edgePin;
            half3 softTint = half3(0.55, 1.0, 0.80);
            color += softTint * half(sheen * 0.11);

            return half4(color, cG.a);
        }
    """

    fun createShader(): Any? = runCatching { RuntimeShader(AGSL_SOURCE) }.getOrNull()

    fun buildEffect(
        shaderObj: Any,
        width: Float,
        height: Float,
        originX: Float,
        originY: Float,
        progress: Float,
        baseRadius: Float,
        maxRadius: Float,
        reverse: Boolean,
    ): RenderEffect? {
        if (width <= 1f || height <= 1f) return null
        val shader = shaderObj as? RuntimeShader ?: return null
        return runCatching {
            shader.setFloatUniform("resolution", width, height)
            shader.setFloatUniform("origin", originX, originY)
            shader.setFloatUniform("progress", progress)
            shader.setFloatUniform("baseRadius", baseRadius)
            shader.setFloatUniform("maxRadius", maxRadius)
            shader.setFloatUniform("reverseFlag", if (reverse) 1f else 0f)
            AndroidRenderEffect
                .createRuntimeShaderEffect(shader, "content")
                .asComposeRenderEffect()
        }.getOrNull()
    }
}

private const val MESH_COLS = 24
private const val MESH_ROWS = 32

private fun fillBubbleMeshVerts(
    verts: FloatArray,
    w: Float,
    h: Float,
    originX: Float,
    originY: Float,
    progress: Float,
    baseRadius: Float,
    maxRadius: Float,
    reverse: Boolean,
) {
    var idx = 0
    for (row in 0..MESH_ROWS) {
        val vFrac = row.toFloat() / MESH_ROWS.toFloat()
        val y = vFrac * h
        val isBorderY = row == 0 || row == MESH_ROWS
        for (col in 0..MESH_COLS) {
            val uFrac = col.toFloat() / MESH_COLS.toFloat()
            val x = uFrac * w
            val isBorderX = col == 0 || col == MESH_COLS

            if (isBorderX || isBorderY) {
                verts[idx++] = x
                verts[idx++] = y
            } else {
                val dx = x - originX
                val dy = y - originY
                val dist = hypot(dx, dy)
                if (dist > 0.001f) {
                    val disp = computeBubbleDisplacementPx(
                        px = x,
                        py = y,
                        w = w,
                        h = h,
                        originX = originX,
                        originY = originY,
                        progress = progress,
                        baseRadius = baseRadius,
                        maxRadius = maxRadius,
                        reverse = reverse,
                    )
                    val nx = dx / dist
                    val ny = dy / dist
                    verts[idx++] = (x + nx * disp).coerceIn(0f, w)
                    verts[idx++] = (y + ny * disp).coerceIn(0f, h)
                } else {
                    verts[idx++] = x
                    verts[idx++] = y
                }
            }
        }
    }
}

@Composable
fun AirDropConnectContainer(
    waveEvent: ConnectWaveEvent,
    isActiveSession: Boolean = true,
    visualRevisionKey: Any? = null,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val density = LocalDensity.current
    val fallbackRadiusPx = with(density) { 28.dp.toPx() }
    val minSoftBandPx = with(density) { 210.dp.toPx() }

    val progress = remember { Animatable(1f) }
    var isRunning by remember { mutableStateOf(false) }
    var activeEvent by remember { mutableStateOf(waveEvent) }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    var colorsRetracted by remember { mutableStateOf(!isActiveSession) }
    var lastCapturedRevisionKey by remember { mutableStateOf<Any?>(null) }

    val agslShader: Any? = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Api33BubbleShader.createShader()
        } else {
            null
        }
    }
    val useAgsl = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && agslShader != null

    // Hardware graphicsLayer used on API 26-32 to snapshot ONLY the transparent foreground UI
    // while AmbientBackdrop stays 100% live underneath with the radial bubble color mask.
    val captureLayer = rememberGraphicsLayer()
    var isCapturingMeshForeground by remember { mutableStateOf(false) }
    var meshSnapshot by remember { mutableStateOf<Bitmap?>(null) }
    val meshVerts = remember(useAgsl) {
        if (useAgsl) null else FloatArray((MESH_COLS + 1) * (MESH_ROWS + 1) * 2)
    }
    val meshPaint = remember(useAgsl) {
        if (useAgsl) null else Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    }

    // Keep background cover colors strictly aligned with whether this device is active:
    // - Active on this device: show cover colors & blur.
    // - Playing on another device (or idle): keep dark neutral backdrop (no cover blur),
    //   with a brief grace window so an outgoing reverse animation never flickers before starting.
    LaunchedEffect(isActiveSession, isRunning) {
        if (!isRunning) {
            if (isActiveSession) {
                colorsRetracted = false
            } else {
                kotlinx.coroutines.delay(120L)
                if (!isRunning && !isActiveSession) {
                    colorsRetracted = true
                }
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            meshSnapshot?.let { runCatching { it.recycle() } }
            meshSnapshot = null
        }
    }

    suspend fun captureForegroundMeshBitmap(): Bitmap? {
        if (useAgsl || boxSize.width <= 0 || boxSize.height <= 0) return null
        isCapturingMeshForeground = true
        // Wait 2 compose frames so AmbientBackdrop hides itself cleanly for the transparent capture
        withFrameNanos { }
        withFrameNanos { }
        val captured = runCatching {
            val raw = captureLayer.toImageBitmap().asAndroidBitmap()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && raw.config == Bitmap.Config.HARDWARE) {
                raw.copy(Bitmap.Config.ARGB_8888, false).also { runCatching { raw.recycle() } }
            } else {
                raw
            }
        }.getOrNull()
        isCapturingMeshForeground = false
        return captured
    }

    // On API 26-32, refresh the foreground mesh ONLY if cover/track UI actually changed mid-animation
    LaunchedEffect(visualRevisionKey) {
        if (!useAgsl && isRunning && visualRevisionKey != lastCapturedRevisionKey &&
            boxSize.width > 0 && boxSize.height > 0
        ) {
            kotlinx.coroutines.delay(110L)
            if (!isRunning) return@LaunchedEffect
            val refreshed = captureForegroundMeshBitmap()
            if (refreshed != null) {
                lastCapturedRevisionKey = visualRevisionKey
                val prev = meshSnapshot
                meshSnapshot = refreshed
                if (prev != null && prev !== refreshed) {
                    runCatching { prev.recycle() }
                }
            }
        }
    }

    LaunchedEffect(waveEvent.nonce) {
        if (waveEvent.nonce <= 0L) return@LaunchedEffect
        val reverse = waveEvent.direction == ConnectWaveDirection.OUTGOING
        val durationMs = if (reverse) {
            ConnectFeedbackEngine.REVERSE_DURATION_MS
        } else {
            ConnectFeedbackEngine.FORWARD_DURATION_MS
        }

        activeEvent = waveEvent
        if (!reverse) {
            colorsRetracted = false
        }

        // On Android 8-12, capture transparent foreground UI so live AmbientBackdrop colors
        // expand/retract smoothly behind the spherically deformed foreground controls.
        if (!useAgsl && boxSize.width > 0 && boxSize.height > 0) {
            lastCapturedRevisionKey = visualRevisionKey
            val captured = captureForegroundMeshBitmap()
            meshSnapshot?.let { prev -> if (prev !== captured) runCatching { prev.recycle() } }
            meshSnapshot = captured
        }

        isRunning = true
        progress.snapTo(0f)

        val feedbackJob = if (waveEvent.playFeedbackLocally) {
            launch { ConnectFeedbackEngine.play(context, reverse = reverse, vibrate = true) }
        } else {
            null
        }

        try {
            progress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = durationMs, easing = LinearEasing),
            )
        } finally {
            feedbackJob?.join()
            isCapturingMeshForeground = false
            isRunning = false
            colorsRetracted = reverse
            meshSnapshot?.let { runCatching { it.recycle() } }
            meshSnapshot = null
        }
    }

    val t = progress.value
    val w = boxSize.width.toFloat()
    val h = boxSize.height.toFloat()
    val reverse = activeEvent.direction == ConnectWaveDirection.OUTGOING

    val origin = if (isRunning && w > 0f && h > 0f) {
        resolveCameraOrigin(view, w, h, fallbackRadiusPx)
    } else {
        null
    }

    val maxDist = if (origin != null) {
        maxOf(
            hypot(origin.centerX, origin.centerY),
            hypot(w - origin.centerX, origin.centerY),
            hypot(origin.centerX, h - origin.centerY),
            hypot(w - origin.centerX, h - origin.centerY),
        ).coerceAtLeast(origin.baseRadiusPx * 4f)
    } else {
        1f
    }

    val liveBubbleRadiusPx = if (isRunning && origin != null) {
        computeBubbleRadiusPx(
            baseRadius = origin.baseRadiusPx,
            maxRadius = maxDist,
            progress = t,
            reverse = reverse,
        )
    } else {
        0f
    }

    val hasLiveMeshOverlay = !useAgsl && isRunning && origin != null &&
        meshSnapshot != null && meshSnapshot?.isRecycled == false && w > 1f && h > 1f

    val bubbleWaveState = if (isRunning || isCapturingMeshForeground) {
        BubbleWaveState(
            isRunning = isRunning,
            direction = activeEvent.direction,
            progress = t,
            originX = origin?.centerX ?: (w * 0.5f),
            originY = origin?.centerY ?: 0f,
            bubbleRadiusPx = liveBubbleRadiusPx,
            maxRadiusPx = maxDist,
            colorsRetracted = colorsRetracted,
            isCapturingMeshForeground = isCapturingMeshForeground,
            hideLiveForegroundForMesh = hasLiveMeshOverlay && !isCapturingMeshForeground,
        )
    } else {
        remember(colorsRetracted) { BubbleWaveState(colorsRetracted = colorsRetracted) }
    }

    val contentModifier = when {
        useAgsl && isRunning && origin != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
            val effect = Api33BubbleShader.buildEffect(
                shaderObj = agslShader!!,
                width = w,
                height = h,
                originX = origin.centerX,
                originY = origin.centerY,
                progress = t,
                baseRadius = origin.baseRadiusPx,
                maxRadius = maxDist,
                reverse = reverse,
            )
            Modifier
                .fillMaxSize()
                .clipToBounds()
                .graphicsLayer {
                    renderEffect = effect
                }
        }
        !useAgsl && isCapturingMeshForeground -> {
            Modifier
                .fillMaxSize()
                .clipToBounds()
                .drawWithContent {
                    captureLayer.record {
                        this@drawWithContent.drawContent()
                    }
                    drawLayer(captureLayer)
                }
        }
        else -> Modifier.fillMaxSize().clipToBounds()
    }

    CompositionLocalProvider(LocalBubbleWaveState provides bubbleWaveState) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .clipToBounds()
                .onSizeChanged { boxSize = it },
        ) {
            Box(modifier = contentModifier, content = content)

            // API 26-32 real-time spherical bubble mesh deformation of the transparent foreground
            // composited right over the live color-sweeping AmbientBackdrop.
            if (hasLiveMeshOverlay) {
                val bmp = meshSnapshot
                val verts = meshVerts
                val paint = meshPaint
                if (bmp != null && verts != null && paint != null) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        fillBubbleMeshVerts(
                            verts = verts,
                            w = size.width,
                            h = size.height,
                            originX = origin.centerX,
                            originY = origin.centerY,
                            progress = t,
                            baseRadius = origin.baseRadiusPx,
                            maxRadius = maxDist,
                            reverse = reverse,
                        )
                        drawIntoCanvas { canvas ->
                            canvas.nativeCanvas.drawBitmapMesh(
                                bmp,
                                MESH_COLS,
                                MESH_ROWS,
                                verts,
                                0,
                                null,
                                0,
                                paint,
                            )
                        }
                    }
                }
            }

            // Ultra-soft diffused atmospheric light mist riding the bubble frontier
            if (isRunning && origin != null) {
                val spotifyNeon = Color(0xFF1DDA63)
                val electricMint = Color(0xFFC6FFE0)
                val aquaCyan = Color(0xFF47F0E6)

                Canvas(modifier = Modifier.fillMaxSize()) {
                    if (size.width <= 0f || size.height <= 0f) return@Canvas
                    val center = Offset(origin.centerX, origin.centerY)
                    val baseR = origin.baseRadiusPx
                    val waveT = if (reverse) 1f - t else t
                    val envFade = bubbleSmoothstep(0.0f, 0.16f, t) *
                        (1f - bubbleSmoothstep(0.62f, 1.0f, t)).pow(1.4f)

                    val glowEnvelope = if (!reverse) {
                        bubbleSmoothstep(0.0f, 0.22f, t) *
                            (1f - bubbleSmoothstep(0.28f, 0.85f, t)).pow(1.5f)
                    } else {
                        bubbleSmoothstep(0.15f, 0.72f, t) *
                            (1f - bubbleSmoothstep(0.76f, 1.0f, t)).pow(1.4f)
                    }

                    if (glowEnvelope > 0.005f) {
                        val auraRadius = (baseR * 6.5f + maxDist * 0.24f * (1f - waveT * 0.35f)).coerceAtLeast(16f)
                        drawCircle(
                            brush = Brush.radialGradient(
                                0.00f to Color.White.copy(alpha = 0.22f * glowEnvelope),
                                0.24f to electricMint.copy(alpha = 0.19f * glowEnvelope),
                                0.52f to spotifyNeon.copy(alpha = 0.12f * glowEnvelope),
                                0.78f to aquaCyan.copy(alpha = 0.05f * glowEnvelope),
                                1.00f to Color.Transparent,
                                center = center,
                                radius = auraRadius,
                            ),
                            radius = auraRadius,
                            center = center,
                            blendMode = BlendMode.Screen,
                        )
                    }

                    val outerR = liveBubbleRadiusPx.coerceAtLeast(24f)
                    val bandPx = max(minSoftBandPx, outerR * 0.54f)
                    val innerStop = ((outerR - bandPx) / outerR).coerceIn(0f, 0.76f)
                    val span = (1f - innerStop).coerceAtLeast(0.18f)

                    val s1 = (innerStop + span * 0.18f).coerceIn(0.01f, 0.90f)
                    val s2 = (innerStop + span * 0.42f).coerceIn(s1 + 0.01f, 0.93f)
                    val s3 = (innerStop + span * 0.62f).coerceIn(s2 + 0.01f, 0.95f)
                    val s4 = (innerStop + span * 0.80f).coerceIn(s3 + 0.01f, 0.98f)

                    if (envFade > 0.005f) {
                        drawCircle(
                            brush = Brush.radialGradient(
                                0.00f to Color.Transparent,
                                innerStop to Color.Transparent,
                                s1 to aquaCyan.copy(alpha = 0.06f * envFade),
                                s2 to spotifyNeon.copy(alpha = 0.16f * envFade),
                                s3 to electricMint.copy(alpha = 0.21f * envFade),
                                s4 to Color.White.copy(alpha = 0.11f * envFade),
                                1.00f to Color.Transparent,
                                center = center,
                                radius = outerR,
                            ),
                            radius = outerR,
                            center = center,
                            blendMode = BlendMode.Screen,
                        )
                    }

                    if (glowEnvelope > 0.005f) {
                        val lensGlowR = (baseR * 2.8f).coerceAtLeast(10f)
                        drawCircle(
                            brush = Brush.radialGradient(
                                0.00f to Color.White.copy(alpha = 0.34f * glowEnvelope),
                                0.38f to electricMint.copy(alpha = 0.20f * glowEnvelope),
                                0.72f to spotifyNeon.copy(alpha = 0.08f * glowEnvelope),
                                1.00f to Color.Transparent,
                                center = center,
                                radius = lensGlowR,
                            ),
                            radius = lensGlowR,
                            center = center,
                            blendMode = BlendMode.Plus,
                        )
                    }
                }
            }
        }
    }
}
