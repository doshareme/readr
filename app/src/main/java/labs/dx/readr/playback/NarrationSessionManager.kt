package labs.dx.readr.playback

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import labs.dx.core.domain.model.DocumentDescriptor
import labs.dx.core.domain.model.NarrationHighlight
import labs.dx.core.domain.model.PlaybackState
import labs.dx.core.domain.model.ReadingPosition
import labs.dx.core.domain.repository.NarrationController
import labs.dx.core.domain.repository.OpenPdfResult
import labs.dx.core.domain.repository.PdfDocumentSession
import labs.dx.core.domain.usecase.SaveReadingProgressUseCase
import labs.dx.readr.ui.reader.NarrationSource

/** The book being narrated, for the library's now-playing bar. */
data class NowPlaying(
    val document: DocumentDescriptor,
    val coverPath: String?,
    val playing: Boolean,
    val preparing: Boolean,
    val pageLabel: String,
    val source: NarrationSource,
)

/**
 * Owns narration for the whole app, so it keeps going after the reader closes: the open
 * document session, which text is being narrated (document, summary or guide answer), reading
 * progress, and the controls used by the reader, the library's now-playing bar, the media
 * notification, the lock screen and headset buttons.
 *
 * The reader borrows the session through [openBook]. When the reader closes while narration is
 * running, the session stays open until narration stops; then it is closed.
 */
