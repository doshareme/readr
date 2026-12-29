package labs.dx.core.ui.theme

import android.app.ActivityManager
import android.app.UiModeManager
import android.content.Context
import android.os.Build
import android.view.accessibility.AccessibilityManager
import androidx.annotation.RequiresApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.backdrops.LayerBackdrop as PocoLayerBackdrop
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazePerformanceMode
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop as rememberPocoLayerBackdrop
import com.kyant.backdrop.drawPlainBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import io.github.neoruaa.glasmio.core.GlassAppearance
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.glass.GlasmioBackdropProvider
import io.github.neoruaa.glasmio.glass.GlassSurface as GlasmioGlassSurface
import io.github.neoruaa.glasmio.glass.NavigationGlassMaterial
import io.github.neoruaa.glasmio.glass.glassBackdropSource
import io.github.neoruaa.glasmio.glass.render.backdrops.emptyBackdrop
import io.github.neoruaa.glasmio.glass.render.backdrops.rememberLayerBackdrop as rememberGlasmioLayerBackdrop
import io.github.neoruaa.glasmio.glass.trackBackdropPosition

private val LightInk = Color(0xFF1C2331)
private val LightCanvas = Color(0xFFF3F4F8)
private val LightSurface = Color(0xFFFFFEFD)
private val Cobalt = Color(0xFF314CB3)
private val DarkCanvas = Color(0xFF141722)
private val DarkSurface = Color(0xFF1B1F2D)
private val DarkInk = Color(0xFFF0F1FA)
private val Periwinkle = Color(0xFFB5C2FF)

private val LightColors = lightColorScheme(
    primary = Cobalt,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE2E8FF),
    onPrimaryContainer = Color(0xFF203481),
    secondary = Color(0xFF42547D),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE7EBF6),
    onSecondaryContainer = Color(0xFF293C66),
    tertiary = Cobalt,
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFE2E8FF),
    onTertiaryContainer = Color(0xFF203481),
    background = LightCanvas,
    onBackground = LightInk,
    surface = LightSurface,
    onSurface = LightInk,
    surfaceVariant = Color(0xFFE7EAF2),
    onSurfaceVariant = Color(0xFF505970),
    outline = Color(0xFF717C92),
    outlineVariant = Color(0xFFD9DDE8),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF7F8FB),
    surfaceContainer = Color(0xFFEEF0F6),
    surfaceContainerHigh = Color(0xFFE8EBF3),
    surfaceContainerHighest = Color(0xFFE1E5EF),
    surfaceTint = Cobalt,
    inverseSurface = DarkSurface,
    inverseOnSurface = DarkInk,
    inversePrimary = Periwinkle
)

private val DarkColors = darkColorScheme(
    primary = Periwinkle,
    onPrimary = Color(0xFF1F3078),
    primaryContainer = Color(0xFF293971),
    onPrimaryContainer = Color(0xFFE1E7FF),
    secondary = Color(0xFFB9C7EE),
    onSecondary = Color(0xFF243153),
    secondaryContainer = Color(0xFF2B3553),
    onSecondaryContainer = Color(0xFFDEE6FF),
    tertiary = Periwinkle,
    onTertiary = Color(0xFF1F3078),
    tertiaryContainer = Color(0xFF293971),
    onTertiaryContainer = Color(0xFFE1E7FF),
    background = DarkCanvas,
    onBackground = DarkInk,
    surface = DarkSurface,
    onSurface = DarkInk,
    surfaceVariant = Color(0xFF30374C),
    onSurfaceVariant = Color(0xFFBAC3D9),
    outline = Color(0xFF8792AF),
    outlineVariant = Color(0xFF3E475F),
    surfaceContainerLowest = Color(0xFF10131D),
    surfaceContainerLow = Color(0xFF1A1E2C),
    surfaceContainer = Color(0xFF202536),
    surfaceContainerHigh = Color(0xFF272D41),
    surfaceContainerHighest = Color(0xFF30374C),
    surfaceTint = Periwinkle,
    inverseSurface = LightSurface,
    inverseOnSurface = LightInk,
    inversePrimary = Cobalt
)

private val ReadrShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(30.dp)
)

/**
 * How glass surfaces are drawn on this device:
 * - [Glasmio]: full refractive glass (API 33+, needs RuntimeShader).
 * - [Poco]: Kyant backdrop blur + lens for the POCO family (API 33+).
 * - [Haze]: GPU RenderEffect blur through Haze (API 31–32).
 * - [Translucent]: a see-through tint with no offscreen work (API 26–30, where a real blur would
 *   need a slow CPU copy of every frame).
 * - [Opaque]: solid surfaces (high contrast, low-RAM phones, Xiaomi/Redmi on 33+).
 */
private enum class GlassRenderer { Opaque, Translucent, Haze, Poco, Glasmio }

private val LocalGlassRenderer = staticCompositionLocalOf { GlassRenderer.Opaque }
private val LocalIncreasedContrast = staticCompositionLocalOf { false }
private val LocalPocoMaterial = staticCompositionLocalOf { false }
private val LocalPocoBackdrop = staticCompositionLocalOf<PocoLayerBackdrop?> { null }
private val LocalHazeState = staticCompositionLocalOf<HazeState?> { null }

