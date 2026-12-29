package labs.dx.readr.ui.reader

import android.content.Context
import labs.dx.core.domain.model.CloudVoicePreferences
import labs.dx.core.domain.model.NarrationSettings
import org.json.JSONObject

/** Everything a reader can customise for one book. */
data class BookSettings(
    val display: ReaderDisplaySettings,
    /** Null until narration settings have been chosen; then the app's current ones apply. */
    val narration: NarrationSettings?,
)

/**
 * Per-book settings plus the defaults that new books start with. Stored in SharedPreferences,
 * so they survive restarts and app updates. A book's settings are saved whenever they change;
 * a book without its own settings uses the defaults.
 */
internal class BookPreferencesStore(context: Context) {
    private val prefs = context.getSharedPreferences("reader_books", Context.MODE_PRIVATE)
    private val legacyDisplay = ReaderDisplayPreferences(context)

    fun defaults(): BookSettings = withPhoneSettings(
        prefs.getString(DefaultsKey, null)?.let(::decode)
            // Before per-book settings, display settings were global: they become the defaults.
            ?: BookSettings(legacyDisplay.load(), narration = null)
    )

    fun load(documentId: String): BookSettings =
        prefs.getString(bookKey(documentId), null)?.let(::decode)?.let(::withPhoneSettings) ?: defaults()

    fun hasOwnSettings(documentId: String): Boolean = prefs.contains(bookKey(documentId))

    fun save(documentId: String, settings: BookSettings) {
        prefs.edit().putString(bookKey(documentId), encode(settings)).putPhoneSettings(settings.display).apply()
    }

    fun saveDefaults(settings: BookSettings) {
        prefs.edit().putString(DefaultsKey, encode(settings)).putPhoneSettings(settings.display).apply()
    }

    /**
     * Wave, tilt and flip belong to the phone, not to a book: they are kept once
     * and apply to every book and the defaults.
     */
    private fun withPhoneSettings(settings: BookSettings): BookSettings {
        val phone = prefs.getString(PhoneKey, null)?.let { runCatching { JSONObject(it) }.getOrNull() }
            ?: migratePhoneSettings()
            ?: return settings
        return settings.copy(
            display = settings.display.copy(
                wavePageTurn = phone.optBoolean("wavePageTurn", settings.display.wavePageTurn),
                flipToPause = phone.optBoolean("flipToPause", settings.display.flipToPause),
                tiltPageTurn = phone.optBoolean("tiltPageTurn", settings.display.tiltPageTurn),
            )
        )
    }

    /** These used to be saved per book: an option is on if it was on for any book or the defaults. */
    private fun migratePhoneSettings(): JSONObject? {
        val stored = prefs.all.filterKeys { it == DefaultsKey || it.startsWith("book:") }.values
            .mapNotNull { (it as? String)?.let { json -> runCatching { JSONObject(json).optJSONObject("display") }.getOrNull() } }
        if (stored.isEmpty()) return null
        fun anyOn(key: String) = stored.any { it.optBoolean(key, false) }
        val phone = JSONObject()
            .put("wavePageTurn", anyOn("wavePageTurn"))
            .put("flipToPause", anyOn("flipToPause"))
        prefs.edit().putString(PhoneKey, phone.toString()).apply()
        return phone
    }

    private fun android.content.SharedPreferences.Editor.putPhoneSettings(display: ReaderDisplaySettings) =
        putString(
            PhoneKey,
            JSONObject()
                .put("wavePageTurn", display.wavePageTurn)
                .put("flipToPause", display.flipToPause)
                .put("tiltPageTurn", display.tiltPageTurn)
                .toString()
        )

    /** Forgets every book's own settings, so all books follow the defaults. */
    fun clearAllBooks() {
        prefs.edit().apply { prefs.all.keys.filter { it.startsWith("book:") }.forEach(::remove) }.apply()
    }

    fun clear(documentId: String) {
        prefs.edit().remove(bookKey(documentId)).apply()
    }

    private fun bookKey(documentId: String) = "book:$documentId"

