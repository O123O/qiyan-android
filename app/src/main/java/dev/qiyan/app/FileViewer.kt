package dev.qiyan.app

import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.util.LruCache
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.flow.first
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

internal data class FileTarget(val key: String, val mapping: String, val file: Destination.File) {
    fun session(client: Client) = client.sessions.find { it.key == key && it.mapping == mapping }
}

internal class Viewer(val client: Client, val chat: Session) {
    var relayed by mutableStateOf<Pair<FileTarget, Boolean>?>(null)
    var menu by mutableStateOf<FileTarget?>(null)
    private val locks = Array(16) { Mutex() }

    private fun lock(target: FileTarget) = locks[target.hashCode() and 15]

    var lastRefresh by mutableStateOf<FileTarget?>(null, neverEqualPolicy())
        private set

    // Both the sender and reply can reference the same image. Recheck the cache
    // under a shared lock before taking one of the two download slots.
    suspend fun thumbnail(target: FileTarget, session: Session): Bitmap? =
        lock(target).withLock {
            images.get(target)
                ?: slots.withPermit {
                    (client.preview(session, target.file.path, true) as? FileResult.Ready)
                        ?.bitmap
                        ?.also {
                            images.put(target, it)
                        }
                }
        }

    suspend fun refresh(target: FileTarget, ready: FileResult.Ready) {
        if (ready.bitmap == null) return
        val thumbnail =
            withContext(Dispatchers.Default) { decodeImage(ready.bytes, true, ready.file) } ?: return
        lock(target).withLock {
            images.put(target, thumbnail)
            lastRefresh = target
        }
    }

    var current by mutableStateOf<FileTarget?>(null)
    var web by mutableStateOf<Destination.Web?>(null)
    var copyPath by mutableStateOf<String?>(null)
    var entering by mutableStateOf(false)
    private val slots = Semaphore(2)
    val images =
        object : LruCache<FileTarget, Bitmap>(8 * 1024 * 1024) {
            override fun sizeOf(key: FileTarget, value: Bitmap) = value.allocationByteCount
        }

    fun open(session: Session, destination: Destination, more: Boolean = false) {
        when (destination) {
            is Destination.Web -> web = destination
            is Destination.File ->
                if (client.readOnly) copyPath = destination.path
                else {
                    val target = FileTarget(session.key, session.mapping, destination)
                    // Relayed messages carry only a nickname. It may now point
                    // at a different project than the one that wrote the reply.
                    if (session.key != chat.key) relayed = target to more
                    else if (more) menu = target
                    else current = target
                }
        }
    }
}

