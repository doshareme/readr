package labs.dx.readr.ui.reader

import android.graphics.RectF
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import labs.dx.core.domain.model.PdfWord
import labs.dx.core.ui.theme.GlassSurface
import java.text.Normalizer

/** One match of the search query, on one page. */
data class SearchHit(
    val pageIndex: Int,
    /** Highlight boxes in page points, one per line the match spans. */
    val rects: List<RectF>,
    /** A few words around the match, for the results list. */
    val snippet: String,
    /** Where the match sits within [snippet]. */
    val matchInSnippet: IntRange,
)

/** Progress and results of a search through the document's text (OCR text included). */
data class DocumentSearch(
    val query: String = "",
    val hits: List<SearchHit> = emptyList(),
    val searching: Boolean = false,
    val pagesSearched: Int = 0,
    val pageCount: Int = 0,
    /** Pages that turned out to have no text at all; with OCR off these are likely scans. */
    val pagesWithoutText: Int = 0,
    /** Stopped early after [MaxSearchHits] matches. */
    val truncated: Boolean = false,
)

internal const val MaxSearchHits = 2_000

/**
 * Folds text for matching: case and accents are ignored, apostrophes dropped ("don't" = "dont"),
 * and other punctuation becomes a space, so "self-control" matches "self control".
 */
internal fun searchKey(text: String): String {
    val folded = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD)
    val out = StringBuilder(folded.length)
    for (c in folded) {
        when {
            Character.getType(c) == Character.NON_SPACING_MARK.toInt() -> Unit
            c == '\'' || c == '\u2019' || c == '\u02BC' -> Unit
            c.isLetterOrDigit() -> out.append(c)
            out.isNotEmpty() && out.last() != ' ' -> out.append(' ')
        }
    }
    return out.trimEnd().toString()
}

/** True when [query] is worth searching: two characters, or one ideograph (CJK). */
internal fun isSearchable(query: String): Boolean {
    val key = searchKey(query)
    return key.length >= 2 || key.any { Character.isIdeographic(it.code) }
}

/**
 * Finds [query] in a page's [words], as a phrase across word boundaries and also inside words
 * ("habit" finds "habits"). Returns ranges of indices into [words], in reading order.
 */
internal fun findMatches(words: List<PdfWord>, query: String): List<IntRange> {
    val needle = searchKey(query)
    if (needle.isEmpty() || words.isEmpty()) return emptyList()
    val text = StringBuilder()
    val tokenStart = ArrayList<Int>(words.size)
    val tokenWord = ArrayList<Int>(words.size)
    words.forEachIndexed { index, word ->
        val key = searchKey(word.text)
        if (key.isEmpty()) return@forEachIndexed
        if (text.isNotEmpty()) text.append(' ')
        tokenStart += text.length
        tokenWord += index
        text.append(key)
    }
    fun tokenAt(offset: Int): Int {
        var low = 0
        var high = tokenStart.size - 1
        while (low < high) {
            val mid = (low + high + 1) / 2
            if (tokenStart[mid] <= offset) low = mid else high = mid - 1
        }
        return low
    }
    val matches = mutableListOf<IntRange>()
    var from = 0
    while (true) {
        val at = text.indexOf(needle, from)
        if (at < 0) break
        matches += tokenWord[tokenAt(at)]..tokenWord[tokenAt(at + needle.length - 1)]
        from = at + needle.length
    }
    return matches
}

/** Builds the [SearchHit] for words [range] of a page. */
internal fun searchHit(pageIndex: Int, words: List<PdfWord>, range: IntRange): SearchHit {
    val from = (range.first - SnippetWordsBefore).coerceAtLeast(0)
    val to = (range.last + SnippetWordsAfter).coerceAtMost(words.lastIndex)
    val snippet = StringBuilder()
    if (from > 0) snippet.append("… ")
    var matchStart = 0
    var matchEnd = 0
    for (i in from..to) {
        if (i == range.first) matchStart = snippet.length
        snippet.append(words[i].text)
        if (i == range.last) matchEnd = snippet.length
        if (i < to) snippet.append(' ')
    }
    if (to < words.lastIndex) snippet.append(" …")
    return SearchHit(
        pageIndex = pageIndex,
        rects = words.subList(range.first, range.last + 1).lineRects(),
        snippet = snippet.toString(),
        matchInSnippet = matchStart until matchEnd,
    )
}

private const val SnippetWordsBefore = 5
private const val SnippetWordsAfter = 8

/**
 * Search bar shown in place of the reader's top bar: query field, a match counter with previous
 * and next, a status line (progress, OCR, no matches) and a list of matches with their context.
 */
