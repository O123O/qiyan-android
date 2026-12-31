package dev.qiyan.app

internal sealed interface Block {
    data class Source(val text: String) : Block

    data class Prose(val text: String) : Block

    data class Code(val source: String) : Block

    data class Equation(val tex: String) : Block

    data class Table(val rows: List<List<String>>) : Block
}

private val embeddedDisplay =
    Regex(
        """(?m)^(?: {4}|\t)[^\n]*|\]\([^\n)\]]*\)|`[^`\n]*`|(?<!\\)\$\$([^\n]{1,2048}?)\$\$|\\\[([^\n]{1,2048}?)\\]"""
    )

private fun String.fence() = trimStart().let { it.startsWith("```") || it.startsWith("~~~") }

private val delimiter = Regex(":?-+:?")
private val pipes = Regex("""(?<!\\)\|""")

private fun cells(line: String): List<String> =
    line.trim().removePrefix("|").removeSuffix("|").split(pipes).map {
        it.trim().replace("\\|", "|")
    }

// Keep the original message for selection and copying. Only separate the blocks
// that require their own horizontal scroll position from ordinary Markdown.
// A lazily loaded message can still create an entire table or many math canvases in
// one frame. Bound the aggregate work, including mixed Markdown in individual cells.
private val deepQuote = Regex("""(?:>\s*){25}""")

internal fun blocks(body: String): List<Block> {
    fun source() = listOf(Block.Source(body))
    if (body.length > 65536 || deepQuote.containsMatchIn(body)) return source()
    val parts = splitBlocks(body)
    var cells = 0
    var math = 0
    for (part in parts) {
        when (part) {
            is Block.Source,
            is Block.Code -> Unit
            is Block.Prose -> math += inlineFormulas(part.text).size
            is Block.Equation -> math++
            is Block.Table -> {
                cells += part.rows.size * part.rows.first().size
                if (cells > 400) return source()
                for (row in part.rows) for (cell in row) {
                    math += inlineFormulas(cell).size
                    if (math > 24) return source()
                }
            }
        }
        if (math > 24) return source()
    }
    return parts
}

// File previews compose one block at a time. A table in a later section
// must not consume the budget of the section currently on screen.
internal fun previewBlocks(text: String): List<Block> = buildList {
    for (part in splitBlocks(text, preview = true)) {
        when (part) {
            is Block.Prose -> for (chunk in markdownChunks(part.text)) {
                add(if (deepQuote.containsMatchIn(chunk)) Block.Source(chunk) else Block.Prose(chunk))
            }
            is Block.Code ->
                if (part.source.length <= 65536) add(part)
                else markdownChunks(part.source).forEach { add(Block.Source(it)) }
            is Block.Source -> markdownChunks(part.text).forEach { add(Block.Source(it)) }
            is Block.Table, is Block.Equation -> add(part)
        }
    }
}

// Each group is one lazy item. Its header repeats when a long table continues.
// Inspect the header once and limit the total text and formula work per group.
private fun MutableList<Block>.previewTable(
    lines: List<String>,
    start: Int,
    header: List<String>,
    maxParts: Int,
): Int {
    fun isRow(index: Int) =
        index < lines.size && '|' in lines[index] && !lines[index].fence()

    val headerSize = lines[start].length + lines[start + 1].length + 1
    val unsafeHeader = headerSize > 4096 || header.any { deepQuote.containsMatchIn(it) }
    val headerMath = if (unsafeHeader) 0 else header.sumOf { inlineFormulas(it).size }
    val maxRows = 96 / header.size
    var next = start + 2
    do {
        val first = next
        val group = mutableListOf(header)
        var unsafe = unsafeHeader
        var length = headerSize
        var math = headerMath
        while (next - first < maxRows - 1 && isRow(next)) {
            val line = lines[next++]
            length += line.length + 1
            if (unsafe || length > 65536 || math > 24) continue
            val row = cells(line)
            unsafe = row.size > header.size || row.any { deepQuote.containsMatchIn(it) }
            if (!unsafe) math += row.sumOf { inlineFormulas(it).size }
            group.add(row)
        }
        if (unsafe || length > 65536 || math > 24) {
            val from = if (first == start + 2) start else first
            add(Block.Source(lines.subList(from, next).joinToString("\n")))
        } else add(Block.Table(group))
    } while (size < maxParts && isRow(next))
    return next
}

