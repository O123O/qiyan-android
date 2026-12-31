package dev.qiyan.app

import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.*

// A user-initiated transfer may open another app. Never relaunch it on resume.
// Cancellation can precede first dispatch, so don't rely on the body's finally.
internal class FileTransfer(private val scope: CoroutineScope, private val resumed: () -> Boolean) {
    private var job by mutableStateOf<Job?>(null)
    val busy get() = job != null

    fun cancel() {
        val old = job
        job = null
        old?.cancel()
    }

    fun launch(action: suspend () -> Unit) {
        if (busy || !resumed()) return
        val next = scope.launch(start = CoroutineStart.LAZY) { action() }
        job = next
        next.invokeOnCompletion { if (job === next) job = null }
        next.start()
    }

    fun download(
        activity: MainActivity,
        viewer: Viewer,
        session: Session,
        target: FileTarget,
        progress: (Float) -> Unit,
        onPickerOpened: () -> Unit = {},
    ) = launch {
        progress(0f)
        val full = viewer.client.preview(session, target.file.path, false, saveOnly = true, progress = progress)
        when (full) {
            is FileResult.Failed -> Toast.makeText(activity, full.reason, Toast.LENGTH_SHORT).show()
            is FileResult.Ready -> try {
                if (full.truncated)
                    Toast.makeText(activity, "Update the server to download the complete file.", Toast.LENGTH_LONG).show()
                else if (resumed() && viewer.client.hosts.current === viewer.client) {
                    activity.saveCopy(target, full)
                    onPickerOpened()
                }
            } finally {
                full.discard()
            }
        }
    }
}

@Composable
internal fun rememberTransfer(): FileTransfer {
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val transfer = remember(scope, lifecycle) {
        FileTransfer(scope) { lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { transfer.cancel() }
    return transfer
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FileMenu(viewer: Viewer, target: FileTarget, session: Session) {
    val activity = LocalActivity.current as MainActivity
    val transfer = rememberTransfer()
    var progress by remember { mutableFloatStateOf(0f) }
    val dismiss = {
        transfer.cancel()
        viewer.menu = null
    }
    ModalBottomSheet(onDismissRequest = dismiss) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
                Text(target.file.name, style = MaterialTheme.typography.titleLarge, maxLines = 2,
                    overflow = TextOverflow.Ellipsis)
                Text(viewer.client.name + " · " + session.title, style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary)
                SelectionContainer {
                    Text(target.file.path, Modifier.padding(vertical = 12.dp), maxLines = 4,
                        overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                }
            }
            HorizontalDivider()
            if (transfer.busy) {
                if (progress > 0f) LinearProgressIndicator({ progress }, Modifier.fillMaxWidth())
                else LinearProgressIndicator(Modifier.fillMaxWidth())
                TextButton(onClick = dismiss, modifier = Modifier.fillMaxWidth()) { Text("Cancel download") }
            } else {
                ListItem(
                    headlineContent = { Text("Open") },
                    leadingContent = { Glyph(Symbol.Eye) },
                    modifier = Modifier.clickable {
                        viewer.menu = null
                        viewer.current = target
                    },
                )
                ListItem(
                    headlineContent = { Text("Copy path") },
                    leadingContent = { Glyph(Symbol.Copy) },
                    modifier = Modifier.clickable(onClick = copyAction(target.file.path, dismiss)),
                )
                ListItem(
                    headlineContent = { Text("Download") },
                    leadingContent = { Glyph(Symbol.Download) },
                    modifier = Modifier.clickable {
                        transfer.download(activity, viewer, session, target, { progress = it }) {
                            viewer.menu = null
                        }
                    },
                )
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}
