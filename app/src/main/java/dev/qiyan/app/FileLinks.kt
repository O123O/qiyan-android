package dev.qiyan.app

import java.net.URLDecoder
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal sealed interface Destination {
    data class Web(val url: String, val host: String) : Destination

    data class File(val path: String) : Destination {
        val name
            get() = path.substringAfterLast('/')

        val isHtml
            get() = name.endsWith(".html", true) || name.endsWith(".htm", true)

        val isBinary
            get() = isImage || name.substringAfterLast('.', "").lowercase() in binaries

        val isImage
            get() = name.substringAfterLast('.', "").lowercase() in images
    }
}

private val images = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp")
private val binaries = "pdf zip doc docx ppt pptx xls xlsx tar gz 7z odt ods odp".split(" ").toSet()
private val suffixes =
    images + binaries +
        "md markdown mdx txt text cfg mjs cjs kts cc scss conf json csv ts tsx jsx js xml html htm css sh log java kt py go rs c cpp h hpp swift rb ini sql yaml yml toml diff patch svg bin apk aab dat parquet npy npz wav mp3 mp4 mov webm"
            .split(" ")
private val fileExtension = Regex("""[a-zA-Z0-9][a-zA-Z0-9_-]{0,31}""")
private val specialNames = setOf("Makefile", "Dockerfile", "LICENSE", "README", "CHANGELOG")
private val controls = Regex("""[\p{Cc}\p{Cf}\\]""")
private val scheme = Regex("""^[a-zA-Z][a-zA-Z0-9+.-]*:""")
private val position = Regex(""":\d{1,9}(:\d{1,9})?$""")
private val markdownLink = Regex("""!?\[[^\]\n]{0,256}\]\(<?([^<>\n)]{1,2048})>?\)""")
private val token = Regex("""[^，。；：（）「」【】、\s`<>"'\[\]{}]+""")

// Keep balanced parentheses inside a URL or file name. The first unmatched
// closing parenthesis belongs to the surrounding prose or Markdown syntax.
private fun targetEnd(text: String, start: Int, limit: Int): Int {
    var depth = 0
    for (i in start until limit) {
        when (text[i]) {
            '(' -> depth++
            ')' -> if (depth == 0) return i else depth--
            '\n', '<', '>' -> return i
        }
    }
    return limit
}

internal fun destination(raw: String, explicit: Boolean = true): Destination? {
    if (raw.isBlank() || raw.length > 2048 || controls.containsMatchIn(raw) || raw.startsWith("//"))
        return null
    if (
        scheme.containsMatchIn(raw) &&
            position.containsMatchIn(raw) &&
            raw.substringBefore(':').substringAfterLast('.', "").lowercase() in suffixes &&
            !scheme.containsMatchIn(raw.replace(position, ""))
    ) {
        return destination(raw.replace(position, ""), false)
    }
    if (scheme.containsMatchIn(raw)) {
        if (!raw.startsWith("https://", true) && !raw.startsWith("http://", true)) return null
        val url = raw.toHttpUrlOrNull() ?: return null
        if (url.username.isNotEmpty() || url.password.isNotEmpty()) return null
        return Destination.Web(url.toString(), url.host)
    }
    val href = raw.removePrefix("#qyfile:").substringBefore('#').substringBefore('?')
    val path =
        runCatching { URLDecoder.decode(href.replace("+", "%2B"), "UTF-8") }
            .getOrNull()
            ?.replace(position, "")
            ?.removePrefix("./") ?: return null
    if (
        path.isBlank() ||
            path.startsWith("//") ||
            path.endsWith('/') ||
            controls.containsMatchIn(path) ||
            path.contains(':') ||
            path.substringAfterLast('/').startsWith(".") ||
            path.split('/').any {
                it == ".." || it == "." || (!path.startsWith('/') && it.startsWith("."))
            }
    )
        return null
    val name = path.substringAfterLast('/')
    val extension = name.substringAfterLast('.', "")
    // Accept custom formats in paths without turning every bare domain into a file.
    val qualified = ('/' in path || href.startsWith("./")) && fileExtension.matches(extension)
    if (
        !explicit && !qualified && extension.lowercase() !in suffixes &&
            name !in specialNames
    )
        return null
    return Destination.File(path)
}

internal data class InlineReference(val start: Int, val end: Int, val target: Destination)

