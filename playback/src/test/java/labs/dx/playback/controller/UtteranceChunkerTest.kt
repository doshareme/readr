package labs.dx.playback.controller

import android.graphics.Bitmap
import android.graphics.RectF
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import labs.dx.core.domain.model.DocumentDescriptor
import labs.dx.core.domain.model.NarrationSettings
import labs.dx.core.domain.model.NarrationVoice
import labs.dx.core.domain.model.PdfDocumentInfo
import labs.dx.core.domain.model.PdfPageInfo
import labs.dx.core.domain.model.PdfWord
import labs.dx.core.domain.model.PlaybackState
import labs.dx.core.domain.model.PocketTtsModelStatus
import labs.dx.core.domain.model.ReaderError
import labs.dx.core.domain.repository.PdfDocumentSession
import labs.dx.tts.engine.PocketTtsEngine
import labs.dx.tts.engine.TtsEngine
import labs.dx.tts.engine.TtsEngineInitResult
import labs.dx.tts.engine.TtsEvent
import labs.dx.tts.engine.TtsSpeakRequest
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class UtteranceChunkerTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun buildChunk_keepsSentenceBoundaries_whenPossible() = runTest {
        val chunker = UtteranceChunker(maxChars = 24, stopAtParagraphBoundary = false)
        val words = listOf(
            fakeWord("Hello", 0, 0),
            fakeWord("world.", 1, 0),
            fakeWord("Next", 2, 1),
            fakeWord("sentence.", 3, 1)
        )

        val chunk = chunker.buildChunk(0) { index -> words.getOrNull(index) }

        assertThat(chunk).isNotNull()
        assertThat(chunk!!.text).isEqualTo("Hello world.")
        assertThat(chunk.words.map { it.globalWordIndex }).containsExactly(0, 1).inOrder()
    }

    @Test
    fun playbackController_updatesCurrentWord_fromRangeCallbacks() = runTest {
        val engine = FakeTtsEngine()
        val controller = NarrationPlaybackController(engine)
        val words = listOf(
            fakeWord("Hello", 0, 0),
            fakeWord("world.", 1, 0),
            fakeWord("Again", 2, 1)
        )
        val session = FakeSession(words)

        controller.initialize()
        controller.prepare(session)
        controller.play(0)
        advanceUntilIdle()

        val request = engine.lastRequest!!
        engine.emit(TtsEvent.Started(request.utteranceId))
        engine.emit(TtsEvent.Range(request.utteranceId, 6, 11))
        advanceUntilIdle()

        assertThat(controller.playbackState.value).isEqualTo(PlaybackState.Playing(1))
        assertThat(controller.currentHighlight.value?.word?.text).isEqualTo("world.")
    }

    @Test
    fun pocketChunker_endsAtTargetSentence_andNeverCrossesParagraphs() = runTest {
        val chunker = UtteranceChunker(maxChars = 320, maxWords = 60, stopAtParagraphBoundary = true, targetChars = 20, splitAtClauses = true)
        val words = listOf(
            fakeWord("Chapter", 0, 0, paragraph = 0),
            fakeWord("One", 1, 0, paragraph = 0),
            fakeWord("It", 2, 1, paragraph = 1),
            fakeWord("was", 3, 1, paragraph = 1),
            fakeWord("a", 4, 1, paragraph = 1),
            fakeWord("bright", 5, 1, paragraph = 1),
            fakeWord("day.", 6, 1, paragraph = 1),
            fakeWord("Then", 7, 2, paragraph = 1),
            fakeWord("rain.", 8, 2, paragraph = 1),
        )

        val heading = chunker.buildChunk(0) { words.getOrNull(it) }
        val sentence = chunker.buildChunk(2) { words.getOrNull(it) }

        assertThat(heading!!.text).isEqualTo("Chapter One")
        assertThat(sentence!!.text).isEqualTo("It was a bright day.")
    }

    @Test
    fun pocketChunker_oneSentencePerChunk_ignoringAbbreviationsAndInitials() = runTest {
        val chunker = UtteranceChunker(maxChars = 320, maxWords = 60, stopAtParagraphBoundary = true, targetChars = 1, splitAtClauses = true)
        val words = "Dr. J. Smith arrived late. He sat down.".split(' ').mapIndexed { i, w -> fakeWord(w, i, 0) }

        val first = chunker.buildChunk(0) { words.getOrNull(it) }
        val second = chunker.buildChunk(first!!.words.size) { words.getOrNull(it) }

        assertThat(first.text).isEqualTo("Dr. J. Smith arrived late.")
        assertThat(second!!.text).isEqualTo("He sat down.")
    }

    @Test
    fun pocketChunker_cutsLongSentenceAtClause() = runTest {
        val chunker = UtteranceChunker(maxChars = 40, maxWords = 60, stopAtParagraphBoundary = true, splitAtClauses = true)
        val words = "When the long storm finally ended, everyone went outside to look".split(' ')
            .mapIndexed { i, w -> fakeWord(w, i, 0) }

        val chunk = chunker.buildChunk(0) { words.getOrNull(it) }

        assertThat(chunk!!.text).isEqualTo("When the long storm finally ended,")
    }

    @Test
    fun playbackController_queuesNextChunk_onNeedsNext() = runTest {
        val engine = FakeTtsEngine()
        val controller = NarrationPlaybackController(engine)
        val words = listOf(
            fakeWord("First.", 0, 0, paragraph = 0),
            fakeWord("Second.", 1, 1, paragraph = 1)
        )
        controller.initialize()
        controller.updateSettings(NarrationSettings(voiceName = PocketTtsEngine.VoiceName))
        controller.prepare(FakeSession(words))
        controller.play(0)
        advanceUntilIdle()
        val first = engine.lastRequest!!
        assertThat(first.text).isEqualTo("First.")

        engine.emit(TtsEvent.Started(first.utteranceId))
        engine.emit(TtsEvent.NeedsNext(first.utteranceId))
        advanceUntilIdle()

        val queued = engine.lastRequest!!
        assertThat(queued.text).isEqualTo("Second.")
        assertThat(queued.enqueue).isTrue()
        assertThat(queued.continuesParagraph).isFalse()
    }

    @Test
    fun layoutBreaks_detectListItemsTableCellsAndShortLines() {
        val line1 = WordBox(0f, 0f, 300f, 10f)
        // Running text wrapping onto the next line: not a break.
        assertThat(isLayoutBreak("the", line1, "quick", WordBox(0f, 14f, 40f, 24f), rightmostEdge = 300f)).isFalse()
        // New line starting with a bullet or an enumerator: list item.
        assertThat(isLayoutBreak("rules:", line1, "•", WordBox(0f, 14f, 5f, 24f), 300f)).isTrue()
        assertThat(isLayoutBreak("rules:", line1, "2)", WordBox(0f, 14f, 10f, 24f), 300f)).isTrue()
        // Same line, wide gap: table cell.
        assertThat(isLayoutBreak("Name", WordBox(0f, 40f, 40f, 50f), "Price", WordBox(200f, 40f, 240f, 50f), 300f)).isTrue()
        // Same line, normal gap: not a break.
        assertThat(isLayoutBreak("Name", WordBox(0f, 40f, 40f, 50f), "and", WordBox(44f, 40f, 70f, 50f), 300f)).isFalse()
        // Short unpunctuated line followed by a capitalised line: table row / list line.
        assertThat(isLayoutBreak("greens", WordBox(60f, 40f, 110f, 50f), "Name", WordBox(0f, 54f, 40f, 64f), 300f)).isTrue()
    }

    @Test
    fun playbackController_marksContinuationOfLongParagraph() = runTest {
        val engine = FakeTtsEngine()
        val controller = NarrationPlaybackController(engine)
        // 260 one-word sentences in one paragraph: more than one Pocket chunk (1,200 chars max).
        val words = (0 until 260).map { fakeWord("Word$it.", it, it, paragraph = 3) }
        controller.initialize()
        controller.updateSettings(NarrationSettings(voiceName = PocketTtsEngine.VoiceName))
        controller.prepare(FakeSession(words))
        controller.play(0)
        advanceUntilIdle()
        val first = engine.lastRequest!!
        assertThat(first.continuesParagraph).isFalse()

        engine.emit(TtsEvent.NeedsNext(first.utteranceId))
        advanceUntilIdle()

        val firstLastWord = first.text.substringAfterLast(' ').removeSuffix(".").removePrefix("Word").toInt()
        assertThat(engine.lastRequest!!.text).startsWith("Word${firstLastWord + 1}.")
        assertThat(engine.lastRequest!!.continuesParagraph).isTrue()
    }

    private fun fakeWord(
        text: String,
        index: Int,
        sentenceIndex: Int,
        paragraph: Int = 0
    ): PdfWord {
        return PdfWord(
            text = text,
            pageIndex = 0,
            boundingBox = RectF(0f, 0f, 10f, 10f),
            normalizedText = text.lowercase(),
            globalWordIndex = index,
            sentenceIndex = sentenceIndex,
            paragraphIndex = paragraph
        )
    }
}

