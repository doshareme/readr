package labs.dx.readr.ui.reader

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix

/** How the reader shows document pages. Saved on the device and shared by all documents. */
data class ReaderDisplaySettings(
    val theme: PageTheme = PageTheme.Original,
    /** Use [PageTheme.Dark] while the system is in dark mode (unless a dark theme is chosen). */
    val darkPagesInDarkMode: Boolean = false,
    val layout: PageLayout = PageLayout.Continuous,
    val pagesPerView: PagesPerView = PagesPerView.Single,
    val fit: PageFit = PageFit.Width,
    val pageTurn: PageTurnEffect = PageTurnEffect.Flip,
    val margins: PageMargins = PageMargins.Small,
    /** 1 = 100%. Not saved: every document opens at 100%. */
    val zoom: Float = 1f,
    val autoHideControls: Boolean = true,
    val keepScreenOn: Boolean = false,
    /** Glass-and-water fade where pages meet the top and bottom of the screen. */
    val edgeEffect: Boolean = true,
    val volumeKeysTurnPages: Boolean = false,
    /** Wave a hand over the proximity sensor for the next page. */
    val wavePageTurn: Boolean = false,
    /** Turn the phone face down to pause narration, face up to carry on. */
    val flipToPause: Boolean = false,
    /** In the Pages layout, tip the phone right for the next page and left for the previous one. */
    val tiltPageTurn: Boolean = false,
    val orientation: ReaderOrientation = ReaderOrientation.Auto,
    /** Reader-only screen brightness from 0.05 to 1, or null to follow the system. */
    val brightness: Float? = null,
) {
    fun effectiveTheme(systemDark: Boolean): PageTheme =
        if (darkPagesInDarkMode && systemDark && !theme.isDark) PageTheme.Dark else theme

    /** Pages shown side by side; [wideScreen] is a landscape phone, tablet or unfolded foldable. */
    fun pagesPerItem(wideScreen: Boolean): Int = when (pagesPerView) {
        PagesPerView.Single -> 1
        PagesPerView.Dual -> 2
        PagesPerView.Auto -> if (wideScreen) 2 else 1
    }

    companion object {
        const val MinZoom = 0.5f
        const val MaxZoom = 3f
    }
}

enum class PageLayout(val label: String, val detail: String) {
    Continuous("Scroll", "Pages in one continuous column."),
    Paged("Pages", "One screen at a time. Swipe sideways to turn the page.");
}

enum class PagesPerView(val label: String) {
    Single("One page"),
    Dual("Two pages"),
    Auto("Two when wide"),
}

enum class PageFit(val label: String, val detail: String) {
    Width("Fit width", "Pages fill the screen width."),
    Page("Fit page", "The whole page fits on the screen."),
}

enum class PageTurnEffect(val label: String) {
    Flip("Flip"),
    Cover("Cover"),
    Slide("Slide"),
}

enum class PageMargins(val label: String, val horizontal: Float, val gap: Float) {
    None("None", 0f, 4f),
    Small("Small", 8f, 16f),
    Wide("Wide", 24f, 24f),
}

enum class ReaderOrientation(val label: String) {
    Auto("Auto"),
    Portrait("Portrait"),
    Landscape("Landscape"),
}

/**
 * Page colouring. Pages are rendered as images, so each theme is a colour matrix applied to the
 * rendered page: tinted themes map the page's light-to-dark range onto two colours, dark themes
 * invert lightness while keeping hues, so figures and highlights stay recognisable.
 */
enum class PageTheme(val label: String, val swatch: Color, val ink: Color) {
    Original("Original", Color.White, Color.Black),
    Paper("Paper", Color(0xFFF7F1E3), Color(0xFF2E2A24)),
    Sepia("Sepia", Color(0xFFF1E0C0), Color(0xFF4A3520)),
    Mint("Mint", Color(0xFFDDEEDD), Color(0xFF1E3324)),
    Dark("Dark", Color(0xFF1C1C1F), Color(0xFFE6E3DE)),
    Night("Night", Color(0xFF0B0907), Color(0xFFE8B984));

    val isDark: Boolean get() = this == Dark || this == Night

    /** The colour a white page area becomes; used behind the page while it loads. */
    val pageColor: Color get() = swatch

    val colorFilter: ColorFilter? by lazy {
        when (this) {
            Original -> null
            Paper, Sepia, Mint -> ColorFilter.colorMatrix(duotone(light = swatch, dark = ink))
            Dark, Night -> ColorFilter.colorMatrix(smartInvert(background = swatch, text = ink))
        }
    }
}

private const val LumR = 0.299f
private const val LumG = 0.587f
private const val LumB = 0.114f