@Composable
internal fun FileActions(viewer: Viewer, session: Session) {
    val context = LocalContext.current
    viewer.copyPath?.let { path ->
        val close = { viewer.copyPath = null }
        AlertDialog(
            onDismissRequest = close,
            title = { Text("File path") },
            text = { Text(path, Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(onClick = copyAction(path, close)) { Text("Copy path") } },
            dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
        )
    }
    viewer.web?.let { link ->
        AlertDialog(
            onDismissRequest = { viewer.web = null },
            title = { Text("Open in browser?") },
            text = {
                Column {
                    Text(link.host, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    SelectionContainer {
                        Text(link.url, Modifier.verticalScroll(rememberScrollState()))
                    }
                }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = copyAction(link.url) { viewer.web = null }) { Text("Copy address") }
                    TextButton(onClick = { viewer.web = null }) { Text("Cancel") }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewer.web = null
                        val intent =
                            Intent(Intent.ACTION_VIEW, link.url.toUri())
                                .addCategory(Intent.CATEGORY_BROWSABLE)
                        try {
                            context.startActivity(intent)
                        } catch (_: RuntimeException) {
                            Toast.makeText(context, "No browser available", Toast.LENGTH_SHORT)
                                .show()
                        }
                    }
                ) {
                    Text("Open browser")
                }
            },
        )
    }
    if (viewer.client.readOnly) return
    viewer.menu?.let { target ->
        val active = target.session(viewer.client)
        if (active == null) LaunchedEffect(target) { viewer.menu = null }
        else key(target) { FileMenu(viewer, target, active) }
    }
    viewer.relayed?.let { (target, more) ->
        val active = target.session(viewer.client)
        if (active == null) LaunchedEffect(target) { viewer.relayed = null }
        else
            AlertDialog(
                onDismissRequest = { viewer.relayed = null },
                title = { Text("Open in ${active.title}?") },
                text = {
                    Text(
                        "This reply came from a worker. Its project may have changed. Open ${target.file.name} in the current project?"
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            viewer.relayed = null
                            if (more) viewer.menu = target else viewer.current = target
                        }
                    ) {
                        Text("Open")
                    }
                },
                dismissButton = {
                    Row {
                        TextButton(onClick = copyAction(target.file.path) { viewer.relayed = null }) { Text("Copy path") }
                        TextButton(onClick = { viewer.relayed = null }) { Text("Cancel") }
                    }
                },
            )
    }
    if (viewer.entering) {
        var path by remember { mutableStateOf("") }
        val file = destination(path.trim()) as? Destination.File
        val activity = LocalActivity.current as MainActivity
        val transfer = rememberTransfer()
        var progress by remember { mutableFloatStateOf(0f) }
        val cancel = {
            transfer.cancel()
            viewer.entering = false
        }
        AlertDialog(
            onDismissRequest = cancel,
            title = { Text("Preview a file") },
            text = {
                Column {
                    Text(
                        if (session.worker) "Enter a path in this project or a recent upload."
                        else "Enter the path of a recent upload."
                    )
                    Spacer(Modifier.height(14.dp))
                    OutlinedTextField(
                        path,
                        { path = it },
                        singleLine = true,
                        enabled = !transfer.busy,
                        modifier = Modifier.testTag("file-path"),
                        label = { Text("File path") },
                        placeholder = {
                            Text(if (session.worker) "docs/report.pdf" else "Upload path")
                        },
                    )
                    if (transfer.busy) {
                        if (progress > 0f) LinearProgressIndicator({ progress }, Modifier.fillMaxWidth())
                        else LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                }
            },
            dismissButton = { TextButton(onClick = cancel) { Text("Cancel") } },
            confirmButton = {
                Row {
                    TextButton(
                        enabled = file != null && !transfer.busy,
                        onClick = {
                            if (file != null) {
                                val target = FileTarget(session.key, session.mapping, file)
                                transfer.download(activity, viewer, session, target, { progress = it }) {
                                    viewer.entering = false
                                }
                            }
                        },
                    ) { Text("Download") }
                    Button(
                        enabled = file != null && !transfer.busy,
                        onClick = {
                            if (file != null) {
                                viewer.entering = false
                                viewer.open(session, file)
                            }
                        },
                    ) { Text("Preview") }
                }
            },
        )
    }
    viewer.current?.let { target ->
        val active = target.session(viewer.client)
        if (active == null) LaunchedEffect(target) { viewer.current = null }
        else key(target) {
            var source by remember { mutableStateOf(false) }
            if (target.file.isHtml && !source)
                HtmlDialog(viewer, target, active) { source = true }
            else FileDialog(viewer, target, active)
        }
    }
}

@Composable
internal fun MessageContent(
    viewer: Viewer,
    session: Session,
    body: String,
    plain: Boolean = false,
) {
    val thumbnails = !viewer.client.readOnly && session.key == viewer.chat.key
    val parts =
        remember(body, thumbnails) {
            if (thumbnails) messagePieces(body) else listOf(MessagePiece(body, emptyList()))
        }
    parts.forEachIndexed { index, part ->
        if (index > 0) Spacer(Modifier.height(8.dp))
        val open = MessageLinks(
            open = { viewer.open(session, it) },
            menu = { viewer.open(session, it, more = true) },
        )
        if (plain) Paragraph(part.text, open, plain = true) else Markdown(part.text, open)
        for (file in part.images) {
            val target = FileTarget(session.key, session.mapping, file)
            key(target) { InlineImage(viewer, target, session) }
        }
    }
}

