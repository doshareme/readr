package labs.dx.tts.engine

import java.text.Normalizer
import kotlin.math.abs

/**
 * Turns raw PDF/EPUB text into text Pocket-TTS reads cleanly.
 *
 * Pocket-TTS has no text normalizer of its own, and sherpa-onnx starts a new sentence at every
 * '.', so "3.14", "Dr. Smith" or "e.g." become broken fragments, and digits, symbols and PDF
 * artifacts (ligatures, line-break hyphens, footnote markers) come out as wrong words.
 */
internal object PocketTextNormalizer {

    fun normalize(input: String): String {
        var s = input
        s = s.replace("\u00AD", "") // soft hyphen
        s = s.replace(SuperscriptDigits, "") // footnote markers; NFKC would turn them into digits
        s = Normalizer.normalize(s, Normalizer.Form.NFKC) // ligatures, full-width forms, … -> ...
        s = s.replace(SingleQuotes, "'")
        // Pocket-TTS often misses the end of a sentence that finishes with a closing quote (."),
        // and babbles on; quotation marks add nothing to how it reads, so drop them.
        s = s.replace(DoubleQuotes, " ").replace("\"", " ")
        s = s.replace(LineBreakHyphen, "$1$2")
        s = s.replace(UrlRegex, " link ")
        s = s.replace(EmailRegex) { it.value.replace("@", " at ").replace(".", " dot ") }
        s = s.replace(CitationBrackets, "")
        s = s.replace(InlineFootnoteNumber, "")
        s = expandAbbreviations(s)
        s = s.replace(DottedInitialism) { it.value.replace(".", " ").trim() + " " }
        s = expandCurrency(s)
        s = expandNumbers(s)
        s = expandSymbols(s)
        s = s.replace(Dashes, ", ")
        s = lowercaseShoutedText(s)
        s = s.replace(Whitespace, " ").trim()
        s = s.replace(SpaceBeforePunctuation, "$1")
        s = s.replace(RepeatedPauses, ", ").replace(PauseBeforeStop, "")
        s = s.trimStart(',', ';', ':', ' ')
        s = s.replace(PauseAfterStop, "$1")
        // A clear ending lets the model end the sentence instead of running on into mush.
        if (s.isNotEmpty() && s.last() !in ".!?") s = s.trimEnd(',', ';', ':', ' ') + "."
        return s
    }

    private fun expandAbbreviations(text: String): String {
        var s = text
        for ((regex, replacement) in Abbreviations) {
            val source = s
            s = regex.replace(source) { match ->
                // Keep a full stop when the abbreviation also ends the sentence.
                val rest = source.substring(match.range.last + 1)
                val endsSentence = rest.isBlank() || NextSentenceStart.containsMatchIn(rest)
                if (replacement.sentenceFinal && endsSentence) replacement.text + "." else replacement.text
            }
        }
        return s
    }

    private fun expandCurrency(text: String): String = text.replace(CurrencyRegex) { match ->
        val (major, minor) = CurrencyNames.getValue(match.groupValues[1])
        val amount = match.groupValues[2].replace(",", "")
        val scale = match.groupValues[3].trim().lowercase().let { ScaleWords[it] ?: it }
        if (scale.isNotEmpty()) {
            "$amount $scale ${major.second}"
        } else {
            val whole = amount.substringBefore('.')
            val cents = amount.substringAfter('.', "").take(2).padEnd(2, '0').takeIf { amount.contains('.') }
            val wholeWord = if (whole == "1") major.first else major.second
            buildString {
                append("$whole $wholeWord")
                if (cents != null && cents != "00") {
                    val c = cents.trimStart('0').ifEmpty { "0" }
                    append(" and $c ${if (c == "1") minor.first else minor.second}")
                }
            }
        }
    }

