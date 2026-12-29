package dev.qiyan.app

import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import io.noties.markwon.core.spans.CodeBlockSpan

private val tokens =
    Regex(
        """(?m)^[+-].*$|//[^\n]*|#[^\n]*|"[^"\n]*"|'[^'\n]*'|\b(?:val|var|let|const|fun|def|class|type|enum|override|data|sealed|private|protected|object|boolean|void|static|int|double|string|package|return|true|false|null|if|for|while|in|else|from|import|async|await|function|public|export|interface|struct|fn|new|throw|try|catch|when|switch|match|case|break|continue|extends|implements|yield|not|is|and|or|nil|None|False|True|func|println)\b|\b[0-9]+\b"""
    )

fun highlight(styled: SpannableString, dark: Boolean) {
    for (span in styled.getSpans(0, styled.length, CodeBlockSpan::class.java)) {
        val start = styled.getSpanStart(span)
        val end = styled.getSpanEnd(span)
        if (end - start > 24000) continue
        highlightRange(styled, dark, start, end, 900)
    }
}

internal fun highlightedSource(text: String, dark: Boolean): SpannableString {
    val styled = SpannableString(text)
    highlightRange(styled, dark, 0, text.length, 4000)
    return styled
}

private fun highlightRange(
    styled: SpannableString,
    dark: Boolean,
    start: Int,
    end: Int,
    limit: Int,
) {
    for (m in tokens.findAll(styled.toString().substring(start, end)).take(limit)) {
        val color =
            when (m.value.first()) {
                '+' -> if (dark) 0xff90dfa9 else 0xff11643b
                '-' -> if (dark) 0xffffa191 else 0xffa02824
                '#',
                '/' -> if (dark) 0xffa3b5bf else 0xff526271
                '"',
                '\'' -> if (dark) 0xffffc38a else 0xff914018
                else -> if (dark) 0xffa3caff else 0xff124ca8
            }
        styled.setSpan(
            ForegroundColorSpan(color.toInt()),
            start + m.range.first,
            start + m.range.last + 1,
            33,
        )
    }
}