private class FakeTtsEngine : TtsEngine {
    private val mutableEvents = MutableSharedFlow<TtsEvent>(extraBufferCapacity = 16)
    override val events: SharedFlow<TtsEvent> = mutableEvents
    override val pocketTtsModelStatus = MutableStateFlow<PocketTtsModelStatus>(PocketTtsModelStatus.NotInstalled)
    var lastRequest: TtsSpeakRequest? = null

    override suspend fun initialize(): TtsEngineInitResult {
        return TtsEngineInitResult.Success(
            voices = listOf(
                NarrationVoice(
                    voiceName = "local",
                    displayName = "Local",
                    localeTag = "en-US",
                    requiresNetwork = false,
                    isInstalled = true
                )
            ),
            supportsRangeCallbacks = true
        )
    }

    override suspend fun applySettings(settings: NarrationSettings): Result<Unit> = Result.success(Unit)

    override suspend fun speak(request: TtsSpeakRequest): Result<Unit> {
        lastRequest = request
        return Result.success(Unit)
    }

    override suspend fun stop() = Unit

    override fun shutdown() = Unit

    suspend fun emit(event: TtsEvent) {
        mutableEvents.emit(event)
    }
}

private class FakeSession(
    private val words: List<PdfWord>
) : PdfDocumentSession {
    override val documentInfo: PdfDocumentInfo = PdfDocumentInfo(
        document = DocumentDescriptor("doc", "uri", "Sample.pdf", "application/pdf", 10L),
        pageCount = 1,
        isEncrypted = false,
        hasExtractableText = true
    )

    override suspend fun getPageInfo(pageIndex: Int): PdfPageInfo = PdfPageInfo(pageIndex, 100, 100, 0)

    override suspend fun getPageLayoutDebugInfo(pageIndex: Int) = null

    override suspend fun renderPage(pageIndex: Int, targetWidthPx: Int): Bitmap {
        error("Not needed in this test")
    }

    override suspend fun setResearchPaperMode(enabled: Boolean) = Unit
    override suspend fun setExcludePageFurniture(enabled: Boolean) = Unit

    override suspend fun requestPageAnalysis(pageIndex: Int, urgent: Boolean, resetQueue: Boolean) = Unit

    override suspend fun prefetchPageAnalysis(anchorPageIndex: Int) = Unit

    override suspend fun getWordsForPage(pageIndex: Int): List<PdfWord> = words

    override suspend fun getWordByGlobalIndex(globalWordIndex: Int): PdfWord? {
        return words.firstOrNull { it.globalWordIndex == globalWordIndex }
    }

    override suspend fun getTotalWordCount(): Int = words.size

    override suspend fun findWordAt(pageIndex: Int, pdfX: Float, pdfY: Float): PdfWord? = words.firstOrNull()

    override fun close() = Unit
}
