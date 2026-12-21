package app.orubus.exwa.glass

import android.graphics.RuntimeShader
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.orubus.ui.glass.GlassStyle
import app.orubus.ui.glass.liquidGlass
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * ExwaGlass engine (v3.1) - the per-panel backdrop pipeline.
 *
 * WHY THIS EXISTS: orubus-ui v0.3.0 sets a different RenderEffect on ONE
 * shared GraphicsLayer for every panel and resets it to null in `finally`.
 * Android reads RenderNode properties when the frame syncs (after the whole
 * draw pass), so the effect was already null and every panel drew the raw
 * upscaled backdrop - glass that "does nothing". Here every panel owns its
 * OWN layer: it records a slice of the shared backdrop and keeps its own
 * RenderEffect permanently, so each panel really gets blur + AGSL refraction.
 *
 * v3.1 OPTICS: the lens core is ported from Kyant0/backdrop v2.0.0 (the
 * engine BitChord vendors) — rounded-rect SDF refraction, depth-tipped
 * gradient, and the seven-tap spectral dispersion with corner-weighted
 * intensity that gives the iOS-26 prism edge, plus their directional
 * highlight. Exwa extras stay: rim-weighted wobble, adaptive contrast, saturation,
 * hairline rim, top inner shadow, grain.
 *
 * Tiers: API 33+ full AGSL, API 31+ backdrop blur, earlier versions use
 * the library's drawn frost. A shader failure falls back to blur.
 */
internal class ExwaGlassState(val layer: GraphicsLayer, private val owner: android.view.View, private val independentBackdrop: Boolean = false) {
    // A cached descendant may be recorded independently AFTER the capture
    // pass. Referring back to the capture from that node creates a cycle in
    // RenderThread.prepareTree, which cannot be caught by Kotlin. Only the
    // real output canvas and independent windows may consume the backdrop.
    var captureCanvas: android.graphics.Canvas? = null
    var foregroundCanvas: android.graphics.Canvas? = null
    fun canSample(view: android.view.View, target: android.graphics.Canvas): Boolean {
        if (recording || layer.isReleased || !target.isHardwareAccelerated) return false
        // Only CallGlassScene provides a sibling-only layer. It cannot contain
        // the scrolling controls, even when they have separate RenderNodes.
        if (independentBackdrop && owner === view) return true
        if (foregroundCanvas === target) return true
        val token = owner.windowToken ?: return false
        val other = view.windowToken ?: return false
        return token != other && owner.rootView !== view.rootView
    }
    @Volatile var recording: Boolean = false
    var rootCoordinates: LayoutCoordinates? = null
    var captureScale: Float = 0.35f
}

internal val LocalLiquidMode = staticCompositionLocalOf { false }
internal val LocalExwaGlass = staticCompositionLocalOf<ExwaGlassState?> { null }

/** A foreground sibling of the scrolling content must never sample itself. */
@Composable
internal fun Modifier.glassForeground(): Modifier {
    val state = LocalExwaGlass.current ?: return this
    return drawWithContent { if (!state.recording || state.captureCanvas !== drawContext.canvas.nativeCanvas) drawContent() }
}

@Volatile
private var agslOk: Boolean = true

/** Call controls may only refract their sibling backdrop. */
@Composable
internal fun CallGlassScene(
    backdrop: @Composable BoxScope.() -> Unit,
    controls: @Composable BoxScope.() -> Unit
) {
    val layer = rememberGraphicsLayer()
    val owner = LocalView.current
    val enabled = Build.VERSION.SDK_INT >= 31
    val state = remember(layer, owner) {
        ExwaGlassState(layer, owner, independentBackdrop = true).apply { captureScale = 1f }
    }
    Box(Modifier.fillMaxSize()) {
        // Record the portrait once at native resolution. No camera, labels,
        // chat contents or lens will ever be part of this display list.
        CompositionLocalProvider(LocalExwaGlass provides null) {
            Box(Modifier.matchParentSize().onGloballyPositioned { state.rootCoordinates = it }
                .drawWithContent {
                    if (enabled && !layer.isReleased) {
                        val scope = this
                        layer.record { scope.drawContent() }
                        drawLayer(layer)
                    } else drawContent()
                }, content = backdrop)
        }
        CompositionLocalProvider(LocalLiquidMode provides true, LocalExwaGlass provides if (enabled) state else null) {
            Box(Modifier.matchParentSize(), content = controls)
        }
    }
}