    private fun encode(settings: BookSettings): String = JSONObject().apply {
        val d = settings.display
        put("display", JSONObject()
            .put("theme", d.theme.name)
            .put("darkPagesInDarkMode", d.darkPagesInDarkMode)
            .put("layout", d.layout.name)
            .put("pagesPerView", d.pagesPerView.name)
            .put("fit", d.fit.name)
            .put("pageTurn", d.pageTurn.name)
            .put("margins", d.margins.name)
            .put("autoHideControls", d.autoHideControls)
            .put("keepScreenOn", d.keepScreenOn)
            .put("edgeEffect", d.edgeEffect)
            .put("volumeKeysTurnPages", d.volumeKeysTurnPages)
            .put("wavePageTurn", d.wavePageTurn)
            .put("flipToPause", d.flipToPause)
            .put("tiltPageTurn", d.tiltPageTurn)
            .put("orientation", d.orientation.name)
            .put("brightness", (d.brightness ?: -1f).toDouble()))
        settings.narration?.let { n ->
            put("narration", JSONObject()
                .put("speechRate", n.speechRate.toDouble())
                .put("voiceName", n.voiceName ?: JSONObject.NULL)
                .put("localeTag", n.localeTag ?: JSONObject.NULL)
                .put("researchPaperMode", n.researchPaperMode)
                .put("useCloudTts", n.useCloudTts)
                .put("storyMode", n.storyMode)
                .put("cloudGender", n.cloudVoice.gender)
                .put("cloudAge", n.cloudVoice.age)
                .put("cloudRegion", n.cloudVoice.region.name)
                .put("pocketSpeakerId", n.pocketSpeakerId)
                .put("pocketLanguage", n.pocketLanguage)
                .put("excludePageFurniture", n.excludePageFurniture)
                .put("ocrMode", n.ocrMode)
                .put("phononLanguage", n.phononLanguage)
                .put("phononSpeaker", n.phononSpeaker))
        }
    }.toString()

    private fun decode(json: String): BookSettings? = runCatching {
        val root = JSONObject(json)
        val d = root.optJSONObject("display") ?: JSONObject()
        val fallback = ReaderDisplaySettings()
        val display = ReaderDisplaySettings(
            theme = d.enum("theme", fallback.theme),
            darkPagesInDarkMode = d.optBoolean("darkPagesInDarkMode", fallback.darkPagesInDarkMode),
            layout = d.enum("layout", fallback.layout),
            pagesPerView = d.enum("pagesPerView", fallback.pagesPerView),
            fit = d.enum("fit", fallback.fit),
            pageTurn = d.enum("pageTurn", fallback.pageTurn),
            margins = d.enum("margins", fallback.margins),
            autoHideControls = d.optBoolean("autoHideControls", fallback.autoHideControls),
            keepScreenOn = d.optBoolean("keepScreenOn", fallback.keepScreenOn),
            edgeEffect = d.optBoolean("edgeEffect", fallback.edgeEffect),
            volumeKeysTurnPages = d.optBoolean("volumeKeysTurnPages", fallback.volumeKeysTurnPages),
            wavePageTurn = d.optBoolean("wavePageTurn", fallback.wavePageTurn),
            flipToPause = d.optBoolean("flipToPause", fallback.flipToPause),
            tiltPageTurn = d.optBoolean("tiltPageTurn", fallback.tiltPageTurn),
            orientation = d.enum("orientation", fallback.orientation),
            brightness = d.optDouble("brightness", -1.0).toFloat().takeIf { it > 0f },
        )
        val narration = root.optJSONObject("narration")?.let { n ->
            val base = NarrationSettings()
            NarrationSettings(
                speechRate = n.optDouble("speechRate", base.speechRate.toDouble()).toFloat(),
                voiceName = n.optNullableString("voiceName"),
                localeTag = n.optNullableString("localeTag"),
                researchPaperMode = n.optBoolean("researchPaperMode", base.researchPaperMode),
                useCloudTts = n.optBoolean("useCloudTts", base.useCloudTts),
                storyMode = n.optBoolean("storyMode", base.storyMode),
                cloudVoice = CloudVoicePreferences(
                    gender = n.optString("cloudGender", base.cloudVoice.gender),
                    age = n.optString("cloudAge", base.cloudVoice.age),
                    region = n.enum("cloudRegion", base.cloudVoice.region),
                ),
                pocketSpeakerId = n.optString("pocketSpeakerId", base.pocketSpeakerId),
                pocketLanguage = n.optString("pocketLanguage", base.pocketLanguage),
                excludePageFurniture = n.optBoolean("excludePageFurniture", base.excludePageFurniture),
                ocrMode = n.optBoolean("ocrMode", base.ocrMode),
                phononLanguage = n.optString("phononLanguage", base.phononLanguage),
                phononSpeaker = n.optString("phononSpeaker", base.phononSpeaker),
            )
        }
        BookSettings(display, narration)
    }.getOrNull()

    private inline fun <reified T : Enum<T>> JSONObject.enum(key: String, fallback: T): T =
        optString(key).let { value -> enumValues<T>().firstOrNull { it.name == value } } ?: fallback

    private fun JSONObject.optNullableString(key: String): String? =
        if (isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }

    private companion object {
        const val DefaultsKey = "defaults"
        const val PhoneKey = "phone"
    }
}
