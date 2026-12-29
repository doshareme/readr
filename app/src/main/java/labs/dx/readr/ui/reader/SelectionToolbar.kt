package labs.dx.readr.ui.reader

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.graphics.Rect
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalView

internal enum class SelectionAction { Highlight, Note, Copy, Share, Listen, SelectPage }

/**
 * Shows the system's floating text-selection toolbar over [selection]: Readr's own actions,
 * then Copy, Share and the text actions other apps provide to every app (Translate, Search,
 * dictionaries and so on, through ACTION_PROCESS_TEXT), just as for selected text elsewhere.
 */
@Composable
internal fun SelectionToolbar(
    selection: PageSelection?,
    visible: Boolean,
    canListen: Boolean,
    onAction: (SelectionAction, PageSelection) -> Unit,
    onDismiss: () -> Unit,
) {
    val view = LocalView.current
    val currentOnAction by rememberUpdatedState(onAction)
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    DisposableEffect(selection, visible, canListen) {
        if (selection == null || !visible) return@DisposableEffect onDispose { }
        var closedByUs = false
        val callback = object : ActionMode.Callback2() {
            override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
                var order = 0
                fun add(id: Int, title: String) = menu.add(Menu.NONE, id, order++, title)
                    .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
                add(IdHighlight, "Highlight")
                add(IdNote, "Add note")
                add(IdCopy, view.context.getString(android.R.string.copy))
                add(IdShare, "Share")
                if (canListen) add(IdListen, "Listen")
                add(IdSelectPage, view.context.getString(android.R.string.selectAll))
                processTextActivities(view.context).forEachIndexed { index, (label, intent) ->
                    menu.add(Menu.NONE, IdProcessTextBase + index, order++, label).apply {
                        this.intent = intent
                        setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
                    }
                }
                return true
            }

            override fun onPrepareActionMode(mode: ActionMode, menu: Menu) = false

            override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
                val action = when (item.itemId) {
                    IdHighlight -> SelectionAction.Highlight
                    IdNote -> SelectionAction.Note
                    IdCopy -> SelectionAction.Copy
                    IdShare -> SelectionAction.Share
                    IdListen -> SelectionAction.Listen
                    IdSelectPage -> SelectionAction.SelectPage
                    else -> null
                }
                if (action != null) {
                    currentOnAction(action, selection)
                } else {
                    item.intent?.let { intent ->
                        val launch = Intent(intent).putExtra(Intent.EXTRA_PROCESS_TEXT, selection.text)
                            .putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true)
                        try {
                            view.context.startActivity(launch)
                        } catch (_: ActivityNotFoundException) {
                            Toast.makeText(view.context, "That app is no longer available.", Toast.LENGTH_SHORT).show()
                        } catch (_: SecurityException) {
                            Toast.makeText(view.context, "That app can’t be opened from here.", Toast.LENGTH_SHORT).show()
                        }
                        currentOnDismiss()
                    }
                }
                return true
            }

            override fun onDestroyActionMode(mode: ActionMode) {
                // Dismissed by the system (back, or touching elsewhere): drop the selection.
                if (!closedByUs) currentOnDismiss()
            }

            override fun onGetContentRect(mode: ActionMode, view: View, outRect: Rect) {
                val bounds = selection.windowBounds()
                if (bounds == null) {
                    outRect.set(0, 0, view.width, 1)
                    return
                }
                val location = IntArray(2)
                view.getLocationInWindow(location)
                outRect.set(bounds)
                outRect.offset(-location[0], -location[1])
            }
        }
        val mode = view.startActionMode(callback, ActionMode.TYPE_FLOATING)
        onDispose {
            closedByUs = true
            mode?.finish()
        }
    }
}

internal fun copyToClipboard(context: Context, text: String) {
    val clipboard = context.getSystemService(ClipboardManager::class.java)
    clipboard.setPrimaryClip(ClipData.newPlainText("Readr selection", text))
}

internal fun shareText(context: Context, text: String, subject: String?) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    subject?.let { send.putExtra(Intent.EXTRA_SUBJECT, it) }
    context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

/** Apps offering text actions (ACTION_PROCESS_TEXT), as the system selection menu lists them. */
private fun processTextActivities(context: Context): List<Pair<CharSequence, Intent>> {
    val packageManager = context.packageManager
    val query = Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain")
    val activities = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        packageManager.queryIntentActivities(query, PackageManager.ResolveInfoFlags.of(0))
    } else {
        @Suppress("DEPRECATION")
        packageManager.queryIntentActivities(query, 0)
    }
    return activities
        .filter { it.activityInfo.exported || it.activityInfo.packageName == context.packageName }
        .map { info ->
            info.loadLabel(packageManager) to Intent(query).setClassName(info.activityInfo.packageName, info.activityInfo.name)
        }
}

private const val IdHighlight = 1
private const val IdNote = 2
private const val IdCopy = 3
private const val IdShare = 4
private const val IdListen = 5
private const val IdSelectPage = 6
private const val IdProcessTextBase = 100