@Composable
fun ExwaGlassRoot(
    modifier: Modifier = Modifier,
    captureScale: Float = 0.35f,
    content: @Composable BoxScope.() -> Unit
) {
    val layer = rememberGraphicsLayer()
    val owner = LocalView.current
    val state = remember(layer, owner) { ExwaGlassState(layer, owner) }
    val engineOn = Build.VERSION.SDK_INT >= 31
    val sc = captureScale.coerceIn(0.15f, 1f)
    state.captureScale = sc

    // Glass responds to the moving backdrop. No frame clock runs at rest.
    CompositionLocalProvider(LocalLiquidMode provides true, LocalExwaGlass provides if (engineOn) state else null) {
        Box(
            modifier
                .onGloballyPositioned { state.rootCoordinates = it }
                .drawWithCache {
                    onDrawWithContent {
                        if (engineOn) {
                            // pass 1: record what is BEHIND glass (panels stand down)
                            state.recording = true
                            try {
                                val scope = this
                                // Use DrawScope's record overload. It rebinds the
                                // ContentDrawScope canvas while children draw. Calling
                                // GraphicsLayer.record(density, direction, ...) directly
                                // leaves drawContent() targeting the window instead.
                                layer.record(
                                    size = IntSize(
                                        (scope.size.width * sc).roundToInt().coerceAtLeast(1),
                                        (scope.size.height * sc).roundToInt().coerceAtLeast(1)
                                    )
                                ) {
                                    state.captureCanvas=drawContext.canvas.nativeCanvas
                                    scale(sc, sc, pivot = Offset.Zero) {
                                        scope.drawContent()
                                    }
                                }
                            } finally { state.captureCanvas=null; state.recording = false }
                        }
                        // Never retain the borrowed canvas after the frame.
                        state.foregroundCanvas = drawContext.canvas.nativeCanvas
                        try { drawContent() } finally { state.foregroundCanvas = null }
                    }
                },
            content = content
        )
    }
}

/**
 * The liquid glass surface. Inside an [ExwaGlassRoot] on API 33+: real blur +
 * AGSL refraction through a per-panel layer. Android 12 keeps hardware blur.
 */
