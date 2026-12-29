package dev.qiyan.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.*
import androidx.compose.foundation.content.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*

internal class EditorDraft {
    val field = TextFieldState()
    val images = mutableStateListOf<PastedImage>()
    val pending
        get() = images.count { it.thumbnail == null }

    var problem by mutableStateOf<String?>(null)
    var submission: Draft? = null
    var revision = 0L
        private set

    fun changed() {
        revision++
        submission = null
    }

    val trackChanges = InputTransformation {
        if (!asCharSequence().contentEquals(originalText)) changed()
    }

    fun replace(text: String) {
        changed()
        field.setTextAndPlaceCursorAtEnd(text)
    }

    fun acknowledge(sentRevision: Long, sent: List<PastedImage>) {
        if (revision == sentRevision) replace("")
        sent.forEach(::remove)
        submission = null
    }

    val text
        get() = field.text.toString()

    fun remove(image: PastedImage) {
        if (images.remove(image)) {
            image.job?.cancel()
            image.grant = null
            image.file.delete()
            changed()
        }
    }

    fun clear() {
        images.toList().forEach(::remove)
    }
}

internal class PastedImage(val file: File, var grant: Any?) {
    var job: Job? = null
    var thumbnail by mutableStateOf<Bitmap?>(null)
    var name = ""
    var uploaded: String? = null
}

private const val MAX_BYTES = 32 * 1024 * 1024

// Keep the temporary content grant alive only while making an app-private copy.
// Detect format from the bytes, not a name or MIME type supplied by a keyboard.
private suspend fun copyImage(context: Context, uri: Uri, file: File): Pair<Bitmap, String> {
    val job = currentCoroutineContext()
    val stream = requireNotNull(context.contentResolver.openInputStream(uri))
    stream.use { input ->
        file.outputStream().use { output ->
            val buffer = ByteArray(32768)
            var size = 0
            while (true) {
                job.ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                size += count
                require(size <= MAX_BYTES)
                output.write(buffer, 0, count)
            }
        }
    }
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, options)
    val ext =
        when (options.outMimeType) {
            "image/png" -> "png"
            "image/jpeg" -> "jpg"
            "image/gif" -> "gif"
            "image/webp" -> "webp"
            "image/bmp" -> "bmp"
            else -> error("Unsupported image")
        }
    require(
        options.outWidth in 1..32000 &&
            options.outHeight in 1..32000 &&
            options.outWidth.toLong() * options.outHeight <= 100_000_000
    )
    options.inJustDecodeBounds = false
    options.inSampleSize = 1
    while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 384) options
        .inSampleSize *= 2
    val bitmap = requireNotNull(BitmapFactory.decodeFile(file.path, options))
    return bitmap to "pasted-image.$ext"
}

internal fun Context.pasteCache() = File(cacheDir, "image-drafts")

internal fun stageImage(
    context: Context,
    scope: CoroutineScope,
    draft: EditorDraft,
    uri: Uri,
    grant: Any,
    current: () -> Boolean,
) {
    if (draft.images.size >= 4) {
        draft.problem = "Attach up to four pasted images per message."
        return
    }
    // Reserve the position before resolving content from a possibly slow provider.
    val image = PastedImage(File(context.pasteCache(), UUID.randomUUID().toString()), grant)
    draft.images.add(image)
    draft.changed()
    draft.problem = null
    image.job = scope.launch {
        var keep = false
        try {
            val (bitmap, name) =
                withContext(Dispatchers.IO) {
                    image.file.parentFile!!.mkdirs()
                    copyImage(context, uri, image.file)
                }
            if (current() && image in draft.images) {
                image.name = name
                image.thumbnail = bitmap
                keep = true
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (current() && image in draft.images)
                draft.problem =
                    "Cannot paste image. Try a PNG, JPEG, GIF, WebP or BMP up to 32 MiB."
        } finally {
            image.grant = null
            image.job = null
            if (!keep) {
                draft.remove(image)
                image.file.delete()
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
internal fun Modifier.receiveImages(client: Client, session: Session) = contentReceiver { content ->
    content.consume { item ->
        val uri = item.uri
        if (
            uri?.scheme != "content" ||
                !content.clipEntry.clipData.description.hasMimeType("image/*")
        )
            false
        else {
            client.paste(session, uri, content)
            true
        }
    }
}

@Composable
internal fun PastedImages(draft: EditorDraft, sending: Boolean) {
    draft.problem?.let { message ->
        TextButton(onClick = { draft.problem = null }) {
            Text(message, color = MaterialTheme.colorScheme.error)
        }
    }
    if (draft.images.isEmpty()) return
    Row(
        Modifier.horizontalScroll(rememberScrollState()).padding(start = 12.dp, top = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        draft.images.forEachIndexed { index, image ->
            Box(Modifier.size(84.dp).clip(RoundedCornerShape(14.dp))) {
                val thumbnail = image.thumbnail
                if (thumbnail == null)
                    CircularProgressIndicator(
                        Modifier.align(Alignment.Center).size(30.dp),
                        strokeWidth = 2.dp,
                    )
                else
                    Image(
                        thumbnail.asImageBitmap(),
                        "Pasted image ${index + 1}",
                        Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    )
                FilledTonalIconButton(
                    onClick = { draft.remove(image) },
                    enabled = !sending,
                    modifier = Modifier.align(Alignment.TopEnd).size(36.dp),
                ) {
                    Icon(Icons.Default.Close, "Remove image ${index + 1}", Modifier.size(18.dp))
                }
            }
        }
    }
}
