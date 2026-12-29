package labs.dx.readr

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import labs.dx.core.domain.model.DocumentDescriptor
import labs.dx.core.domain.model.PdfHistoryEntry
import labs.dx.core.ui.theme.ReadrTheme
import labs.dx.readr.ui.home.HomeLibrary
import labs.dx.readr.ui.home.HomeUiState
import labs.dx.readr.ui.reader.ReplyCard
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ReadrOverflowTest {
    @get:Rule val composeRule = createComposeRule()

    @Test
    fun libraryFindsLastOf500LongTitlesAtDoubleTextSize() {
        val entries = List(500) { index ->
            PdfHistoryEntry(
                document = DocumentDescriptor(
                    documentId = index.toString(),
                    uriString = "content://readr-test/$index",
                    displayName = "FILE-$index " + "LongReadingTitle".repeat(13) + ".pdf",
                    mimeType = "application/pdf",
                    sizeBytes = 100_000L
                ),
                lastOpenedAtEpochMillis = 1_700_000_000_000L + index,
                isPinned = index % 2 == 0,
                pinnedAtEpochMillis = null,
                coverImagePath = null
            )
        }
        var opened: String? = null
        composeRule.setContent {
            CompactReadr {
                HomeLibrary(
                    state = HomeUiState(history = entries, continueEntry = entries.first()),
                    onSelectDocument = {},
                    onOpenEntry = { opened = it.document.documentId },
                    onRemoveEntry = {},
                    onTogglePin = {}
                )
            }
        }

        composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(502)
        composeRule.onNodeWithText(entries.last().document.displayName).assertIsDisplayed()
        composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        composeRule.onNode(hasSetTextAction()).performTextInput("FILE-499 ")
        composeRule.onNodeWithText(entries.last().document.displayName).performClick()
        composeRule.runOnIdle { assertEquals("499", opened) }
    }

    @Test
    fun longModelAnswerHasScrollableFullTextAtDoubleTextSize() {
        val tail = "End of the answer"
        val response = "Overflow sample with text to wrap and a singleunbrokenword. ".repeat(1_600) + tail
        composeRule.setContent {
            CompactReadr {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ReplyCard("Question " + "with a long heading ".repeat(30), response)
                }
            }
        }

        composeRule.onNodeWithText("Read full text").performScrollTo().performClick()
        composeRule.onNodeWithText("Full text").assertIsDisplayed()
        val sections = composeRule.onNode(hasScrollToIndexAction())
        // The full-text viewer splits the text into short, lazily measured sections.
        sections.performScrollToNode(hasText(tail, substring = true))
        composeRule.onNodeWithText(tail, substring = true).assertIsDisplayed()
    }

    @Composable
    private fun CompactReadr(content: @Composable () -> Unit) {
        val platformDensity = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(platformDensity.density, 2f)) {
            ReadrTheme {
                Box(Modifier.width(320.dp).fillMaxHeight()) { content() }
            }
        }
    }
}
