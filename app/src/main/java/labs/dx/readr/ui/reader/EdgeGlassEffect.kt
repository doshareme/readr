package labs.dx.readr.ui.reader

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import android.provider.Settings
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Glass-and-water edges for the page list. Within [top] of the top edge and [bottom] of the bottom
 * edge, pages refract as if seen through curved glass, pick up a faint colour fringe, and fade out
 * along a gradient, so they melt under the toolbar and player instead of being cut off.
 *
 * The effect lives only around scrolling: it appears as soon as [scrolling] starts, ripples like
 * water while the list moves, and is removed [HoldAfterScrollMs] after scrolling stops, so a page
 * being read is drawn with no offscreen layer at all.
 *
 * Nothing is built while a document opens. Once it has settled (or at the first scroll, whichever
 * comes first) the shader is compiled off the main thread and drawn once, invisibly, so the GPU has
 * its pipeline ready before the effect is first needed.
 *
 * [available] is the user's setting; [enabled] additionally says whether the reader is immersed
 * (controls and panels closed), which is when the effect may show.
 *
 * Below API 33 there is no RuntimeShader, so the edges only fade along the same gradient (one
 * offscreen layer while scrolling, no refraction, ripple or fringe).
 */
@Composable
internal fun Modifier.edgeGlass(
    available: Boolean,
    enabled: Boolean,
    top: Dp,
    bottom: Dp,
    scrolling: Boolean,
): Modifier {
    // Shown while scrolling and for a moment after, then the layer is dropped entirely.
    var active by remember { mutableStateOf(false) }
    LaunchedEffect(scrolling, enabled && available) {
        when {
            !(enabled && available) -> active = false
            scrolling -> active = true
            active -> {
                delay(HoldAfterScrollMs)
                active = false
            }
        }
    }
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        edgeGlassShader(available, active, top, bottom, scrolling)
    } else {
        edgeFade(active, top, bottom)
    }
}

/** API 26–32: the gradient fade alone, drawn only while [active]. */
@Composable
private fun Modifier.edgeFade(active: Boolean, top: Dp, bottom: Dp): Modifier {
    val density = LocalDensity.current
    val strength by animateFloatAsState(if (active) 1f else 0f, tween(if (active) 140 else 420), label = "edgeStrength")
    val topPx by animateFloatAsState(with(density) { top.toPx() }, tween(280), label = "edgeTop")
    val bottomPx by animateFloatAsState(with(density) { bottom.toPx() }, tween(280), label = "edgeBottom")
    if (strength <= 0f) return this
    return graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            // Same depth as the shader's fade: up to 62% of the page removed at the very edge.
            val edge = Color.Black.copy(alpha = 0.62f * strength)
            val t = topPx.coerceAtMost(size.height / 2)
            val b = bottomPx.coerceAtMost(size.height / 2)
            if (t >= 1f) {
                drawRect(
                    Brush.verticalGradient(listOf(edge, Color.Transparent), startY = 0f, endY = t),
                    size = Size(size.width, t),
                    blendMode = BlendMode.DstOut
                )
            }
            if (b >= 1f) {
                drawRect(
                    Brush.verticalGradient(listOf(Color.Transparent, edge), startY = size.height - b, endY = size.height),
                    topLeft = Offset(0f, size.height - b),
                    size = Size(size.width, b),
                    blendMode = BlendMode.DstOut
                )
            }
        }
}