@Composable
internal fun DocumentSearchBar(
    search: DocumentSearch,
    query: String,
    onQueryChange: (String) -> Unit,
    current: Int,
    showResults: Boolean,
    onShowResults: (Boolean) -> Unit,
    ocrPage: Int?,
    onUseOcr: (() -> Unit)?,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onSelect: (Int) -> Unit,
    onSubmit: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val colors = MaterialTheme.colorScheme
    val hits = search.hits
    val active = isSearchable(query)
    // The results describe this query only once the (debounced) search has picked it up.
    val upToDate = search.query == query

    Column(modifier) {
        GlassSurface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), textHeavy = true) {
            Column(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onClose) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Close search")
                    }
                    Box(Modifier.weight(1f).padding(horizontal = 4.dp), contentAlignment = Alignment.CenterStart) {
                        if (query.isEmpty()) {
                            Text(
                                "Search in document",
                                style = MaterialTheme.typography.bodyLarge,
                                color = colors.onSurfaceVariant,
                            )
                        }
                        BasicTextField(
                            value = query,
                            onValueChange = {
                                onQueryChange(it)
                                onShowResults(true)
                            },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
                            cursorBrush = SolidColor(colors.primary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = {
                                focusManager.clearFocus()
                                onSubmit()
                            }),
                            modifier = Modifier.fillMaxWidth().focusRequester(focus),
                        )
                    }
                    if (query.isNotEmpty()) {
                        IconButton(onClick = {
                            onQueryChange("")
                            runCatching { focus.requestFocus() }
                        }) {
                            Icon(Icons.Outlined.Close, contentDescription = "Clear search")
                        }
                    }
                    if (active && upToDate && hits.isNotEmpty()) {
                        Text(
                            text = "${(current + 1).coerceAtLeast(0)}/${hits.size}${if (search.searching || search.truncated) "+" else ""}",
                            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                            color = colors.onSurfaceVariant,
                            modifier = Modifier
                                .padding(horizontal = 2.dp)
                                .semantics { liveRegion = LiveRegionMode.Polite }
                                .clickable(onClickLabel = "Show all matches") { onShowResults(!showResults) }
                                .padding(horizontal = 4.dp, vertical = 6.dp),
                        )
                        IconButton(onClick = onPrevious) {
                            Icon(Icons.Outlined.KeyboardArrowUp, contentDescription = "Previous match")
                        }
                        IconButton(onClick = onNext) {
                            Icon(Icons.Outlined.KeyboardArrowDown, contentDescription = "Next match")
                        }
                    }
                }
                val status = searchStatus(search, active, upToDate, ocrPage)
                if (status != null) {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            status,
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                        )
                        val noTextPages = upToDate && !search.searching && search.pagesWithoutText > 0
                        if (noTextPages && onUseOcr != null) {
                            TextButton(onClick = onUseOcr, contentPadding = PaddingValues(horizontal = 10.dp)) {
                                Text("Use OCR")
                            }
                        }
                    }
                }
                if (active && upToDate && search.searching && search.pageCount > 0) {
                    LinearProgressIndicator(
                        progress = { search.pagesSearched / search.pageCount.toFloat() },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 6.dp),
                        drawStopIndicator = {},
                        gapSize = 0.dp,
                    )
                }
            }
        }
        AnimatedVisibility(
            visible = showResults && active && upToDate && hits.isNotEmpty(),
            enter = fadeIn() + expandVertically(expandFrom = Alignment.Top),
            exit = fadeOut() + shrinkVertically(shrinkTowards = Alignment.Top),
        ) {
            GlassSurface(
                Modifier.fillMaxWidth().padding(top = 6.dp),
                shape = RoundedCornerShape(20.dp),
                textHeavy = true,
            ) {
                val listState = rememberLazyListState()
                LaunchedEffect(Unit) { if (current > 0) listState.scrollToItem(current) }
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp),
                    contentPadding = PaddingValues(vertical = 6.dp),
                ) {
                    itemsIndexed(hits, key = { index, _ -> index }) { index, hit ->
                        SearchResultRow(
                            hit = hit,
                            selected = index == current,
                            onClick = {
                                focusManager.clearFocus()
                                onSelect(index)
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchResultRow(hit: SearchHit, selected: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            "${hit.pageIndex + 1}",
            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
            color = if (selected) colors.primary else colors.onSurfaceVariant,
            modifier = Modifier.width(32.dp).padding(top = 2.dp),
        )
        Text(
            highlightedSnippet(hit, colors.primary),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

private fun highlightedSnippet(hit: SearchHit, accent: androidx.compose.ui.graphics.Color): AnnotatedString =
    buildAnnotatedString {
        val text = hit.snippet
        val range = hit.matchInSnippet
        if (range.isEmpty() || range.last >= text.length) {
            append(text)
            return@buildAnnotatedString
        }
        append(text.substring(0, range.first))
        withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = accent)) {
            append(text.substring(range.first, range.last + 1))
        }
        append(text.substring(range.last + 1))
    }

private fun searchStatus(search: DocumentSearch, active: Boolean, upToDate: Boolean, ocrPage: Int?): String? {
    if (!active) return null
    if (!upToDate) return "Searching…"
    val count = search.hits.size
    val found = if (count == 1) "1 match" else "$count matches"
    return when {
        search.searching && ocrPage != null -> "Recognising text · page ${ocrPage + 1}" + if (count > 0) " · $found" else ""
        search.searching -> "Searching page ${search.pagesSearched + 1} of ${search.pageCount}" + if (count > 0) " · $found" else ""
        search.truncated -> "Showing the first $count matches"
        count == 0 && search.pagesWithoutText > 0 ->
            "No matches. ${pagesNoun(search.pagesWithoutText)} no text to search."
        count == 0 -> "No matches"
        search.pagesWithoutText > 0 -> "${pagesNoun(search.pagesWithoutText)} no text to search."
        else -> null
    }
}

private fun pagesNoun(count: Int) = if (count == 1) "1 page has" else "$count pages have"