    private fun expandNumbers(text: String): String {
        var s = text
        s = s.replace(YearRange) { "${it.groupValues[1]} to ${it.groupValues[2]}" }
        s = s.replace(NumberRange) { "${it.groupValues[1]} to ${it.groupValues[2]}" }
        s = s.replace(Percent) { "${it.groupValues[1]} percent" }
        s = s.replace(Fraction) { m ->
            val n = m.groupValues[1].toLong()
            val d = m.groupValues[2].toLong()
            CommonFractions[n to d] ?: "${NumberWords.cardinal(n)} over ${NumberWords.cardinal(d)}"
        }
        s = s.replace(ClockTime) { m ->
            val h = m.groupValues[1].toLong()
            val min = m.groupValues[2].toInt()
            val hour = NumberWords.cardinal(h)
            when {
                min == 0 -> "$hour o'clock"
                min < 10 -> "$hour oh ${NumberWords.cardinal(min.toLong())}"
                else -> "$hour ${NumberWords.cardinal(min.toLong())}"
            }
        }
        s = s.replace(Ordinal) { NumberWords.ordinal(it.groupValues[1].toLong()) }
        s = s.replace(Year) { m ->
            val words = NumberWords.year(m.groupValues[1].toInt())
            if (m.groupValues[2].isNotEmpty()) NumberWords.plural(words) else words
        }
        s = s.replace(LetterDigitBoundary, " ")
        s = s.replace(Decimal) { m ->
            val whole = m.groupValues[1].replace(",", "")
            val digits = m.groupValues[2].map { NumberWords.cardinal(it.digitToInt().toLong()) }
            "${spellInteger(whole)} point ${digits.joinToString(" ")}"
        }
        s = s.replace(NegativeNumber) { "minus ${it.groupValues[1]}" }
        s = s.replace(GroupedInteger) { spellInteger(it.value.replace(",", "")) }
        s = s.replace(PlainInteger) { spellInteger(it.value) }
        return s
    }

    private fun spellInteger(digits: String): String =
        if (digits.length <= 15) NumberWords.cardinal(digits.toLong())
        else digits.map { NumberWords.cardinal(it.digitToInt().toLong()) }.joinToString(" ")

    private fun expandSymbols(text: String): String {
        var s = text
        s = s.replace(Regex("°\\s?C\\b"), " degrees Celsius")
        s = s.replace(Regex("°\\s?F\\b"), " degrees Fahrenheit")
        s = s.replace("°", " degrees")
        s = s.replace(Regex("#\\s?(?=\\w)"), "number ")
        s = s.replace(Regex("(?<=\\p{L})/(?=\\p{L})"), " or ")
        for ((symbol, words) in SymbolWords) s = s.replace(symbol, words)
        s = s.replace(Regex("[()\\[\\]{}]"), ", ")
        s = s.replace(Regex("[*†‡•·|_~^<>\\\\/◦▪▫■□●○►▶➢➤✓✔★☆]"), " ")
        return s
    }

    /** Runs of three or more ALL-CAPS words (headings, emphasis) and long ALL-CAPS words are read
     * letter by letter or shouted; lowercasing them keeps them in the normal reading voice. */
    private fun lowercaseShoutedText(text: String): String {
        val tokens = text.split(' ')
        val shouted = tokens.map { token ->
            val letters = token.filter { it.isLetter() }
            letters.length >= 2 && letters.all { it.isUpperCase() }
        }
        val result = tokens.toMutableList()
        var i = 0
        while (i < tokens.size) {
            if (!shouted[i]) { i++; continue }
            var j = i
            while (j < tokens.size && shouted[j]) j++
            val runLength = j - i
            for (k in i until j) {
                val letters = tokens[k].count { it.isLetter() }
                if (runLength >= 3 || letters >= 6) {
                    val lower = tokens[k].lowercase()
                    result[k] = if (k == i) lower.replaceFirstChar { it.uppercase() } else lower
                }
            }
            i = j
        }
        return result.joinToString(" ")
    }

    private data class Replacement(val text: String, val sentenceFinal: Boolean = false)

    private fun abbr(pattern: String, text: String, sentenceFinal: Boolean = false) =
        Regex("(?<![\\p{L}.])$pattern") to Replacement(text, sentenceFinal)