@Composable
fun Modifier.exwaLiquidGlass(
    shape: Shape,
    style: GlassStyle,
    enabled: Boolean = true,
    dark: Boolean = true,
    alexandrite: Boolean = false
): Modifier {
    val state = LocalExwaGlass.current
    if (state == null || Build.VERSION.SDK_INT < 31 || !enabled) {
        return if (enabled) this.libFrost(shape, style) else this
    }
    val coords = remember { mutableStateOf<LayoutCoordinates?>(null) }
    val panelLayer = rememberGraphicsLayer()
    val view = LocalView.current
    val motion = app.orubus.exwa.features.LocalMotion.current
    var touch by remember { mutableStateOf<Offset?>(null) }
    var lastTouch by remember { mutableStateOf<Offset?>(null) }
    val pulse=androidx.compose.animation.core.animateFloatAsState(
        if(touch==null)0f else 1f,
        animationSpec=androidx.compose.animation.core.spring(dampingRatio=.8f,stiffness=325f),
        label="Glass pressure")
    val magnify=if(motion)Modifier.pointerInput(Unit){
        try{
            awaitPointerEventScope {
                while(true){
                    val event=awaitPointerEvent(PointerEventPass.Initial)
                    touch=event.changes.firstOrNull{it.pressed}?.position
                    touch?.let { lastTouch=it }
                }
            }
        }finally{touch=null}
    }else Modifier

    return this
        .then(magnify)
        .onGloballyPositioned { coords.value = it }
        .drawWithCache {
            // Build the effect when size or optical settings change.
            val path = shape.toPath(size, layoutDirection, this)
            val cornerPx = shape.cornerPx(size, this, style.corner)
            val blurPx = style.blur.toPx().coerceAtLeast(1f)
            val edgePx = style.edgeWidth.toPx()
            val distortPx = style.distort.toPx()
            val flowPx = style.flow.toPx()
            val pad = ceil(max(edgePx, distortPx) + blurPx * 2f).toInt()
            val w = size.width.roundToInt().coerceAtLeast(1)
            val h = size.height.roundToInt().coerceAtLeast(1)

            val lens = if (!agslOk || Build.VERSION.SDK_INT < 33) null else runCatching {
                buildEffect(
                    RuntimeShader(AGSL_EXWA_GLASS), (w + 2 * pad).toFloat(), (h + 2 * pad).toFloat(),
                    pad.toFloat(), w.toFloat(), h.toFloat(), cornerPx, blurPx,
                    edgePx, distortPx, flowPx, style, 0f, dark, alexandrite
                )
            }.getOrElse {
                agslOk = false
                Log.w("exwa-glass", "AGSL unavailable - blur fallback", it)
                null
            }
            val effect = lens ?: androidx.compose.ui.graphics.BlurEffect(
                blurPx, blurPx, androidx.compose.ui.graphics.TileMode.Clamp)
            panelLayer.renderEffect = effect

            onDrawWithContent {
                if (state.recording && state.captureCanvas === drawContext.canvas.nativeCanvas) {
                    // A scroll container may cache this pass in a RenderNode.
                    // Keep its children visible without sampling our own layer.
                    drawContent()
                    return@onDrawWithContent
                }
                val strength=if(motion)pulse.value.coerceIn(0f,1f) else 0f
                val location=lastTouch ?: center
                val pc = coords.value
                val rc = state.rootCoordinates
                var drawn = false
                if (pc != null && rc != null && rc.isAttached && pc.isAttached &&
                    state.canSample(view, drawContext.canvas.nativeCanvas)) {
                    // Android popup and dialog roots have no shared LayoutNode parent.
                    // Resolve both in display pixels, including window and inset offsets.
                    val pos = pc.positionOnScreen() - rc.positionOnScreen()
                    if (pos.isSpecified && pos.x.isFinite() && pos.y.isFinite() && !state.layer.isReleased) {
                        val sc = state.captureScale
                        panelLayer.record(
                            this, layoutDirection, IntSize(w + 2 * pad, h + 2 * pad)
                        ) {
                            // Magnify only the sampled image under the finger.
                            // The glyphs, focus bounds and hit targets stay fixed.
                            val zoom = 1f + .042f * strength
                            val pivot = location + Offset(pad.toFloat(), pad.toFloat())
                            scale(zoom, zoom, pivot = pivot) {
                                translate(pad - pos.x, pad - pos.y) {
                                    scale(1f / sc, 1f / sc, pivot = Offset.Zero) {
                                        drawLayer(state.layer)
                                    }
                                }
                            }
                        }
                        clipPath(path) {
                            translate(-pad.toFloat(), -pad.toFloat()) { drawLayer(panelLayer) }
                        }
                        drawn = true
                    }
                }
                if (!drawn || lens == null) {
                    // Cached descendants can be drawn during capture and reused
                    // without a second pass. Always give those a legible base.
                    val neutral=if(dark)Color(0xff242424) else Color(0xfff5f5f5)
                    drawPath(path,neutral.copy(alpha=if(alexandrite).10f else if(drawn).24f else .92f))
                }
                // Keep a restrained glass rim; a bright full-strength
                // outline reads as a horizontal light streak on the dock.
                if(strength>.001f){
                    val shine=androidx.compose.ui.graphics.Brush.radialGradient(
                        listOf(Color.White.copy(.12f*strength),Color.Transparent),
                        center=location,radius=max(size.minDimension*.86f,42.dp.toPx()))
                    if (alexandrite) {
                        val flash = androidx.compose.ui.graphics.Brush.radialGradient(
                            listOf(Color(0xff9fffe1).copy(.74f*strength), Color(0xffcd99ff).copy(.28f*strength), Color.Transparent),
                            center=location, radius=size.minDimension)
                        drawPath(path, flash, style=Stroke(width=4.dp.toPx()))
                    }
                    drawPath(path,shine)
                    drawPath(path,shine,style=Stroke(width=2.dp.toPx()))
                }
                drawPath(path, Color.White.copy(alpha = 0.055f), style = Stroke(width = 0.6.dp.toPx()))
                drawContent()
            }
        }
}