@Composable
private fun InlineImage(viewer: Viewer, target: FileTarget, session: Session) {
    val owner = LocalLifecycleOwner.current
    var image by remember { mutableStateOf(viewer.images.get(target)) }
    var failed by remember { mutableStateOf(false) }
    val online = viewer.client.online && !viewer.client.showingCache
    val refresh = viewer.lastRefresh
    if (refresh == target)
        SideEffect {
            viewer.images.get(target)?.let {
                image = it
                failed = false
            }
        }
    LaunchedEffect(owner, online) {
        if (!online || image != null || failed) return@LaunchedEffect
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            delay(220)
            if (image == null && !failed) {
                image = viewer.thumbnail(target, session)
                failed = image == null
            }
        }
    }
    Surface(
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.padding(top = 8.dp).widthIn(max = 420.dp).fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Column(
            Modifier.combinedClickable(
                onClick = { viewer.current = target },
                onLongClickLabel = "File options",
                onLongClick = { viewer.menu = target },
            )
        ) {
            val bmp = image
            if (bmp != null)
                Image(
                    bmp.asImageBitmap(),
                    "Image " + target.file.name,
                    Modifier.fillMaxWidth().heightIn(min = 72.dp, max = 268.dp),
                    contentScale = ContentScale.Fit,
                )
            Row(
                Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (bmp == null && online && !failed)
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                else Glyph(Symbol.Eye, size = 18)
                Text(
                    target.file.name,
                    Modifier.weight(1f).padding(start = 9.dp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelLarge,
                )
                Text(
                    if (failed) "Retry" else "View",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@Composable
private fun HtmlDialog(viewer: Viewer, target: FileTarget, session: Session, source: () -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val transfer = rememberTransfer()
    val opening = transfer.busy
    var progress by remember { mutableFloatStateOf(0f) }
    var error by remember { mutableStateOf<String?>(null) }
    val close = {
        transfer.cancel()
        viewer.current = null
    }

    fun open(choose: Boolean) {
        transfer.launch {
            progress = 0f
            error = null
            try {
                val client = viewer.client
                val result = client.preview(session, target.file.path, false, complete = true) { progress = it }
                when {
                    result is FileResult.Failed -> error = result.reason
                    result !is FileResult.Ready || result.truncated ->
                        error = "Incomplete HTML file. Update the server or open the source."
                    else -> {
                        var prepared: Intent? = null
                        try {
                            if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@launch
                            withContext(Dispatchers.IO) {
                                prepared = context.htmlIntent(result.bytes, result.file)
                            }
                            if (
                                target.session(client) == null ||
                                    client.readOnly ||
                                    client.hosts.current !== client ||
                                    !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                            ) return@launch
                            context.openHtml(requireNotNull(prepared), choose)
                            prepared = null
                        } finally {
                            result.discard()
                            prepared?.let { context.discardHtml(it) }
                        }
                        close()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = "Could not open this file. Try View source or install an HTML viewer."
            }
        }
    }

    AlertDialog(
        onDismissRequest = close,
        title = { Text("Open HTML in browser?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Only open files you trust. The browser or HTML viewer can run scripts and " +
                        "load external content. Linked project files are not included."
                )
                Text(target.file.name, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                Text(viewer.client.name + " · " + session.title)
                FlowRow {
                    TextButton(onClick = copyAction(target.file.path, close), enabled = !opening) {
                        Glyph(Symbol.Copy)
                        Spacer(Modifier.width(6.dp))
                        Text("Copy path")
                    }
                    TextButton(enabled = !opening, onClick = { open(true) }) { Text("Open with…") }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (opening) {
                    if (progress > 0f) LinearProgressIndicator({ progress }, Modifier.fillMaxWidth())
                    else LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = source, enabled = !opening) { Text("View source") }
                TextButton(onClick = close) { Text("Cancel") }
            }
        },
        confirmButton = {
            Button(enabled = !opening, onClick = { open(false) }) { Text("Open browser") }
        },
    )
}

@Composable
private fun FileDialog(viewer: Viewer, target: FileTarget, session: Session) {
    val activity = LocalActivity.current as MainActivity
    val transfer = rememberTransfer()
    val close = {
        transfer.cancel()
        viewer.current = null
    }
    Dialog(
        onDismissRequest = close,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        // Load from the dialog composition so even a fast local response updates
        // the observing window when switching directly from the path prompt.
        var result by remember { mutableStateOf<FileResult?>(null) }
        var attempt by remember { mutableIntStateOf(0) }
        val owner = LocalLifecycleOwner.current
        var progress by remember { mutableFloatStateOf(0f) }
        val savingFull = transfer.busy
        DisposableEffect(target) {
            onDispose { (result as? FileResult.Ready)?.discard() }
        }
        LaunchedEffect(target, attempt, owner) {
            owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                if (result == null) {
                    progress = 0f
                    // The activity may resume before the server handshake completes.
                    snapshotFlow { viewer.client.online }.first { it }
                    val loaded = viewer.client.preview(session, target.file.path, false) { progress = it }
                    result = loaded
                    if (loaded is FileResult.Ready) viewer.refresh(target, loaded)
                }
            }
        }
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding()) {
                Row(
                    Modifier.padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = close) { Icon(Icons.Default.Close, "Close preview") }
                    Column(Modifier.weight(1f)) {
                        Text(
                            target.file.name,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            viewer.client.name + " · " + session.title,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    val ready = result as? FileResult.Ready
                    if (ready != null && !ready.truncated)
                        TextButton(onClick = { activity.saveCopy(target, ready) }) {
                            Text("Save a copy")
                        }
                    else if (ready != null && viewer.client.previewStream)
                        TextButton(
                            enabled = !savingFull,
                            onClick = {
                                transfer.download(activity, viewer, session, target, { progress = it })
                            },
                        ) {
                            Text("Save full file")
                        }
                }
                HorizontalDivider()
                if (savingFull) {
                    if (progress > 0f) LinearProgressIndicator({ progress }, Modifier.fillMaxWidth())
                    else LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    when (val item = result) {
                        null ->
                            if (!viewer.client.online) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text("Waiting for connection…")
                                    TextButton(onClick = viewer.client::refresh) { Text("Reconnect") }
                                }
                            } else if (progress > 0f) CircularProgressIndicator(progress = { progress })
                            else CircularProgressIndicator()
                        is FileResult.Failed ->
                            Column(
                                Modifier.padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text(item.reason)
                                TextButton(
                                    onClick = {
                                        result = null
                                        attempt++
                                    }
                                ) {
                                    Text("Retry")
                                }
                            }
                        is FileResult.Ready ->
                            when {
                                item.bitmap != null -> ZoomImage(item.bitmap, target.file.name)
                                item.kind == "text" -> TextFile(target.file, item, viewer)
                                item.kind == "pdf" && Build.VERSION.SDK_INT >= 28 ->
                                    PdfDocument(item)
                                else ->
                                    Text(
                                        "Use Save a copy to view this file in another app.",
                                        Modifier.padding(24.dp),
                                    )
                            }
                    }
                }
            }
        }
    }
}

@Composable
private fun TextFile(file: Destination.File, item: FileResult.Ready, viewer: Viewer) {
    val text = remember(item) { item.bytes.toString(Charsets.UTF_8) }
    val extension = file.name.substringAfterLast('.', "").lowercase()
    val markdown = extension in setOf("md", "markdown", "mdx")
    val code = extension in codeExtensions || file.name in setOf("Makefile", "Dockerfile")
    var rendered by remember { mutableStateOf(markdown) }
    Column(Modifier.fillMaxSize().padding(horizontal = 18.dp)) {
        if (item.truncated)
            Text(
                "Partial preview · beginning of file only",
                Modifier.padding(top = 12.dp),
                color = MaterialTheme.colorScheme.secondary,
            )
        if (markdown)
            TextButton(onClick = { rendered = !rendered }) {
                Text(if (rendered) "Show source" else "Render Markdown")
            }
        if (rendered) {
            val parts by produceState<List<Block>?>(null, text) {
                value = withContext(Dispatchers.Default) { previewBlocks(text) }
            }
            val content = parts
            if (content == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            else LazyColumn(
                Modifier.fillMaxWidth().testTag("markdown-preview"),
                contentPadding = PaddingValues(vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(content, contentType = { it.javaClass }) {
                    // A document can use relative paths. Offer the path without resolving
                    // it against a different project root or replacing the current preview.
                    val link: (Destination) -> Unit = { dest ->
                        when (dest) {
                            is Destination.Web -> viewer.web = dest
                            is Destination.File -> viewer.copyPath = dest.path
                        }
                    }
                    MarkdownBlock(it, MessageLinks(link, link))
                }
            }
        } else {
            Column(
                Modifier.fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 14.dp)
            ) {
                if (code) CodePreview(text)
                else
                    SelectionContainer {
                        Text(
                            text.ifEmpty { "Empty file" },
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
            }
        }
    }
}

@Composable
private fun ZoomImage(bitmap: Bitmap, label: String) {
    var scale by remember(bitmap) { mutableFloatStateOf(1f) }
    var shift by remember(bitmap) { mutableStateOf(Offset.Zero) }
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val transform = rememberTransformableState { zoom, pan, _ ->
            scale = (scale * zoom).coerceIn(1f, 6f)
            val x = width * (scale - 1) / 2
            val y = height * (scale - 1) / 2
            shift = Offset((shift.x + pan.x).coerceIn(-x, x), (shift.y + pan.y).coerceIn(-y, y))
        }
        Image(
            bitmap.asImageBitmap(),
            label,
            Modifier.fillMaxSize()
                .transformable(transform)
                .pointerInput(bitmap) {
                    detectTapGestures(
                        onDoubleTap = {
                            scale = if (scale > 1f) 1f else 2.5f
                            shift = Offset.Zero
                        }
                    )
                }
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = shift.x
                    translationY = shift.y
                },
            contentScale = ContentScale.Fit,
        )
    }
}

@Composable
private fun PdfDocument(content: FileResult.Ready) {
    val context = LocalContext.current.applicationContext
    var count by remember { mutableIntStateOf(0) }
    var index by remember { mutableIntStateOf(0) }
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(content) {
        try {
            context.withPdf(content) { pdf, total ->
                count = total
                snapshotFlow { index }
                    .collect { i ->
                        bitmap = null
                        bitmap = withContext(Dispatchers.IO) { checkNotNull(pdf.page(i)) }
                    }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
    }
    Column(Modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxWidth()
                .weight(1f)
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(10.dp),
            contentAlignment = Alignment.Center,
        ) {
            val page = bitmap
            if (failed) Text("Cannot display this PDF. Try saving a copy.")
            else if (page == null) CircularProgressIndicator()
            else ZoomImage(page, "PDF page " + (index + 1))
        }
        if (count > 0 && !failed)
            Row(
                Modifier.fillMaxWidth().padding(10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = { index-- }, enabled = index > 0 && bitmap != null) {
                    Text("Previous")
                }
                Text("Page ${index+1} of $count")
                TextButton(onClick = { index++ }, enabled = index < count - 1 && bitmap != null) {
                    Text("Next")
                }
            }
    }
}

private val codeExtensions =
    "kt kts java js jsx mjs cjs ts tsx py go rs c cpp cc h hpp swift rb sh sql json xml yaml yml html htm css scss toml ini cfg diff patch"
        .split(" ")
        .toSet()

// Keep individual Markdown renders bounded even for a truncated 128 KiB response.
internal fun markdownChunks(text: String): List<String> {
    val result = mutableListOf<String>()
    var start = 0
    while (text.length - start > 65536) {
        val limit = start + 65536
        var end = text.lastIndexOf("\n\n", limit - 2) + 2
        if (end < start + 32768) end = text.lastIndexOf('\n', limit - 1) + 1
        if (end < start + 32768) end = if (text[limit - 1].isHighSurrogate()) limit - 1 else limit
        result.add(text.substring(start, end))
        start = end
    }
    result.add(text.substring(start))
    return result
}

@Composable
private fun CodePreview(text: String) {
    val dark = isSystemInDarkTheme()
    val color = MaterialTheme.colorScheme.onSurface.toArgb()
    val styled by
        produceState<CharSequence>(text, text, dark) {
            value = withContext(Dispatchers.Default) { highlightedSource(text, dark) }
        }
    Box(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).testTag("file-code")) {
        AndroidView(
            factory = { context ->
                android.widget.TextView(context).apply {
                    textSize = 14f
                    typeface = android.graphics.Typeface.MONOSPACE
                    setLineSpacing(0f, 1.24f)
                    setTextIsSelectable(true)
                }
            },
            update = { view ->
                view.setTextColor(color)
                if (view.tag !== styled) {
                    view.text = styled
                    view.tag = styled
                }
            },
        )
    }
}