    private val Abbreviations = listOf(
        abbr("e\\.\\s?g\\.", "for example"),
        abbr("i\\.\\s?e\\.", "that is"),
        abbr("etc\\.", "et cetera", sentenceFinal = true),
        abbr("et al\\.", "and others", sentenceFinal = true),
        abbr("vs\\.", "versus"),
        abbr("cf\\.", "compare"),
        abbr("approx\\.", "approximately"),
        abbr("Dr\\.", "Doctor"),
        abbr("Mr\\.", "Mister"),
        abbr("Mrs\\.", "Missus"),
        abbr("Ms\\.", "Miz"),
        abbr("Prof\\.", "Professor"),
        abbr("Jr\\.", "Junior", sentenceFinal = true),
        abbr("Sr\\.", "Senior", sentenceFinal = true),
        abbr("Fig\\.", "Figure"),
        abbr("fig\\.", "figure"),
        abbr("Figs\\.", "Figures"),
        abbr("Eq\\.", "Equation"),
        abbr("Vol\\.", "Volume"),
        abbr("vol\\.", "volume"),
        abbr("Ch\\.", "Chapter"),
        abbr("No\\.(?=\\s?\\d)", "number"),
        abbr("no\\.(?=\\s?\\d)", "number"),
        abbr("pp\\.(?=\\s?\\d)", "pages"),
        abbr("p\\.(?=\\s?\\d)", "page"),
        abbr("a\\.m\\.", "ay em", sentenceFinal = true),
        abbr("p\\.m\\.", "pee em", sentenceFinal = true),
    )

    private val SymbolWords = listOf(
        "&" to " and ",
        "%" to " percent",
        "+" to " plus ",
        "=" to " equals ",
        "@" to " at ",
        "×" to " times ",
        "§" to " section ",
        "€" to " euros",
        "$" to " dollars",
        "£" to " pounds",
        "₹" to " rupees",
    )

    private val CurrencyNames = mapOf(
        "$" to (("dollar" to "dollars") to ("cent" to "cents")),
        "£" to (("pound" to "pounds") to ("penny" to "pence")),
        "€" to (("euro" to "euros") to ("cent" to "cents")),
        "₹" to (("rupee" to "rupees") to ("paisa" to "paise")),
        "¥" to (("yen" to "yen") to ("sen" to "sen")),
    )
    private val ScaleWords = mapOf(
        "k" to "thousand", "m" to "million", "mn" to "million", "b" to "billion", "bn" to "billion",
    )
    private val CommonFractions = mapOf(
        (1L to 2L) to "one half", (1L to 3L) to "one third", (2L to 3L) to "two thirds",
        (1L to 4L) to "one quarter", (3L to 4L) to "three quarters",
    )

