package dev.qiyan.app

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.util.Size
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okio.BufferedSink

class Attachment(private val context: Context, private val uri: Uri) : RequestBody() {
    override fun contentType() = "application/octet-stream".toMediaType()

    override fun isOneShot() = true

    override fun writeTo(sink: BufferedSink) {
        val stream =
            context.contentResolver.openInputStream(uri)
                ?: throw java.io.IOException("Cannot open file")
        stream.use {
            val buffer = ByteArray(32768)
            var size = 0
            while (true) {
                val n = it.read(buffer)
                if (n < 0) break
                size += n
                if (size > 32 * 1024 * 1024) throw java.io.IOException("Too large")
                sink.write(buffer, 0, n)
            }
        }
    }
}

@Composable
fun Attach(client: Client, session: Session) {
    val activity = LocalActivity.current as MainActivity
    val screen = activity.screen
    val resolver = activity.contentResolver
    IconButton(
        onClick = { activity.chooseDocument(client, session) },
        enabled = client.online && !client.uploading && !client.sending,
    ) {
        if (client.uploading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        else Icon(Icons.Default.Add, contentDescription = "Attach file or image")
    }
    val target = screen.document?.takeIf { it.matches(client) } ?: return
    val uri = target.uri ?: return
    fun dismiss() {
        if (screen.document === target) screen.document = null
    }
    var name by remember(uri) { mutableStateOf("file") }
    var thumbnail by remember(uri) { mutableStateOf<android.graphics.Bitmap?>(null) }
    LaunchedEffect(uri) {
        val (label, image) =
            withContext(Dispatchers.IO) {
                val label = runCatching {
                    resolver
                        .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { if (it.moveToFirst()) it.getString(0) else null }
                }
                    .getOrNull()
                val image = runCatching {
                    if (
                        Build.VERSION.SDK_INT >= 29 &&
                            resolver.getType(uri)?.startsWith("image/") == true
                    )
                        resolver.loadThumbnail(uri, Size(560, 420), null)
                    else null
                }
                    .getOrNull()
                label to image
            }
        name = label?.take(150) ?: "file"
        thumbnail = image
    }
    AlertDialog(
        onDismissRequest = ::dismiss,
        title = { Text("Attach to " + session.title + "?") },
        text = {
            Column {
                thumbnail?.let {
                    Image(it.asImageBitmap(), null, Modifier.fillMaxWidth().heightIn(max = 200.dp))
                }
                Text(name, Modifier.padding(vertical = 10.dp))
                Text(
                    "Upload to your QiYan server and add the file path to this draft. The file stays on the server even if you discard the draft."
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (screen.document === target && target.matches(client))
                        client.upload(session, uri, name)
                    dismiss()
                },
                enabled = client.online && !client.uploading && !client.sending,
            ) {
                Text("Upload")
            }
        },
        dismissButton = { TextButton(onClick = ::dismiss) { Text("Cancel") } },
    )
}