@RequiresApi(33)
private fun buildEffect(
    shader: RuntimeShader,
    layerW: Float, layerH: Float, pad: Float, panelW: Float, panelH: Float,
    cornerPx: Float, blurPx: Float, edgePx: Float, distortPx: Float, flowPx: Float,
    style: GlassStyle, time: Float, dark: Boolean, alexandrite: Boolean
): RenderEffect {
    shader.setFloatUniform("uLayerSize", layerW, layerH)
    shader.setFloatUniform("uFragOffset", 0f, 0f)
    shader.setFloatUniform("uPanelPos", pad, pad)
    shader.setFloatUniform("uPanelSize", panelW, panelH)
    shader.setFloatUniform("uCornerRadius", cornerPx)
    shader.setFloatUniform("uEdgeWidth", edgePx)
    shader.setFloatUniform("uDistort", distortPx)
    shader.setFloatUniform("uDispersion", style.dispersion)
    shader.setFloatUniform("uDepth", style.depth)
    shader.setFloatUniform("uFlow", flowPx)
    shader.setFloatUniform("uSpec", style.spec)
    shader.setFloatUniform("uSat", style.sat)
    shader.setFloatUniform("uTime", time)
    shader.setFloatUniform("uJewel", if (alexandrite) 1f else 0f)
    shader.setFloatUniform("uDark", if (dark) 1f else 0f)
    val blur = android.graphics.RenderEffect.createBlurEffect(
        blurPx, blurPx, android.graphics.Shader.TileMode.CLAMP
    )
    val lens = android.graphics.RenderEffect.createRuntimeShaderEffect(shader, "uBackdrop")
    return android.graphics.RenderEffect.createChainEffect(lens, blur).asComposeRenderEffect()
}

private fun Shape.toPath(size: Size, dir: LayoutDirection, density: Density): Path =
    when (val o = createOutline(size, dir, density)) {
        is Outline.Rectangle -> Path().apply { addRect(o.rect) }
        is Outline.Rounded -> Path().apply { addRoundRect(o.roundRect) }
        is Outline.Generic -> o.path
    }

private fun Shape.cornerPx(size: Size, density: Density, fallback: Dp): Float =
    when(this){
        is CornerBasedShape -> topStart.toPx(size, density)
        is Squircle -> radius.value * density.density
        else -> fallback.value * density.density
    }

/** Pre-31 / no-engine path: the library's drawn frost (no root provided -> scrim tier). */
@Composable
private fun Modifier.libFrost(shape: Shape, style: GlassStyle): Modifier =
    this.liquidGlass(shape, style, enabled = true)

// Runs on the live blurred texture. No readback, frame timer, wallpaper
// snapshots or shared tint state between windows. Keep the transform smooth
// when a bright photograph scrolls beneath text or when changing themes.
private const val ADAPTIVE_GLASS = """
float glassLight(float3 rgb) { return dot(rgb, float3(0.2126, 0.7152, 0.0722)); }

float glassChroma(float3 rgb) {
    return max(max(rgb.r, rgb.g), rgb.b) - min(min(rgb.r, rgb.g), rgb.b);
}

float3 adaptGlass(float3 lens, float3 scene, float activity, float y) {
    float lum = glassLight(lens);
    float local = glassLight(scene);
    float exposure = mix(lum, local, 0.18);
    float vivid = smoothstep(0.12, 0.92, activity);
    // Preserve hue, taper boost on saturated content, damp split channels
    // at seams between grey areas without suppressing actual colored edges.
    float saturation = mix(uSat, 0.91, vivid);
    float fringe = glassChroma(lens);
    saturation *= mix(0.12, 1.0, smoothstep(0.0, 0.24, max(activity, fringe)));
    float3 rgb = mix(float3(lum), lens, saturation);
    if (uDark > 0.5) {
        float shade = 1.0 - smoothstep(0.0, 0.32, exposure);
        float rise = 1.0 - clamp(y, 0.0, 1.0);
        rgb /= 1.0 + (3.1 + vivid * 0.55) * max(exposure - 0.20, 0.0);
        return rgb + float3(0.078) * shade * (0.76 + 0.64 * rise);
    }
    rgb = float3(1.0) - (float3(1.0) - rgb) /
        (1.0 + (3.1 + vivid * 0.65) * max(0.80 - exposure, 0.0));
    return rgb - float3(0.036) * smoothstep(0.78, 1.0, exposure);
}
"""