    private val SuperscriptDigits = Regex("[\u00B9\u00B2\u00B3\u2070\u2074-\u2079]+")
    private val SingleQuotes = Regex("[\u2018\u2019\u201B\u2032`]")
    private val DoubleQuotes = Regex("[\u201C\u201D\u201F\u2033]")
    private val LineBreakHyphen = Regex("(\\p{L}{2,})- (\\p{Ll}{2,})")
    private val UrlRegex = Regex("(?i)\\b(?:https?://|www\\.)\\S+")
    private val EmailRegex = Regex("\\b[\\w.+-]+@[\\w-]+(?:\\.[\\w-]+)+\\b")
    private val CitationBrackets = Regex("\\[\\d+(?:\\s?[,–-]\\s?\\d+)*]")
    private val InlineFootnoteNumber = Regex("(?<=\\p{Ll}[.,;:!?\"')])\\d{1,3}(?=\\s|$)")
    private val DottedInitialism = Regex("(?<![\\p{L}.])(?:[A-Z]\\.){2,}(?=\\s|$)")
    private val CurrencyRegex = Regex(
        "([$£€₹¥])\\s?(\\d[\\d,]*(?:\\.\\d+)?)(\\s?(?:thousand|million|billion|trillion|[kK]|[mMbB]n?)\\b)?"
    )
    private val YearRange = Regex("\\b(1[1-9]\\d\\d|20\\d\\d)\\s?[-–]\\s?(1[1-9]\\d\\d|20\\d\\d)\\b")
    private val NumberRange = Regex("(?<![\\d.,])(\\d{1,4})\\s?[–-]\\s?(\\d{1,4})(?!\\d|[.,]\\d)")
    private val Percent = Regex("(\\d+(?:\\.\\d+)?)\\s?%")
    private val Fraction = Regex("(?<![\\d/])(\\d{1,3})/(\\d{1,3})(?![\\d/])")
    private val ClockTime = Regex("\\b([01]?\\d|2[0-3]):([0-5]\\d)\\b")
    private val Ordinal = Regex("(?i)\\b(\\d+)(?:st|nd|rd|th)\\b")
    private val Decimal = Regex("(?<![\\d.])(\\d[\\d,]*)\\.(\\d+)\\b")
    private val NegativeNumber = Regex("(?<![\\w])-(\\d)")
    private val Year = Regex("(?<![\\d.,])\\b(1[1-9]\\d\\d|20\\d\\d)(s?)\\b(?![.,]\\d)")
    private val GroupedInteger = Regex("\\b\\d{1,3}(?:,\\d{3})+\\b")
    private val PlainInteger = Regex("\\d+")
    private val Dashes = Regex("\\s*[\u2014\u2013]\\s*|\\s+-{1,2}\\s+")
    private val Whitespace = Regex("\\s+")
    private val SpaceBeforePunctuation = Regex("\\s+([,.;:!?])")
    private val RepeatedPauses = Regex("(?:\\s*,\\s*){2,}")
    private val PauseBeforeStop = Regex(",\\s*(?=[.;:!?])")
    private val PauseAfterStop = Regex("([.!?])\\s*[,;:]+")
    private val NextSentenceStart = Regex("^\\s+[A-Z\"]")
    private val LetterDigitBoundary = Regex("(?<=\\p{L})(?=\\d)|(?<=\\d)(?=\\p{L})")
}

/** Why a segment starts where it does; sets the pause before it. */
internal enum class SegmentBreak { Start, Sentence, Clause, Layout }

/** A span of the raw request text, [start] until [end] (exclusive), spoken as one phrase. */
internal data class TextSegment(val start: Int, val end: Int, val text: String, val breakBefore: SegmentBreak)

/** Splits text into the pieces Pocket-TTS generates one at a time. Each piece is at most one
 * sentence, or one clause of a long sentence, so the model never runs long enough to drift. */
internal object PocketTextSegmenter {
    private val SentencePunctuation = Regex("[.!?…]+[\"'”’)\\]]*(?=\\s|$)")
    private val ClauseConjunction = Regex(",\\s+(?=(?:and|or|but|so|yet|nor)\\s)")
    private val Semicolon = Regex(";\\s+")
    private val InlineBullet = Regex("(?<=\\s)[•◦▪▫■□●○►▶➢➤✓✔★☆](?=\\s)")
    private val Initials = Regex("^[\"'“‘(]*(?:\\p{L}\\.)+$")
    private val Enumerator = Regex("^\\(?(?:\\d{1,3}|[a-zA-Z]|[ivxlcdm]{1,5})[.)]$")
    private val Abbreviations = setOf(
        "mr.", "mrs.", "ms.", "dr.", "prof.", "st.", "jr.", "sr.", "vs.", "e.g.", "i.e.", "cf.",
        "fig.", "figs.", "eq.", "vol.", "ch.", "no.", "pp.", "p.", "approx.", "dept.", "gen.", "col.",
        "lt.", "sgt.", "capt.", "mt.", "inc.", "ltd.", "co.", "corp.", "jan.", "feb.", "aug.", "sept.",
        "oct.", "nov.", "dec.", "et al.",
    )

