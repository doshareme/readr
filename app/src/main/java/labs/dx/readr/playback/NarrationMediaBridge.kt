package labs.dx.readr.playback

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What the media notification shows. */
data class NarrationMediaState(
    /** False when nothing is being narrated; the notification and service go away. */
    val active: Boolean = false,
    val playing: Boolean = false,
    val preparing: Boolean = false,
    val title: String = "",
    val subtitle: String = "",
    /** Paragraph skipping applies to the document, not to a summary or guide answer. */
    val canSkip: Boolean = true,
    /** The book's cover image (its first page), shown as the notification and lock screen art. */
    val coverPath: String? = null,
)

/** Controls the open reader exposes to the notification, lock screen and headset buttons. */
interface NarrationMediaCommands {
    fun playPause()
    fun play()
    fun pause()
    fun stop()
    fun nextParagraph()
    fun previousParagraph()
}

/**
 * Connects the reader (which owns narration) with [NarrationMediaService] (which owns the
 * notification and media session), so playback can be controlled while the app is in the
 * background.
 */
@Singleton
class NarrationMediaBridge @Inject constructor() {
    private val mutableState = MutableStateFlow(NarrationMediaState())
    val state: StateFlow<NarrationMediaState> = mutableState.asStateFlow()

    @Volatile
    var commands: NarrationMediaCommands? = null
        private set

    fun attach(commands: NarrationMediaCommands) {
        this.commands = commands
    }

    fun detach(commands: NarrationMediaCommands) {
        if (this.commands !== commands) return
        this.commands = null
        mutableState.value = NarrationMediaState()
    }

    fun update(state: NarrationMediaState) {
        mutableState.value = state
    }
}
