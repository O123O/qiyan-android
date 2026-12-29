package dev.qiyan.app

import java.net.URLDecoder
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal sealed interface Destination {
    data class Web(val url: String, val host: String) : Destination

    data class File(val path: String) : Destination {
        val name
            get() = path.substringAfterLast('/')

        val isImage
            get() = name.substringAfterLast('.', "").lowercase() in images
    }
}

private val images = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp")
private val suffixes =
    images +
        "md markdown txt json csv pdf ts tsx jsx js xml html css sh log java kt py go rs c cpp h hpp swift rb ini sql yaml yml toml diff patch svg zip doc docx ppt pptx xls xlsx tar gz 7z odt ods odp"
            .split(" ")
private val controls = Regex("""[\p{Cc}\p{Cf}\\]""")
private val scheme = Regex("""^[a-zA-Z][a-zA-Z0-9+.-]*:""")
private val position = Regex(""":\d{1,9}(:\d{1,9})?$""")
private val markdownLink = Regex("""!?\[[^\]\n]{0,256}\]\(<?([^<>\n)]{1,2048})>?\)""")
private val token = Regex("""[^\s`<>"'\[\](){}]+""")

internal fun destination(raw: String, explicit: Boolean = true): Destination? {
    if (raw.isBlank() || raw.length > 2048 || controls.containsMatchIn(raw) || raw.startsWith("//"))
        return null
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
    if (!explicit && path.substringAfterLast('.', "").lowercase() !in suffixes) return null
    return Destination.File(path)
}

// Scan completed messages only. Skip the label of a markdown link and never treat
// part of a network URL as a separate project path.
internal fun destinations(body: String): List<Destination> {
    val found = linkedSetOf<Destination>()
    val text = body.take(32768)
    fun scan(start: Int, end: Int) {
        if (end <= start || found.size >= 16) return
        for (m in token.findAll(text.substring(start, end))) {
            val candidate = m.value.trim('*', '~').trimEnd(',', '.', ';', '!', '?')
            if (candidate.contains('.') || candidate.contains("://"))
                destination(candidate, false)?.let(found::add)
            if (found.size >= 16) break
        }
    }
    var start = 0
    for (match in markdownLink.findAll(text)) {
        scan(start, match.range.first)
        if (found.size >= 16) break
        destination(match.groupValues[1].substringBefore(" \"").trim())?.let(found::add)
        start = match.range.last + 1
    }
    scan(start, text.length)
    return found.toList()
}
