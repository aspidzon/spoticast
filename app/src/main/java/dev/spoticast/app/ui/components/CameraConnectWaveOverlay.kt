package dev.spoticast.app.ui.components

import android.graphics.Rect
import android.graphics.RenderEffect as AndroidRenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.view.HapticFeedbackConstants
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
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.exp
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

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private object Api33AirDropShader {
    private const val AGSL_SOURCE = """
        uniform shader content;
        uniform float2 resolution;
        uniform float2 origin;
        uniform float progress;
        uniform float baseRadius;
        uniform float maxRadius;

        half4 main(float2 fragCoord) {
            float2 toPixel = fragCoord - origin;
            float dist = length(toPixel);
            float2 dir = dist > 0.001 ? (toPixel / dist) : float2(0.0, 1.0);

            // Phase 1: magnetic swell gathering around the camera punch-hole (0.00 -> 0.36)
            float chargeIn = smoothstep(0.0, 0.26, progress);
            float chargeOut = 1.0 - smoothstep(0.26, 0.54, progress);
            float charge = chargeIn * chargeOut;
            float nearFalloff = exp(-dist / max(baseRadius * 5.0, 190.0));

            // Phase 2: liquid refractive lens bulge sweeping across the whole UI (0.20 -> 1.00)
            float u = clamp((progress - 0.20) / 0.80, 0.0, 1.0);
            float invU = max(1.0 - u, 0.0001);
            float waveEase = 1.0 - pow(invU, 2.35);
            float waveR = mix(baseRadius * 0.85, maxRadius * 1.18, waveEase);
            float bandWidth = max(resolution.x, resolution.y) * 0.17;
            float delta = (dist - waveR) / bandWidth;
            float bell = exp(-delta * delta * 2.2);

            float fadeIn = smoothstep(0.0, 0.07, u);
            float fadeOutBase = max(1.0 - smoothstep(0.42, 1.0, u), 0.0001);
            float waveFade = fadeIn * pow(fadeOutBase, 1.3);
            float waveStrength = bell * waveFade;

            // Radial outward magnification: samples closer to origin so UI elements visibly INFLATE
            float dispPx = (waveStrength * 52.0) + (charge * nearFalloff * 26.0);
            float2 maxCoord = max(resolution - float2(1.0), float2(1.0));
            float2 sampleCoord = clamp(fragCoord - dir * dispPx, float2(0.0), maxCoord);

            // Subtle Apple NameDrop RGB chromatic dispersion along the passing wave crest
            float chromaPx = (waveStrength * 10.5) + (charge * nearFalloff * 4.5);
            float2 rCoord = clamp(sampleCoord - dir * chromaPx, float2(0.0), maxCoord);
            float2 bCoord = clamp(sampleCoord + dir * chromaPx, float2(0.0), maxCoord);

            half4 cR = content.eval(rCoord);
            half4 cG = content.eval(sampleCoord);
            half4 cB = content.eval(bCoord);
            half3 color = half3(cR.r, cG.g, cB.b);

            // Luminous pearlescent-emerald sheen along the bulge crest
            float crestDelta = (dist - waveR) / (bandWidth * 0.44);
            float crest = exp(-crestDelta * crestDelta) * waveFade;
            half3 glowTint = half3(0.48, 1.0, 0.76);
            color += glowTint * half(crest * 0.36 + charge * nearFalloff * 0.30);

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
    ): RenderEffect? {
        if (width <= 1f || height <= 1f) return null
        val shader = shaderObj as? RuntimeShader ?: return null
        return runCatching {
            shader.setFloatUniform("resolution", width, height)
            shader.setFloatUniform("origin", originX, originY)
            shader.setFloatUniform("progress", progress)
            shader.setFloatUniform("baseRadius", baseRadius)
            shader.setFloatUniform("maxRadius", maxRadius)
            AndroidRenderEffect
                .createRuntimeShaderEffect(shader, "content")
                .asComposeRenderEffect()
        }.getOrNull()
    }
}

@RequiresApi(Build.VERSION_CODES.S)
private object Api31GlassBlur {
    fun buildEffect(radiusPx: Float): RenderEffect? {
        if (radiusPx < 0.5f) return null
        return runCatching {
            AndroidRenderEffect
                .createBlurEffect(radiusPx, radiusPx, Shader.TileMode.CLAMP)
                .asComposeRenderEffect()
        }.getOrNull()
    }
}

/**
 * Wraps the entire app UI and performs an iOS 17+ AirDrop / NameDrop proximity surge
 * anchored at the exact physical camera punch-hole whenever [triggerNonce] increments:
 *  - Physically inflates/swells the entire UI outward from the camera's TransformOrigin
 *    with elastic recoil (all Android 8.0+ devices).
 *  - On Android 13+ (API 33+), runs a real-time AGSL RuntimeShader that magnifies/bulges
 *    and chromatically refracts every pixel of the UI as the liquid shockwave sweeps by.
 *  - On Android 12 (API 31-32), adds a brief glass-refraction blur pulse at the burst crest.
 *  - Draws a multi-band additive light wave and camera cutout plasma halo over the top.
 */
@Composable
fun AirDropConnectContainer(
    triggerNonce: Long,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val view = LocalView.current
    val density = LocalDensity.current
    val fallbackRadiusPx = with(density) { 28.dp.toPx() }
    val minBandWidthPx = with(density) { 128.dp.toPx() }
    val haloRingStrokePx = with(density) { 3.2.dp.toPx() }
    val maxBlurPx = with(density) { 4.5.dp.toPx() }

    val progress = remember { Animatable(1f) }
    var isRunning by remember { mutableStateOf(false) }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }

    val agslShader: Any? = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Api33AirDropShader.createShader()
        } else {
            null
        }
    }

    LaunchedEffect(triggerNonce) {
        if (triggerNonce <= 0L) return@LaunchedEffect
        isRunning = true
        var firedPeakHaptic = false
        runCatching {
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
        progress.snapTo(0f)
        progress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 1900, easing = LinearEasing),
        ) {
            if (!firedPeakHaptic && value >= 0.26f) {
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

    val t = progress.value
    val w = boxSize.width.toFloat()
    val h = boxSize.height.toFloat()

    val origin = if (isRunning && w > 0f && h > 0f) {
        resolveCameraOrigin(view, w, h, fallbackRadiusPx)
    } else {
        null
    }

    // Compute whole-UI physical inflation scale + optional RenderEffect (0 overhead when idle)
    val contentModifier = if (isRunning && origin != null) {
        val normX = (origin.centerX / w).coerceIn(0f, 1f)
        val normY = (origin.centerY / h).coerceIn(0f, 1f)
        val maxDist = maxOf(
            hypot(origin.centerX, origin.centerY),
            hypot(w - origin.centerX, origin.centerY),
            hypot(origin.centerX, h - origin.centerY),
            hypot(w - origin.centerX, h - origin.centerY),
        ).coerceAtLeast(origin.baseRadiusPx * 4f)

        val hasAgsl = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && agslShader != null

        // Elastic inflation surge: builds up around camera, peaks right after detonation,
        // subtly recoils below 1.0, then settles smoothly back to 1.0.
        val peakBoost = if (hasAgsl) 0.048f else 0.082f
        val dInf = (t - 0.34f) / 0.16f
        val inflateBell = exp(-(dInf * dInf))
        val dRec = (t - 0.68f) / 0.13f
        val recoilDip = exp(-(dRec * dRec)) * 0.010f
        val settleEnvelope = (1f - ((t - 0.84f) / 0.16f).coerceIn(0f, 1f))
        val scale = 1f + (inflateBell * peakBoost - recoilDip) * settleEnvelope

        val effect: RenderEffect? = when {
            hasAgsl && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
                Api33AirDropShader.buildEffect(
                    shaderObj = agslShader!!,
                    width = w,
                    height = h,
                    originX = origin.centerX,
                    originY = origin.centerY,
                    progress = t,
                    baseRadius = origin.baseRadiusPx,
                    maxRadius = maxDist,
                )
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
                // Brief refractive glass blur bloom right around the burst crest on Android 12
                val dBlur = (t - 0.32f) / 0.10f
                val blurBell = exp(-(dBlur * dBlur))
                Api31GlassBlur.buildEffect(blurBell * maxBlurPx)
            }
            else -> null
        }

        Modifier
            .fillMaxSize()
            .graphicsLayer {
                transformOrigin = TransformOrigin(normX, normY)
                scaleX = scale
                scaleY = scale
                renderEffect = effect
            }
    } else {
        Modifier.fillMaxSize()
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { boxSize = it },
    ) {
        Box(modifier = contentModifier, content = content)

        if (isRunning && origin != null) {
            val spotifyNeon = Color(0xFF1DDA63)
            val electricMint = Color(0xFFC6FFE0)
            val aquaCyan = Color(0xFF47F0E6)
            val deepEmerald = Color(0xFF0E9F47)

            Canvas(modifier = Modifier.fillMaxSize()) {
                if (size.width <= 0f || size.height <= 0f) return@Canvas
                val center = Offset(origin.centerX, origin.centerY)
                val baseR = origin.baseRadiusPx
                val maxDist = maxOf(
                    hypot(origin.centerX, origin.centerY),
                    hypot(size.width - origin.centerX, origin.centerY),
                    hypot(origin.centerX, size.height - origin.centerY),
                    hypot(size.width - origin.centerX, size.height - origin.centerY),
                ).coerceAtLeast(baseR * 4f)

                // 1) Luminous aurora bleed expanding out from the camera edge
                if (t < 0.78f) {
                    val edgeAlpha = if (t < 0.28f) {
                        val u = (t / 0.28f).coerceIn(0f, 1f)
                        1f - (1f - u).pow(2.4f)
                    } else {
                        val u = ((t - 0.28f) / 0.50f).coerceIn(0f, 1f)
                        (1f - u).pow(1.8f)
                    }
                    val edgeRadius = (baseR * 5.6f + maxDist * 0.26f * (t / 0.78f)).coerceAtLeast(8f)
                    drawCircle(
                        brush = Brush.radialGradient(
                            0.00f to Color.White.copy(alpha = 0.52f * edgeAlpha),
                            0.25f to electricMint.copy(alpha = 0.44f * edgeAlpha),
                            0.55f to spotifyNeon.copy(alpha = 0.30f * edgeAlpha),
                            0.82f to aquaCyan.copy(alpha = 0.12f * edgeAlpha),
                            1.00f to Color.Transparent,
                            center = center,
                            radius = edgeRadius,
                        ),
                        radius = edgeRadius,
                        center = center,
                        blendMode = BlendMode.Plus,
                    )
                }

                // 2) Magnetic pinch-in ring focusing into the camera punch-hole (0.00 -> 0.30)
                if (t < 0.32f) {
                    val u = (t / 0.28f).coerceIn(0f, 1f)
                    val pinchEase = u.pow(1.65f)
                    val pinchRadius = (baseR * 3.8f * (1f - pinchEase) + baseR * 1.05f * pinchEase)
                        .coerceAtLeast(4f)
                    val pinchAlpha = sin(u * PI).toFloat().coerceIn(0f, 1f)
                    drawCircle(
                        color = electricMint.copy(alpha = 0.72f * pinchAlpha),
                        radius = pinchRadius,
                        center = center,
                        style = Stroke(width = haloRingStrokePx * (1.4f - 0.55f * u)),
                        blendMode = BlendMode.Plus,
                    )
                }

                // 3) Tight luminous ring hugging the camera punch-hole + soft flash bloom
                if (t < 0.84f) {
                    val ringAlpha = when {
                        t < 0.24f -> (t / 0.24f).coerceIn(0f, 1f)
                        t < 0.38f -> 1f
                        else -> (1f - (t - 0.38f) / 0.46f).coerceIn(0f, 1f).pow(1.6f)
                    }
                    val breathe = if (t < 0.28f) {
                        1.02f + 0.28f * (t / 0.28f)
                    } else {
                        1.30f - 0.22f * ((t - 0.28f) / 0.56f).coerceIn(0f, 1f)
                    }
                    val cutoutHaloR = (baseR * 2.4f * breathe).coerceAtLeast(6f)
                    drawCircle(
                        brush = Brush.radialGradient(
                            0.00f to Color.White.copy(alpha = 0.90f * ringAlpha),
                            0.42f to electricMint.copy(alpha = 0.68f * ringAlpha),
                            0.74f to spotifyNeon.copy(alpha = 0.34f * ringAlpha),
                            1.00f to Color.Transparent,
                            center = center,
                            radius = cutoutHaloR,
                        ),
                        radius = cutoutHaloR,
                        center = center,
                        blendMode = BlendMode.Plus,
                    )
                    drawCircle(
                        color = Color.White.copy(alpha = 0.85f * ringAlpha),
                        radius = (baseR * 1.12f * breathe).coerceAtLeast(3f),
                        center = center,
                        style = Stroke(width = haloRingStrokePx),
                        blendMode = BlendMode.Plus,
                    )
                }

                // 4) Primary volumetric shockwave crest synced with the UI inflation surge (0.20 -> 1.00)
                if (t >= 0.20f) {
                    val u = ((t - 0.20f) / 0.80f).coerceIn(0f, 1f)
                    val waveEase = 1f - (1f - u).pow(2.35f)
                    val outerR = (baseR * 1.1f + (maxDist * 1.24f - baseR) * waveEase).coerceAtLeast(12f)
                    val bandPx = max(minBandWidthPx, outerR * 0.34f)
                    val innerStop = ((outerR - bandPx) / outerR).coerceIn(0f, 0.88f)
                    val span = (1f - innerStop).coerceAtLeast(0.08f)

                    val waveFade = when {
                        u < 0.08f -> (u / 0.08f).coerceIn(0f, 1f)
                        u < 0.48f -> 1f
                        else -> (1f - (u - 0.48f) / 0.52f).coerceIn(0f, 1f).pow(1.4f)
                    }

                    val s1 = (innerStop + span * 0.22f).coerceIn(0.01f, 0.95f)
                    val s2 = (innerStop + span * 0.58f).coerceIn(s1 + 0.01f, 0.97f)
                    val s3 = (innerStop + span * 0.82f).coerceIn(s2 + 0.01f, 0.985f)
                    val s4 = (innerStop + span * 0.93f).coerceIn(s3 + 0.005f, 0.995f)

                    drawCircle(
                        brush = Brush.radialGradient(
                            0.00f to Color.Transparent,
                            innerStop to Color.Transparent,
                            s1 to aquaCyan.copy(alpha = 0.20f * waveFade),
                            s2 to spotifyNeon.copy(alpha = 0.42f * waveFade),
                            s3 to electricMint.copy(alpha = 0.56f * waveFade),
                            s4 to Color.White.copy(alpha = 0.46f * waveFade),
                            1.00f to Color.Transparent,
                            center = center,
                            radius = outerR,
                        ),
                        radius = outerR,
                        center = center,
                        blendMode = BlendMode.Plus,
                    )
                }

                // 5) Secondary trailing harmonic wave (0.34 -> 1.00)
                if (t >= 0.34f) {
                    val u2 = ((t - 0.34f) / 0.66f).coerceIn(0f, 1f)
                    val ease2 = 1f - (1f - u2).pow(2.15f)
                    val r2 = (baseR * 1.1f + (maxDist * 1.06f - baseR) * ease2).coerceAtLeast(12f)
                    val band2 = max(minBandWidthPx * 0.78f, r2 * 0.26f)
                    val inner2 = ((r2 - band2) / r2).coerceIn(0f, 0.88f)
                    val span2 = (1f - inner2).coerceAtLeast(0.08f)
                    val fade2 = sin(u2 * PI).toFloat().coerceIn(0f, 1f) * 0.62f

                    val m1 = (inner2 + span2 * 0.45f).coerceIn(0.01f, 0.96f)
                    val m2 = (inner2 + span2 * 0.82f).coerceIn(m1 + 0.01f, 0.99f)

                    drawCircle(
                        brush = Brush.radialGradient(
                            0.00f to deepEmerald.copy(alpha = 0.10f * fade2),
                            inner2 to deepEmerald.copy(alpha = 0.05f * fade2),
                            m1 to spotifyNeon.copy(alpha = 0.22f * fade2),
                            m2 to aquaCyan.copy(alpha = 0.28f * fade2),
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
    }
}