private fun splitBlocks(body: String, preview: Boolean = false): List<Block> {
    val maxParts = if (preview) 2048 else 96
    if (
        !(body.contains('|') ||
            body.contains("```") ||
            body.contains("~~~") ||
            body.contains("$$") ||
            body.contains("\\["))
    )
        return listOf(Block.Prose(body))
    val lines = body.lines()
    val parts = mutableListOf<Block>()
    var from = 0
    var i = 0
    fun flush() {
        if (i <= from) return
        val prose = lines.subList(from, i).joinToString("\n").trim('\n')
        var start = 0
        for (m in embeddedDisplay.findAll(prose)) {
            if (parts.size >= maxParts) break
            val tex = m.groups[1]?.value ?: m.groups[2]?.value ?: continue
            prose
                .substring(start, m.range.first)
                .takeIf { it.isNotBlank() }
                ?.let { parts.add(Block.Prose(it)) }
            parts.add(Block.Equation(tex.trim()))
            start = m.range.last + 1
        }
        prose.substring(start).takeIf { it.isNotBlank() }?.let { parts.add(Block.Prose(it)) }
    }
    while (i < lines.size && parts.size < maxParts) {
        val line = lines[i].trim()
        if (line.startsWith("```") || line.startsWith("~~~")) {
            val fence = line.takeWhile { it == line.first() }
            flush()
            val start = i++
            while (i < lines.size && !lines[i].trimStart().startsWith(fence)) i++
            if (i < lines.size) i++
            parts.add(Block.Code(lines.subList(start, i).joinToString("\n")))
            from = i
            continue
        }
        if (
            (line.startsWith("$$") || line.startsWith("\\[")) &&
                !embeddedDisplay.containsMatchIn(line)
        ) {
            val end = if (line.startsWith("$$")) "$$" else "\\]"
            var last = i
            if (line.length == 2 || !line.endsWith(end)) {
                last++
                while (
                    last < lines.size &&
                        last - i < 100 &&
                        !lines[last].fence() &&
                        !lines[last].trimEnd().endsWith(end)
                ) last++
            }
            if (last < lines.size && !lines[last].fence() && lines[last].trimEnd().endsWith(end)) {
                flush()
                val source = lines.subList(i, last + 1).joinToString("\n")
                if (preview && source.length > 65536) parts.add(Block.Source(source))
                else parts.add(Block.Equation(source.trim().drop(2).dropLast(2).trim()))
                i = last + 1
                from = i
                continue
            }
        }
        if ('|' in line && i + 1 < lines.size && '|' in lines[i + 1]) {
            val divider = cells(lines[i + 1])
            if (
                divider.size in 1..24 &&
                    divider.all(delimiter::matches) &&
                    cells(line).size == divider.size
            ) {
                flush()
                val start = i
                val header = cells(line)
                i += 2
                if (preview) {
                    i = parts.previewTable(lines, start, header, maxParts)
                    from = i
                    continue
                }
                val rows = mutableListOf(header)
                while (i < lines.size && '|' in lines[i] && !lines[i].fence()) {
                    if (rows.size * divider.size <= 400) rows.add(cells(lines[i]))
                    i++
                }
                if (rows.size * divider.size > 400) return listOf(Block.Source(body))
                if (rows.any { it.size > divider.size })
                    parts.add(Block.Code(lines.subList(start, i).joinToString("\n")))
                else parts.add(Block.Table(rows))
                from = i
                continue
            }
        }
        i++
    }
    if (preview && i < lines.size) {
        parts.add(Block.Source(lines.subList(from, lines.size).joinToString("\n")))
    } else {
        i = lines.size
        flush()
    }
    return parts.ifEmpty { listOf(Block.Prose(body)) }
}

internal data class Formula(val range: IntRange, val text: String)

private val inlineTokens =
    Regex(
        """(?m)^(?: {4}|\t)[^\n]*|\]\([^\n)\]]*\)|`[^`\n]*`|\\\$|\\\(([^\n]{1,512}?)\\\)|(?<!\$)\$(?![\s$])([^$\n]{1,512}?)(?<!\s)\$(?![\d$])"""
    )

internal fun inlineFormulas(text: String): List<Formula> {
    if (text.length > 32768 || ('$' !in text && !text.contains("\\("))) return emptyList()
    return inlineTokens
        .findAll(text)
        .mapNotNull { m ->
            val tex = m.groups[1]?.value ?: m.groups[2]?.value ?: return@mapNotNull null
            if (renderable(tex) && tex.length <= 180) Formula(m.range, tex) else null
        }
        .take(24)
        .toList()
}

private val unsupported =
    Regex(
        """\\(?:def|gdef|let|loop|catcode|newcommand|renewcommand|providecommand|include|input|write|rule|vspace|hspace|kern|mkern|resizebox|scalebox|raisebox|includegraphics|DeclareMathOperator|unicode|href|url)\b"""
    )

internal fun renderable(tex: String): Boolean {
    if (tex.isBlank() || tex.length > 2048 || unsupported.containsMatchIn(tex)) return false
    var depth = 0
    var escaped = false
    for (ch in tex) {
        if (escaped) {
            escaped = false
            continue
        }
        if (ch == '\\') {
            escaped = true
            continue
        }
        if (ch == '{') depth++ else if (ch == '}') depth--
        if (depth !in 0..24) return false
    }
    return depth == 0
}