/** Glasmio (and its theme and backdrop provider) only ever run on API 33+. */
private val GlasmioSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

private fun deviceGlassRenderer(context: Context): GlassRenderer {
    if (!GlasmioSupported) {
        val lowRam = context.getSystemService(ActivityManager::class.java)?.isLowRamDevice ?: true
        return when {
            lowRam -> GlassRenderer.Opaque
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> GlassRenderer.Haze
            else -> GlassRenderer.Translucent
        }
    }
    val identifiers = listOf(Build.MANUFACTURER, Build.BRAND)
    return when {
        // Keep POCO on its dedicated renderer. The Glasmio path faulted on this family.
        identifiers.any { it.contains("poco", ignoreCase = true) } -> GlassRenderer.Poco
        identifiers.any { it.contains("xiaomi", ignoreCase = true) || it.contains("redmi", ignoreCase = true) } ->
            GlassRenderer.Opaque
        else -> GlassRenderer.Glasmio
    }
}

@RequiresApi(34)
@Composable
private fun increasedSystemContrast(): Boolean {
    val context = LocalContext.current
    val uiMode = remember(context) { context.getSystemService(UiModeManager::class.java) } ?: return false
    var increased by remember(uiMode) { mutableStateOf(uiMode.contrast > 0f) }
    DisposableEffect(context, uiMode) {
        val listener = UiModeManager.ContrastChangeListener { increased = it > 0f }
        uiMode.addContrastChangeListener(context.mainExecutor, listener)
        increased = uiMode.contrast > 0f
        onDispose { uiMode.removeContrastChangeListener(listener) }
    }
    return increased
}

@RequiresApi(36)
@Composable
private fun highContrastText(): Boolean {
    val context = LocalContext.current
    val accessibility = remember(context) { context.getSystemService(AccessibilityManager::class.java) } ?: return false
    var enabled by remember(accessibility) { mutableStateOf(accessibility.isHighContrastTextEnabled) }
    DisposableEffect(context, accessibility) {
        val listener = AccessibilityManager.HighContrastTextStateChangeListener { enabled = it }
        accessibility.addHighContrastTextStateChangeListener(context.mainExecutor, listener)
        enabled = accessibility.isHighContrastTextEnabled
        onDispose { accessibility.removeHighContrastTextStateChangeListener(listener) }
    }
    return enabled
}

@Composable
fun ReadrTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val systemContrast = if (Build.VERSION.SDK_INT >= 34) increasedSystemContrast() else false
    val textContrast = if (Build.VERSION.SDK_INT >= 36) highContrastText() else false
    val highContrast = systemContrast || textContrast
    val context = LocalContext.current
    val deviceRenderer = remember(context) { deviceGlassRenderer(context) }
    val view = LocalView.current
    val renderer = if (highContrast || view.isInEditMode || !view.isHardwareAccelerated) {
        GlassRenderer.Opaque
    } else {
        deviceRenderer
    }
    CompositionLocalProvider(
        LocalGlassRenderer provides renderer,
        LocalIncreasedContrast provides highContrast,
        LocalPocoMaterial provides (deviceRenderer == GlassRenderer.Poco)
    ) {
        val themed: @Composable () -> Unit = {
            MaterialTheme(
                colorScheme = if (darkTheme) DarkColors else LightColors,
                typography = ReadrTypography,
                shapes = ReadrShapes,
                content = content
            )
        }
        if (GlasmioSupported) {
            GlasmioTheme(
                isDark = darkTheme,
                appearance = GlassAppearance(reduceTransparency = renderer != GlassRenderer.Glasmio)
            ) { themed() }
        } else {
            themed()
        }
    }
}

/**
 * Glass styling for inline controls and separate popup windows. The fill and rim
 * are painted directly, so they can be recorded as content without sampling a backdrop.
 */
@Composable
fun Modifier.readrGlassFinish(shape: Shape, color: Color = Color.Unspecified): Modifier {
    if (!LocalPocoMaterial.current) {
        return if (color == Color.Unspecified) this else background(color, shape)
    }
    val palette = MaterialTheme.colorScheme
    val contrast = LocalIncreasedContrast.current
    val rim = if (contrast) {
        SolidColor(palette.outline)
    } else {
        Brush.verticalGradient(
            listOf(palette.outline.copy(alpha = 0.45f), palette.outlineVariant.copy(alpha = 0.65f))
        )
    }
    val fill = when {
        color == Color.Unspecified -> Modifier
        contrast -> Modifier.background(color, shape)
        else -> Modifier.background(
            Brush.verticalGradient(listOf(palette.surface.copy(alpha = 0.34f).compositeOver(color), color)),
            shape
        )
    }
    return clip(shape).then(fill).border(1.dp, rim, shape)
}