    /**
     * Cuts a paragraph into phrases at sentence ends (. ? !), before the conjunction of a
     * "<y>, and <x>" clause (also or/but/so/yet/nor) and after semicolons when both sides can
     * stand alone, and at list items and table cells (line breaks from the chunker, or inline
     * bullets). Offsets refer to [text], so playback can highlight each phrase as it is heard.
     */
    fun segments(text: String, minClauseChars: Int = 20): List<TextSegment> {
        val cuts = sortedMapOf<Int, SegmentBreak>()
        text.forEachIndexed { i, c -> if (c == '\n') cuts[i + 1] = SegmentBreak.Layout }
        InlineBullet.findAll(text).forEach { cuts.putIfAbsent(it.range.first, SegmentBreak.Layout) }
        SentencePunctuation.findAll(text).forEach { match ->
            val tokenStart = text.lastIndexOfAny(charArrayOf(' ', '\n'), match.range.first) + 1
            val token = text.substring(tokenStart, match.range.last + 1)
            if (!endsSentence(text, tokenStart, token)) return@forEach
            cuts.putIfAbsent(match.range.last + 1, SegmentBreak.Sentence)
        }
        val clauseCuts = (ClauseConjunction.findAll(text).map { it.range.last + 1 } +
            Semicolon.findAll(text).map { it.range.last + 1 }).toSortedSet()

        // Clause cuts only where both resulting halves are long enough to be spoken on their own.
        val hardCuts = cuts.keys.toList()
        for (cut in clauseCuts) {
            val previousHard = hardCuts.lastOrNull { it <= cut } ?: 0
            val nextHard = hardCuts.firstOrNull { it > cut } ?: text.length
            val previousAny = (cuts.keys.filter { it < cut }.maxOrNull() ?: 0).coerceAtLeast(previousHard)
            if (cut - previousAny >= minClauseChars && nextHard - cut >= minClauseChars) {
                cuts.putIfAbsent(cut, SegmentBreak.Clause)
            }
        }

        val result = mutableListOf<TextSegment>()
        var segmentStart = 0
        var kind = SegmentBreak.Start
        for ((cut, cutKind) in cuts + (text.length to SegmentBreak.Start)) {
            if (cut <= segmentStart) continue
            addSegment(text, segmentStart, cut, kind, result)
            segmentStart = cut
            kind = cutKind
        }
        if (segmentStart < text.length) addSegment(text, segmentStart, text.length, kind, result)
        return result
    }

    private fun addSegment(text: String, from: Int, to: Int, kind: SegmentBreak, out: MutableList<TextSegment>) {
        var start = from
        var end = to
        while (start < end && text[start].isWhitespace()) start++
        while (end > start && text[end - 1].isWhitespace()) end--
        if (start >= end) return
        val segment = text.substring(start, end)
        if (segment.none { it.isLetterOrDigit() }) return
        // The first real segment of the text keeps the Start kind.
        out += TextSegment(start, end, segment, if (out.isEmpty() && kind != SegmentBreak.Layout) SegmentBreak.Start else kind)
    }

    private fun endsSentence(text: String, tokenStart: Int, token: String): Boolean {
        if (token.endsWith("...") || token.endsWith("…") || token.last() in "!?\"'”’)]") return true
        val bare = token.trimStart('"', '\'', '“', '‘', '(', '[')
        if (bare.lowercase() in Abbreviations || Initials.matches(bare)) return false
        // "1." or "a)" opening a list line is an enumerator, not the end of a sentence.
        val lineStart = tokenStart == 0 || text[tokenStart - 1] == '\n'
        return !(lineStart && Enumerator.matches(bare))
    }

    private val SentenceEnd = Regex("(?<=[.!?][\"')\\]]?)\\s+")
    private val ClauseBreak = Regex("[,;:.!?](?=\\s)")