@Singleton
class NarrationSessionManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val narrationController: NarrationController,
    private val saveReadingProgress: SaveReadingProgressUseCase,
    private val mediaBridge: NarrationMediaBridge,
) : NarrationMediaCommands {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val bookMutex = Mutex()
    private var book: PdfDocumentSession? = null
    private var bookDocument: DocumentDescriptor? = null
    private var auxiliarySession: PdfDocumentSession? = null
    private var readerOpen = false
    private var mediaServiceStarted = false

    private val mutableSource = MutableStateFlow(NarrationSource.DOCUMENT)
    /** What the narration controller is prepared with. */
    val source: StateFlow<NarrationSource> = mutableSource.asStateFlow()

    private val mutableNowPlaying = MutableStateFlow<NowPlaying?>(null)
    val nowPlaying: StateFlow<NowPlaying?> = mutableNowPlaying.asStateFlow()

    val session: PdfDocumentSession? get() = book
    val document: DocumentDescriptor? get() = bookDocument

    init {
        mediaBridge.attach(this)
        narrationController.playbackState
            .combine(narrationController.currentHighlight) { playback, highlight -> playback to highlight }
            .combine(mutableSource) { (playback, highlight), source -> Triple(playback, highlight, source) }
            .onEach { (playback, highlight, source) -> onPlaybackChanged(playback, highlight, source) }
            .launchIn(scope)
    }

    /**
     * Returns the session for [document]: the one already open (and possibly narrating) when it
     * is the same book, otherwise a new one from [open]. Opening a different book stops the
     * narration of the previous one.
     */
    suspend fun openBook(document: DocumentDescriptor, open: suspend () -> OpenPdfResult): OpenPdfResult = bookMutex.withLock {
        readerOpen = true
        val current = book
        if (current != null && bookDocument?.documentId == document.documentId) {
            return@withLock OpenPdfResult.Success(current)
        }
        closeBookLocked()
        val result = open()
        if (result is OpenPdfResult.Success) {
            book = result.session
            bookDocument = document
            if (result.session.documentInfo.hasExtractableText) {
                narrationController.prepare(result.session)
            }
            mutableSource.value = NarrationSource.DOCUMENT
        }
        result
    }

    /** True when [documentId] is the open book and narration is under way. */
    fun isNarrating(documentId: String): Boolean =
        bookDocument?.documentId == documentId && narrationController.playbackState.value.isActive()

    /** The reader left. Keep the book only while it is being narrated. */
    fun readerClosed() {
        readerOpen = false
        if (!narrationController.playbackState.value.isActive()) {
            scope.launch { bookMutex.withLock { closeBookLocked() } }
        }
    }

    /** Prepares narration of the book's text again after a summary or guide answer. */
    suspend fun prepareDocumentIfNeeded(): Boolean {
        if (mutableSource.value == NarrationSource.DOCUMENT) return false
        val activeBook = book ?: return false
        narrationController.stop()
        narrationController.prepare(activeBook)
        mutableSource.value = NarrationSource.DOCUMENT
        closeAuxiliary()
        return true
    }

    suspend fun playAuxiliary(source: NarrationSource, session: PdfDocumentSession) {
        narrationController.stop()
        closeAuxiliary()
        auxiliarySession = session
        narrationController.prepare(session)
        mutableSource.value = source
        narrationController.play(0)
    }

    suspend fun playFromWord(globalWordIndex: Int) {
        prepareDocumentIfNeeded()
        narrationController.interruptAndPlayFromWord(globalWordIndex)
    }

    /** Moves to the previous or next sentence ([useParagraphs] false) or paragraph, and plays. */
    suspend fun seekByBoundary(direction: Int, useParagraphs: Boolean, fallbackWordIndex: Int) {
        prepareDocumentIfNeeded()
        val activeBook = book ?: return
        val startIndex = narrationController.currentWordIndex.value ?: fallbackWordIndex
        var candidate = activeBook.getWordByGlobalIndex(startIndex) ?: return
        val sourceBoundary = if (useParagraphs) candidate.paragraphIndex else candidate.sentenceIndex
        var probeIndex = startIndex
        while (true) {
            probeIndex += direction
            val nextWord = activeBook.getWordByGlobalIndex(probeIndex) ?: break
            val targetBoundary = if (useParagraphs) nextWord.paragraphIndex else nextWord.sentenceIndex
            if (targetBoundary != sourceBoundary) {
                candidate = nextWord
                if (direction < 0) {
                    // Go to the start of that sentence or paragraph.
                    var rewind = candidate
                    while (true) {
                        val previous = activeBook.getWordByGlobalIndex(rewind.globalWordIndex - 1) ?: break
                        val previousBoundary = if (useParagraphs) previous.paragraphIndex else previous.sentenceIndex
                        if (previousBoundary != targetBoundary) break
                        rewind = previous
                    }
                    candidate = rewind
                }
                break
            }
        }
        narrationController.seekToWord(candidate.globalWordIndex, autoPlay = true)
    }

    // region NarrationMediaCommands: notification, lock screen, headset, library bar

    override fun playPause() {
        scope.launch {
            when (narrationController.playbackState.value) {
                is PlaybackState.Playing -> narrationController.pause()
                PlaybackState.Preparing -> narrationController.stop()
                is PlaybackState.Paused -> narrationController.resume()
                else -> narrationController.resume()
            }
        }
    }

    override fun play() {
        val playback = narrationController.playbackState.value
        if (playback !is PlaybackState.Playing && playback != PlaybackState.Preparing) playPause()
    }

    override fun pause() {
        scope.launch {
            if (narrationController.playbackState.value is PlaybackState.Playing) narrationController.pause()
        }
    }

    override fun stop() {
        scope.launch { narrationController.stop() }
    }

    override fun nextParagraph() {
        if (mutableSource.value != NarrationSource.DOCUMENT) return
        scope.launch { seekByBoundary(1, useParagraphs = true, fallbackWordIndex = 0) }
    }

    override fun previousParagraph() {
        if (mutableSource.value != NarrationSource.DOCUMENT) return
        scope.launch { seekByBoundary(-1, useParagraphs = true, fallbackWordIndex = 0) }
    }

    // endregion

    private suspend fun onPlaybackChanged(playback: PlaybackState, highlight: NarrationHighlight?, source: NarrationSource) {
        val document = bookDocument
        val word = highlight?.word?.takeIf { source == NarrationSource.DOCUMENT }
        if (word != null && document != null) {
            saveReadingProgress(
                ReadingPosition(
                    documentId = document.documentId,
                    globalWordIndex = word.globalWordIndex,
                    pageIndex = word.pageIndex,
                    sentenceIndex = word.sentenceIndex,
                    paragraphIndex = word.paragraphIndex,
                    updatedAtEpochMillis = System.currentTimeMillis()
                )
            )
        }
        publish(playback, word, source)
        // Narration ended with the reader closed: nothing needs the book any more.
        if (!readerOpen && !playback.isActive() && playback != PlaybackState.Idle) {
            bookMutex.withLock { if (!readerOpen) closeBookLocked() }
        }
    }

    private fun publish(playback: PlaybackState, word: labs.dx.core.domain.model.PdfWord?, source: NarrationSource) {
        val document = bookDocument
        val playing = playback is PlaybackState.Playing
        val preparing = playback == PlaybackState.Preparing
        val paused = playback is PlaybackState.Paused
        // Shown once narration starts, kept while paused, removed when it stops or finishes.
        val active = document != null && (playing || preparing || (paused && mediaServiceStarted))
        val pageCount = book?.documentInfo?.pageCount ?: 0
        val pageLabel = when {
            source == NarrationSource.SUMMARY -> "Document summary"
            source == NarrationSource.GUIDE -> "Guide answer"
            word != null && pageCount > 0 -> "Page ${word.pageIndex + 1} of $pageCount"
            else -> lastPageLabel ?: "Readr"
        }
        if (source == NarrationSource.DOCUMENT && word != null) lastPageLabel = pageLabel
        val cover = document?.let { coverPath(it.documentId) }
        mediaBridge.update(
            NarrationMediaState(
                active = active,
                playing = playing,
                preparing = preparing,
                title = document?.displayName ?: "Readr",
                subtitle = if (paused) "Paused · $pageLabel" else pageLabel,
                canSkip = source == NarrationSource.DOCUMENT,
                coverPath = cover,
            )
        )
        mutableNowPlaying.value = if (active && document != null) {
            NowPlaying(document, cover, playing, preparing, pageLabel, source)
        } else null
        if (active && !mediaServiceStarted) {
            mediaServiceStarted = true
            NarrationMediaService.start(context)
        } else if (!active) {
            mediaServiceStarted = false
        }
    }

    private var lastPageLabel: String? = null

    private fun coverPath(documentId: String): String? =
        File(File(context.filesDir, "document-covers"), "$documentId.png").takeIf { it.isFile }?.absolutePath

    private suspend fun closeBookLocked() {
        val current = book ?: return
        narrationController.stop()
        closeAuxiliary()
        runCatching { current.close() }
        book = null
        bookDocument = null
        lastPageLabel = null
        mutableSource.value = NarrationSource.DOCUMENT
        mutableNowPlaying.value = null
        mediaBridge.update(NarrationMediaState())
        mediaServiceStarted = false
    }

    private fun closeAuxiliary() {
        runCatching { auxiliarySession?.close() }
        auxiliarySession = null
    }

    private fun PlaybackState.isActive(): Boolean =
        this is PlaybackState.Playing || this is PlaybackState.Paused || this == PlaybackState.Preparing
}