@Composable
fun readrTextFieldColors() = if (LocalPocoMaterial.current) {
    val colors = MaterialTheme.colorScheme
    OutlinedTextFieldDefaults.colors(
        focusedContainerColor = colors.surfaceContainerLowest,
        unfocusedContainerColor = colors.surfaceContainerLow,
        disabledContainerColor = colors.surfaceContainerLow,
        errorContainerColor = colors.surfaceContainerLow
    )
} else {
    OutlinedTextFieldDefaults.colors()
}

/** A regular glass material with a stronger tint for the reader's status text. */
@Composable
fun GlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(28.dp),
    textHeavy: Boolean = false,
    content: @Composable BoxScope.() -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val renderer = LocalGlassRenderer.current
    val pocoBackdrop = LocalPocoBackdrop.current
    val hazeState = LocalHazeState.current
    val edge = if (LocalIncreasedContrast.current) {
        SolidColor(colors.onSurface)
    } else {
        Brush.verticalGradient(listOf(colors.outline.copy(alpha = 0.55f), colors.outlineVariant))
    }
    val chrome = modifier
        .shadow(5.dp, shape)
        .clip(shape)
        .border(1.dp, edge, shape)
    // Keep small accent labels legible across the full range of document colors.
    val topTintAlpha = if (textHeavy) 0.88f else 0.84f
    val bottomTintAlpha = if (textHeavy) 0.95f else 0.90f
    val tint = Brush.verticalGradient(
        listOf(colors.surface.copy(alpha = topTintAlpha), colors.surface.copy(alpha = bottomTintAlpha))
    )
    when {
        renderer == GlassRenderer.Poco && pocoBackdrop != null -> {
            CompositionLocalProvider(LocalContentColor provides colors.onSurface) {
                Box(
                    modifier = chrome
                        .drawPlainBackdrop(
                            backdrop = pocoBackdrop,
                            shape = { shape },
                            effects = {
                                vibrancy()
                                blur(12.dp.toPx())
                                if (shape is CornerBasedShape) lens(12.dp.toPx(), 22.dp.toPx())
                            },
                            onDrawSurface = { drawRect(tint) }
                        ),
                    content = content
                )
            }
        }
        renderer == GlassRenderer.Haze && hazeState != null -> {
            // The blur sits under the same tint the other renderers use, so text stays legible.
            val blur = remember { HazeBlurStyle { blurRadius(16.dp); noiseFactor(0f); colorEffects(emptyList()) } }
            CompositionLocalProvider(LocalContentColor provides colors.onSurface) {
                Box(
                    modifier = chrome
                        .hazeBlur(
                            input = HazeInput.Sources(hazeState),
                            style = blur,
                            performanceMode = HazePerformanceMode.Performance
                        )
                        .background(tint),
                    content = content
                )
            }
        }
        renderer == GlassRenderer.Translucent -> {
            CompositionLocalProvider(LocalContentColor provides colors.onSurface) {
                Box(chrome.background(tint), content = content)
            }
        }
        renderer == GlassRenderer.Glasmio -> {
            GlasmioGlassSurface(
                modifier = chrome,
                shape = shape,
                material = if (textHeavy) NavigationGlassMaterial.RegularLarge else NavigationGlassMaterial.RegularMedium
            ) {
                CompositionLocalProvider(LocalContentColor provides colors.onSurface) {
                    Box(Modifier.background(tint), content = content)
                }
            }
        }
        else -> {
            CompositionLocalProvider(LocalContentColor provides colors.onSurface) {
                Box(chrome.background(colors.surface), content = content)
            }
        }
    }
}

@Composable
fun ReadrGlassBackdropHost(
    modifier: Modifier = Modifier,
    sampledContent: @Composable BoxScope.() -> Unit,
    overlayContent: @Composable BoxScope.() -> Unit
) {
    val renderer = LocalGlassRenderer.current
    val pocoBackdrop = if (renderer == GlassRenderer.Poco) rememberPocoLayerBackdrop() else null
    val glasmioBackdrop = if (renderer == GlassRenderer.Glasmio) rememberGlasmioLayerBackdrop() else null
    val hazeState = if (renderer == GlassRenderer.Haze) rememberHazeState() else null
    val capture = when {
        pocoBackdrop != null -> Modifier.layerBackdrop(pocoBackdrop)
        hazeState != null -> Modifier.hazeSource(hazeState)
        glasmioBackdrop != null -> Modifier.glassBackdropSource(glasmioBackdrop).trackBackdropPosition(glasmioBackdrop)
        else -> Modifier
    }
    // Keep the recorded content a sibling of the overlays so glass never samples itself.
    Box(modifier) {
        Box(
            Modifier.fillMaxSize().then(capture).background(MaterialTheme.colorScheme.background),
            content = sampledContent
        )
        CompositionLocalProvider(LocalPocoBackdrop provides pocoBackdrop, LocalHazeState provides hazeState) {
            if (GlasmioSupported) {
                GlasmioBackdropProvider(glasmioBackdrop ?: emptyBackdrop()) {
                    Box(Modifier.fillMaxSize(), content = overlayContent)
                }
            } else {
                Box(Modifier.fillMaxSize(), content = overlayContent)
            }
        }
    }
}