    fun split(text: String, maxChars: Int = 140, minChars: Int = 30): List<String> {
        val sentences = text.split(SentenceEnd).map { it.trim() }.filter { it.isNotEmpty() }
        val merged = mutableListOf<String>()
        for (sentence in sentences) {
            val last = merged.lastOrNull()
            // A very short sentence ("Hi.", "Chapter one.") is merged into its neighbour; splitLong
            // below keeps the result within maxChars.
            if (last != null && last.length < minChars) {
                merged[merged.lastIndex] = "$last $sentence"
            } else {
                merged += sentence
            }
        }
        if (merged.size >= 2 && merged.last().length < minChars) {
            val tail = merged.removeAt(merged.lastIndex)
            merged[merged.lastIndex] = "${merged.last()} $tail"
        }
        return merged.flatMap { splitLong(it, maxChars) }
    }

    private fun splitLong(sentence: String, maxChars: Int): List<String> {
        val pieces = mutableListOf<String>()
        var rest = sentence
        while (rest.length > maxChars) {
            val window = rest.substring(0, maxChars + 1)
            val minCut = (maxChars * 0.4).toInt()
            // Prefer the clause break closest to the middle of the allowed window.
            val clauseCut = ClauseBreak.findAll(window)
                .map { it.range.last + 1 }
                .filter { it >= minCut }
                .minByOrNull { abs(it - maxChars * 0.7) }
            val cut = clauseCut ?: window.lastIndexOf(' ').takeIf { it >= minCut } ?: maxChars
            pieces += rest.substring(0, cut).trim()
            rest = rest.substring(cut).trim()
        }
        if (rest.isNotEmpty()) pieces += rest
        return pieces
    }
}

internal object NumberWords {
    private val Ones = listOf(
        "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
        "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen",
    )
    private val Tens = listOf("", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
    private val Scales = listOf(
        1_000_000_000_000L to "trillion", 1_000_000_000L to "billion", 1_000_000L to "million", 1_000L to "thousand",
    )

    fun cardinal(value: Long): String {
        if (value < 0) return "minus ${cardinal(-value)}"
        if (value < 20) return Ones[value.toInt()]
        if (value < 100) {
            val tens = Tens[(value / 10).toInt()]
            return if (value % 10 == 0L) tens else "$tens-${Ones[(value % 10).toInt()]}"
        }
        if (value < 1_000) {
            val rest = value % 100
            val head = "${Ones[(value / 100).toInt()]} hundred"
            return if (rest == 0L) head else "$head ${cardinal(rest)}"
        }
        for ((scale, name) in Scales) {
            if (value >= scale) {
                val rest = value % scale
                val head = "${cardinal(value / scale)} $name"
                return if (rest == 0L) head else "$head ${cardinal(rest)}"
            }
        }
        return value.toString()
    }

    fun year(year: Int): String = when {
        year in 2000..2009 -> if (year == 2000) "two thousand" else "two thousand ${cardinal((year % 100).toLong())}"
        year % 100 == 0 -> "${cardinal((year / 100).toLong())} hundred"
        year % 100 < 10 -> "${cardinal((year / 100).toLong())} oh ${cardinal((year % 100).toLong())}"
        else -> "${cardinal((year / 100).toLong())} ${cardinal((year % 100).toLong())}"
    }

    fun ordinal(value: Long): String {
        val words = cardinal(value)
        val splitAt = maxOf(words.lastIndexOf(' '), words.lastIndexOf('-')) + 1
        val head = words.substring(0, splitAt)
        val last = words.substring(splitAt)
        val ordinalLast = when {
            last == "one" -> "first"
            last == "two" -> "second"
            last == "three" -> "third"
            last == "five" -> "fifth"
            last == "eight" -> "eighth"
            last == "nine" -> "ninth"
            last == "twelve" -> "twelfth"
            last.endsWith("y") -> last.dropLast(1) + "ieth"
            else -> last + "th"
        }
        return head + ordinalLast
    }

    fun plural(words: String): String = when {
        words.endsWith("y") -> words.dropLast(1) + "ies"
        words.endsWith("x") -> words + "es"
        else -> words + "s"
    }
}