/** API 33+: refracting glass-and-water edges. */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
@Composable
private fun Modifier.edgeGlassShader(
    available: Boolean,
    active: Boolean,
    top: Dp,
    bottom: Dp,
    scrolling: Boolean,
): Modifier {
    val density = LocalDensity.current
    val scrollingNow by rememberUpdatedState(scrolling)
    var shader by remember { mutableStateOf<RuntimeShader?>(null) }
    var warming by remember { mutableStateOf(false) }
    LaunchedEffect(available) {
        if (!available || shader != null) return@LaunchedEffect
        // Wait for the document to open and render, unless the reader starts scrolling first.
        withTimeoutOrNull(WarmUpDelayMs) { snapshotFlow { scrollingNow }.first { it } }
        shader = withContext(Dispatchers.Default) { RuntimeShader(EdgeGlassShader) }
        if (!scrollingNow) {
            // Draw it a couple of frames at zero strength (the identity), off-screen work only.
            warming = true
            repeat(2) { withFrameNanos { } }
            warming = false
        }
    }

    val target = if (active && shader != null) 1f else 0f
    val strength by animateFloatAsState(target, tween(if (target > 0f) 140 else 420), label = "edgeStrength")
    val topPx by animateFloatAsState(with(density) { top.toPx() }, tween(280), label = "edgeTop")
    val bottomPx by animateFloatAsState(with(density) { bottom.toPx() }, tween(280), label = "edgeBottom")
    val motionAllowed = rememberMotionAllowed()
    val ripple = remember { Animatable(0f) }
    var time by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(scrolling && active, motionAllowed) {
        val moving = scrolling && active
        if (!motionAllowed) {
            ripple.snapTo(0f)
            return@LaunchedEffect
        }
        launch { ripple.animateTo(if (moving) 1f else 0f, tween(if (moving) 220 else 900)) }
        // Advance the water only while it is visible: during scrolling and while it settles.
        var last = withFrameNanos { it }
        while (moving || ripple.value > 0.001f) {
            withFrameNanos { now ->
                time += (now - last) / 1_000_000_000f
                last = now
            }
        }
    }

    val glass = shader
    // Idle: no offscreen layer at all, so reading a still page costs nothing extra.
    if (glass == null || (strength <= 0f && !warming)) return this
    return graphicsLayer {
        glass.setFloatUniform("strength", strength)
        glass.setFloatUniform("size", size.width, size.height)
        glass.setFloatUniform("band", topPx.coerceAtLeast(1f), bottomPx.coerceAtLeast(1f))
        glass.setFloatUniform("time", time)
        glass.setFloatUniform("ripple", ripple.value)
        glass.setFloatUniform("density", density.density)
        renderEffect = RenderEffect.createRuntimeShaderEffect(glass, "content").asComposeRenderEffect()
    }
}

/** How long the edges stay after scrolling stops before the layer is removed. */
private const val HoldAfterScrollMs = 1_000L

/** How long a freshly opened document is left alone before the shader is prepared. */
private const val WarmUpDelayMs = 1_500L

/** Honours "Remove animations": no ripple when the system animator scale is off. */
@Composable
private fun rememberMotionAllowed(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
    }
}

private const val EdgeGlassShader = """
uniform shader content;
uniform float2 size;
uniform float2 band;     // top and bottom band heights in px
uniform float time;
uniform float ripple;    // 0 at rest, 1 while scrolling
uniform float density;
uniform float strength;  // fades the whole effect in and out

// Samples stay inside the layer: outside it there is nothing, which would tint the edge.
half4 readAt(float2 q) {
    return content.eval(clamp(q, float2(0.5), size - float2(0.5)));
}

half4 main(float2 p) {
    float topEdge = clamp(1.0 - p.y / band.x, 0.0, 1.0);
    float bottomEdge = clamp(1.0 - (size.y - p.y) / band.y, 0.0, 1.0);
    float e = max(topEdge, bottomEdge);
    if (e <= 0.0) {
        return content.eval(p);
    }
    // Ease so the effect grows smoothly from nothing at the band's inner edge.
    float k = e * e * (3.0 - 2.0 * e) * strength;
    float toward = topEdge > bottomEdge ? 1.0 : -1.0;
    float bandHeight = topEdge > bottomEdge ? band.x : band.y;

    float2 q = p;
    // Curved glass: content is drawn in from further inside, so it bends toward the edge.
    q.y += toward * k * k * bandHeight * 0.22;
    q.x += (p.x - size.x * 0.5) * k * k * 0.035;
    // Water: two slow cross waves whose strength follows scrolling.
    float wave = ripple * k * density;
    q.x += sin(p.y * 0.045 / density + time * 2.4) * 2.2 * wave;
    q.y += sin(p.x * 0.028 / density - time * 1.7) * 1.6 * wave;

    // Faint chromatic fringe, strongest at the very edge.
    float fringe = k * k * 1.4 * density;
    half4 base = readAt(q);
    half red = readAt(q + float2(0.0, toward * fringe)).r;
    half blue = readAt(q - float2(0.0, toward * fringe)).b;
    half4 color = half4(red, base.g, blue, base.a);

    // Gradient fade (premultiplied alpha), leaving a trace of the page at the edge.
    float fade = 1.0 - 0.62 * k;
    return color * half(fade);
}
"""