private const val AGSL_EXWA_GLASS: String = """
uniform shader uBackdrop;
uniform float2 uLayerSize;
uniform float2 uFragOffset;
uniform float2 uPanelPos;
uniform float2 uPanelSize;
uniform float  uCornerRadius;
uniform float  uEdgeWidth;
uniform float  uDistort;
uniform float  uDispersion;
uniform float  uDepth;
uniform float  uFlow;
uniform float  uSpec;
uniform float  uSat;
uniform float  uTime;
uniform float uDark;
uniform float uJewel;

// Signed distance to a rounded rectangle centered at origin, half extents h.
// (Same SDF family as Kyant0/backdrop's sdRoundedRect.)
float sdRRect(float2 p, float2 h, float r) {
    float2 q = abs(p) - (h - r);
    return length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - r;
}

// Outward gradient of the rounded-rect SDF at p (unit length).
float2 gradSdRRect(float2 p, float2 h, float r) {
    float2 q = abs(p) - (h - r);
    float2 oq = max(q, float2(0.0));
    float l = length(oq);
    if (l > 0.0001) return sign(p) * oq / l;
    // interior straight region — axis-aligned normal
    if (q.x > q.y) return float2(sign(p.x), 0.0);
    return float2(0.0, sign(p.y));
}

// The circle map: 1 - sqrt(1 - x^2). Edge-band displacement curve —
// maximum at the rim, easing to zero at the band's inner boundary.
float circleMap(float x) { return 1.0 - sqrt(1.0 - x * x); }

$ADAPTIVE_GLASS
float4 main(float2 fragCoord) {
    // ---- geometry -------------------------------------------------------
    float2 layerPos = fragCoord + uFragOffset;   // position in backdrop space
    float2 p = layerPos - uPanelPos;             // panel-local position
    float2 h = uPanelSize * 0.5;
    float2 c = p - h;                            // centered position

    float r = min(uCornerRadius, min(h.x, h.y));
    float gradRadius = min(r * 1.5, min(h.x, h.y));
    float sdf = sdRRect(c, h, r);
    float n_in = -sdf;                           // px inside the silhouette

    // refraction band height: never wider than the smallest half-extent
    float rh = min(uEdgeWidth, min(h.x, h.y));
    float band = clamp(n_in / max(rh, 0.001), 0.0, 1.0);

    // ---- living wobble — subtle, rim-weighted so the interior stays stable
    float w1 = sin(p.y * 0.016 + uTime * 0.9) * cos(p.x * 0.012 - uTime * 0.7);
    float2 wob = float2(w1, -w1) * uFlow * (1.0 - 0.70 * band);

    // ---- sampling (refraction, Kyant0 lens core) -------------------------
    float2 safeMax = max(uLayerSize - float2(1.0), float2(1.0));
    float2 sPos = layerPos - wob;
    float4 col;
    if (n_in >= rh) {
        // interior — clean sample, the lens only bends near the rim
        col = uBackdrop.eval(clamp(sPos, float2(0.0), safeMax));
    } else {
        // the lens: displacement follows the circle map, deepest at the rim
        float d = circleMap(1.0 - band) * uDistort;
        // depth effect tips the gradient toward the panel center — a bulge
        float2 dir = normalize(gradSdRRect(c, h, gradRadius)
                               + uDepth * normalize(c + float2(0.0001)) + float2(0.0001));
        float2 base = clamp(sPos - dir * d, float2(0.0), safeMax);
        // seven-tap spectral dispersion (Kyant0): the sample offset is
        // weighted by the corner product so the prism fades in and out
        // across quadrants exactly like the iOS material
        float dispI = uDispersion * ((c.x * c.y) / max(h.x * h.y, 1.0));
        float2 disp = dir * d * dispI;
        col = float4(0.0);
        // Each channel must have unit weight. An underweighted red
        // channel makes a cyan outline on a plain white backdrop.
        col.r += uBackdrop.eval(clamp(base + disp, float2(0.0), safeMax)).r / 3.0;
        col.r += uBackdrop.eval(clamp(base + disp * (2.0 / 3.0), float2(0.0), safeMax)).r / 3.0;
        col.g += uBackdrop.eval(clamp(base + disp * (2.0 / 3.0), float2(0.0), safeMax)).g / 7.0;
        col.r += uBackdrop.eval(clamp(base + disp * (1.0 / 3.0), float2(0.0), safeMax)).r / 3.0;
        col.g += uBackdrop.eval(clamp(base + disp * (1.0 / 3.0), float2(0.0), safeMax)).g / 3.5;
        col.g += uBackdrop.eval(clamp(base, float2(0.0), safeMax)).g / 3.5;
        col.g += uBackdrop.eval(clamp(base - disp * (1.0 / 3.0), float2(0.0), safeMax)).g / 3.5;
        col.b += uBackdrop.eval(clamp(base - disp * (1.0 / 3.0), float2(0.0), safeMax)).b / 3.0;
        col.b += uBackdrop.eval(clamp(base - disp * (2.0 / 3.0), float2(0.0), safeMax)).b / 3.0;
        col.b += uBackdrop.eval(clamp(base - disp, float2(0.0), safeMax)).b / 3.0;
        col.a = 1.0;
    }

    // Use the undispersed sample for color adaptation. An edge between two
    // neutral objects should refract without coloring either side cyan.
    float3 scene = col.rgb;
    if (n_in < rh) {
        scene = uBackdrop.eval(clamp(sPos, float2(0.0), safeMax)).rgb;
    }
    float activity = glassChroma(scene);
    float3 adjusted = adaptGlass(col.rgb, scene, activity, p.y / max(uPanelSize.y, 1.0));
    col.rgb = mix(adjusted, col.rgb, 0.80 * uJewel);

    // ---- directional highlight (Kyant0) — light from the top-left, Plus ----
    float2 n = gradSdRRect(c, h, gradRadius);
    float dh = dot(n, normalize(float2(-0.60, -0.80)));
    // Fade to zero before the SDF normal changes direction in the center.
    float rim = 1.0 - smoothstep(0.0, min(0.55 * rh, 18.0), max(n_in, 0.0));
    float reflection = mix(1.0, 0.52, smoothstep(0.58, 0.98, glassLight(scene)));
    float glint = smoothstep(0.62, 0.99, abs(dh));
    float hl = dh * dh * rim * uSpec * reflection * glint * mix(0.7, 0.28, uDark);
    // A thin counter-reflection defines edges on light wallpapers.
    col.rgb -= float3((1.0 - uDark) * rim * (0.10 - 0.05 * dh));
    col.rgb += float3(hl * 0.21);
    if (uJewel > 0.5) {
        // Dichroic edge light varies with the surface normal and light in the portrait.
        float facing = dot(n, float2(0.8, -0.6));
        float hue = smoothstep(-0.7, 0.7, facing + 0.5 * (scene.g - scene.r));
        float3 jewel = mix(float3(0.76, 0.43, 1.0), float3(0.20, 1.0, 0.73), hue);
        float edgeFocus = (1.0 - band) * (1.0 - band);
        col.rgb = mix(col.rgb, jewel, edgeFocus * (0.11 + 0.19 * abs(facing)) * reflection);
        col.rgb += float3(0.48 * rim * glint * reflection);
    }

    // bright hairline just inside the rim — the glass thickness cue
    float hairDistance = (n_in - 1.6) * 1.1;
    float hair = exp(-hairDistance * hairDistance) * 0.09 * uSpec * glint * mix(1.0, 0.38, uDark);
    col.rgb += float3(hair);

    // ---- inner shadow along the top seam (light enters from the top) ------
    float top = clamp((c.y + h.y) / max(rh, 0.001), 0.0, 1.0);
    col.rgb -= float3(pow(1.0 - top, 2.0) * 0.07 * uSpec);

    // ---- fine grain against banding ------------------------------------------
    float grain = fract(sin(dot(fragCoord, float2(12.9898, 78.233))) * 43758.5453);
    col.rgb += float3((grain - 0.5) * 0.010);

    return float4(clamp(col.rgb, 0.0, 1.0), 1.0);
}
"""