/** Maps black to [dark] and white to [light] through the pixel's luminance. */
private fun duotone(light: Color, dark: Color): ColorMatrix {
    fun row(lightChannel: Float, darkChannel: Float): FloatArray {
        val k = lightChannel - darkChannel
        return floatArrayOf(LumR * k, LumG * k, LumB * k, 0f, darkChannel * 255f)
    }
    return ColorMatrix(
        row(light.red, dark.red) + row(light.green, dark.green) + row(light.blue, dark.blue) +
            floatArrayOf(0f, 0f, 0f, 1f, 0f)
    )
}

/**
 * Inverts lightness but keeps hue (invert, then rotate hue by 180°), and compresses the result
 * so white becomes [background] and black becomes [text].
 */
private fun smartInvert(background: Color, text: Color): ColorMatrix {
    // Hue rotation by 180°; every row sums to 1.
    val hue = arrayOf(
        floatArrayOf(-0.574f, 1.430f, 0.144f),
        floatArrayOf(0.426f, 0.430f, 0.144f),
        floatArrayOf(0.426f, 1.430f, -0.856f),
    )
    val low = floatArrayOf(background.red, background.green, background.blue)
    val high = floatArrayOf(text.red, text.green, text.blue)
    val values = FloatArray(20)
    for (row in 0..2) {
        val scale = high[row] - low[row]
        // inverted = 255 - hue·c, then out = low + inverted * scale
        values[row * 5 + 0] = -hue[row][0] * scale
        values[row * 5 + 1] = -hue[row][1] * scale
        values[row * 5 + 2] = -hue[row][2] * scale
        values[row * 5 + 4] = (low[row] + scale) * 255f
    }
    values[18] = 1f
    return ColorMatrix(values)
}

internal class ReaderDisplayPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("reader_display", Context.MODE_PRIVATE)

    fun load(): ReaderDisplaySettings {
        val storedLayout = prefs.getString("layout", null)
        return ReaderDisplaySettings(
            theme = enumValueOrNull<PageTheme>(prefs.getString("theme", null)) ?: PageTheme.Original,
            darkPagesInDarkMode = prefs.getBoolean("dark_pages_in_dark_mode", false),
            // "Spread" was an earlier layout: two pages in the scrolling column.
            layout = if (storedLayout == "Spread") PageLayout.Continuous
            else enumValueOrNull<PageLayout>(storedLayout) ?: PageLayout.Continuous,
            pagesPerView = if (storedLayout == "Spread") PagesPerView.Dual
            else enumValueOrNull<PagesPerView>(prefs.getString("pages_per_view", null)) ?: PagesPerView.Single,
            fit = enumValueOrNull<PageFit>(prefs.getString("fit", null)) ?: PageFit.Width,
            pageTurn = enumValueOrNull<PageTurnEffect>(prefs.getString("page_turn", null)) ?: PageTurnEffect.Flip,
            margins = enumValueOrNull<PageMargins>(prefs.getString("margins", null)) ?: PageMargins.Small,
            autoHideControls = prefs.getBoolean("auto_hide_controls", true),
            keepScreenOn = prefs.getBoolean("keep_screen_on", false),
            volumeKeysTurnPages = prefs.getBoolean("volume_keys_turn_pages", false),
            wavePageTurn = prefs.getBoolean("wave_page_turn", false),
            flipToPause = prefs.getBoolean("flip_to_pause", false),
            tiltPageTurn = prefs.getBoolean("tilt_page_turn", false),
            orientation = enumValueOrNull<ReaderOrientation>(prefs.getString("orientation", null)) ?: ReaderOrientation.Auto,
            brightness = prefs.getFloat("brightness", -1f).takeIf { it > 0f },
        )
    }

    fun save(settings: ReaderDisplaySettings) {
        prefs.edit()
            .putString("theme", settings.theme.name)
            .putBoolean("dark_pages_in_dark_mode", settings.darkPagesInDarkMode)
            .putString("layout", settings.layout.name)
            .putString("pages_per_view", settings.pagesPerView.name)
            .putString("fit", settings.fit.name)
            .putString("page_turn", settings.pageTurn.name)
            .putString("margins", settings.margins.name)
            .putBoolean("auto_hide_controls", settings.autoHideControls)
            .putBoolean("keep_screen_on", settings.keepScreenOn)
            .putBoolean("volume_keys_turn_pages", settings.volumeKeysTurnPages)
            .putBoolean("wave_page_turn", settings.wavePageTurn)
            .putBoolean("flip_to_pause", settings.flipToPause)
            .putBoolean("tilt_page_turn", settings.tiltPageTurn)
            .putString("orientation", settings.orientation.name)
            .putFloat("brightness", settings.brightness ?: -1f)
            .remove("zoom")
            .apply()
    }

    private inline fun <reified T : Enum<T>> enumValueOrNull(name: String?): T? =
        name?.let { value -> enumValues<T>().firstOrNull { it.name == value } }
}