// Keep UTF-16 offsets for TextView. Never re-scan the label or URL of a Markdown link.
internal fun inlineReferences(body: String): List<InlineReference> {
    val found = mutableListOf<InlineReference>()
    val text = body.take(65536)
    fun scan(start: Int, end: Int) {
        if (end <= start || found.size >= 128) return
        for (m in token.findAll(text.substring(start, end))) {
            val raw = m.value
            if (raw.length > 2048) continue
            var at = 0
            // Bound rescans of nested prose prefixes to linear work per token.
            var remaining = 3 * raw.length
            while (at < raw.length) {
                if (raw[at] in "*~()") {
                    at++
                    continue
                }
                val stop = targetEnd(raw, at, raw.length)
                val candidate = raw.substring(at, stop).trimEnd(',', '.', ';', '!', '?', '*', '~')
                val target = if ('.' in candidate || '/' in candidate || candidate in specialNames)
                    destination(candidate, false) else null
                if (target != null) {
                    val offset = start + m.range.first + at
                    found += InlineReference(offset, offset + candidate.length, target)
                    if (found.size >= 128) return
                }
                // In prose like see(docs/a.md), the prefix isn't part of a link.
                remaining -= stop - at
                val open = if (target == null && remaining > 0) candidate.indexOf('(') else -1
                at = if (open >= 0) at + open + 1 else stop + 1
            }
        }
    }
    var start = 0
    for (match in markdownLink.findAll(text)) {
        if (match.range.first < start) continue
        val pathStart = match.groups[1]!!.range.first
        val pathEnd = targetEnd(text, pathStart, minOf(text.length, pathStart + 2049))
        val close = if (text.getOrNull(pathEnd) == '>') pathEnd + 1 else pathEnd
        if (text.getOrNull(close) != ')') continue
        scan(start, match.range.first)
        if (found.size >= 128) break
        val label = match.range.first + match.value.indexOf('[') + 1
        val end = match.range.first + match.value.indexOf(']')
        destination(text.substring(pathStart, pathEnd).substringBefore(" \"").trim())?.let {
            found +=
                if (label < end) InlineReference(label, end, it)
                else InlineReference(pathStart, pathEnd, it)
        }
        start = close + 1
    }
    scan(start, text.length)
    return found
}

internal fun destinations(body: String): List<Destination> =
    inlineReferences(body).map { it.target }.distinct().take(16)

// Markwon core turns an image into inert alt text. Keep its target as a normal
// link. Only known project images get a thumbnail, never a network URL.
internal fun imageLabels(text: String): String {
    if ("![" !in text) return text
    return markdownLink.replace(text) { link ->
        if (!link.value.startsWith("![")) link.value
        else if (link.value.startsWith("![](")) "[Image]" + link.value.drop(3)
        else link.value.drop(1)
    }
}

internal data class MessagePiece(val text: String, val images: List<Destination.File>)

// Keep the text of every path intact. Insert previews directly below the
// referring line without splitting fenced blocks or table rows.
internal fun messagePieces(text: String): List<MessagePiece> {
    val plain = listOf(MessagePiece(text, emptyList()))
    if (text.length > 65536 || '.' !in text) return plain
    val refs = inlineReferences(text).filter { (it.target as? Destination.File)?.isImage == true }
    if (refs.isEmpty()) return plain
    val pieces = mutableListOf<MessagePiece>()
    var start = 0
    var line = 0
    var fence: Char? = null
    var next = 0
    val seen = mutableSetOf<Destination.File>()
    val images = mutableListOf<Destination.File>()
    while (line < text.length && (images.isNotEmpty() || (next < refs.size && seen.size < 4))) {
        val end = text.indexOf('\n', line).let { if (it < 0) text.length else it }
        val content = text.substring(line, end).trimStart()
        val marker = content.take(3)
        if (marker == "```" || marker == "~~~") {
            if (fence == null) fence = marker.first() else if (fence == marker.first()) fence = null
        }
        while (next < refs.size && refs[next].start < end) {
            val file = refs[next++].target as Destination.File
            if (fence == null && seen.size < 4 && seen.add(file)) images.add(file)
        }
        if (images.isNotEmpty()) {
            val nextEnd = text.indexOf('\n', end + 1).let { if (it < 0) text.length else it }
            val moreRows =
                '|' in content && end < text.length && '|' in text.substring(end + 1, nextEnd)
            if (!moreRows) {
                pieces.add(MessagePiece(text.substring(start, end), images.toList()))
                images.clear()
                start = end + 1
            }
        }
        line = end + 1
    }
    if (pieces.isEmpty()) return plain
    if (start < text.length) pieces.add(MessagePiece(text.substring(start), emptyList()))
    return pieces
}
