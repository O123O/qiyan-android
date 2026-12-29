package dev.qiyan.app

import android.graphics.Bitmap
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ImageSpan
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toDrawable
import com.hrm.latex.renderer.Latex
import com.hrm.latex.renderer.export.ExportConfig
import com.hrm.latex.renderer.export.rememberLatexExporter
import com.hrm.latex.renderer.measure.rememberLatexMeasurer
import com.hrm.latex.renderer.model.LatexConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

@Composable
internal fun Markdown(body: String, open: ((Destination) -> Unit)? = null) {
    val parts = remember(body) { blocks(body) }
    for ((index, part) in parts.withIndex()) {
        if (index != 0) Spacer(Modifier.height(10.dp))
        when (part) {
            is Block.Source -> SourceText(part.text)
            is Block.Prose -> Paragraph(part.text, open)
            is Block.Code ->
                Box(
                    Modifier.fillMaxWidth()
                        .testTag("code-scroll")
                        .horizontalScroll(rememberScrollState())
                ) {
                    Paragraph(part.source, null, code = true)
                }
            is Block.Equation ->
                Row(
                    Modifier.fillMaxWidth()
                        .testTag("equation-scroll")
                        .horizontalScroll(rememberScrollState())
                        .padding(vertical = 6.dp)
                ) {
                    if (renderable(part.tex))
                        Latex(
                            part.tex,
                            Modifier.testTag("display-formula"),
                            LatexConfig(fontSize = 19.sp, accessibilityEnabled = true),
                        )
                    else SelectionContainer { Text(part.tex, fontFamily = FontFamily.Monospace) }
                }
            is Block.Table -> DataTable(part.rows, open)
        }
    }
}

@Composable
private fun DataTable(rows: List<List<String>>, open: ((Destination) -> Unit)?) {
    val colors = MaterialTheme.colorScheme
    val widths =
        remember(rows) {
            rows.first().indices.map { col ->
                val size = rows.maxOf { it.getOrNull(col)?.length ?: 0 }
                (34 + size * 9).coerceIn(88, 288).dp
            }
        }
    Surface(shape = RoundedCornerShape(12.dp), border = BorderStroke(1.dp, colors.outlineVariant)) {
        Column(Modifier.testTag("table-scroll").horizontalScroll(rememberScrollState())) {
            rows.forEachIndexed { index, cells ->
                if (index > 0)
                    HorizontalDivider(
                        Modifier.width(widths.fold(0.dp) { a, b -> a + b }),
                        color = colors.outlineVariant,
                    )
                Row(
                    Modifier.background(
                        if (index == 0) colors.secondaryContainer else colors.surface
                    )
                ) {
                    widths.forEachIndexed { col, width ->
                        Box(Modifier.width(width).padding(horizontal = 10.dp, vertical = 9.dp)) {
                            val value = cells.getOrNull(col).orEmpty()
                            if (value.isNotEmpty()) Paragraph(value, open)
                        }
                    }
                }
            }
        }
    }
}

internal class InlineLayout(val source: String, val entries: List<Pair<Formula, Bitmap>>) {
    fun prepare(): String {
        val s = StringBuilder(source)
        for ((i, pair) in entries.withIndex().reversed()) {
            val range = pair.first.range
            s.replace(range.first, range.last + 1, "\uFFF9$i\uFFFB")
        }
        return s.toString()
    }

    fun restore(text: SpannableStringBuilder) {
        for ((i, pair) in entries.withIndex()) {
            val marker = "\uFFF9$i\uFFFB"
            val start = text.indexOf(marker)
            if (start < 0) continue
            val raw = source.substring(pair.first.range)
            text.replace(start, start + marker.length, raw)
            val span =
                ImageSpan(
                    pair.second.toDrawable(android.content.res.Resources.getSystem()).apply {
                        setBounds(0, 0, pair.second.width, pair.second.height)
                    },
                    ImageSpan.ALIGN_BASELINE,
                )
            text.setSpan(span, start, start + raw.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }
}

// Plain paragraphs can use the renderer directly. Keep the original TeX as
// alternate text so native selection and screen readers have something to copy.
@Composable
internal fun InlineMath(text: String, tokens: List<Formula>, dark: Boolean) {
    val measurer = rememberLatexMeasurer()
    val (annotated, content) =
        remember(text, measurer, dark) {
            val config = LatexConfig(fontSize = 16.sp, accessibilityEnabled = true)
            val content =
                tokens
                    .mapNotNull { token ->
                        measurer.inlineContent(token.text, config, dark)?.let { token.text to it }
                    }
                    .toMap()
            val annotated = buildAnnotatedString {
                var start = 0
                for (token in tokens) {
                    append(text.substring(start, token.range.first))
                    appendInlineContent(token.text, text.substring(token.range))
                    start = token.range.last + 1
                }
                append(text.substring(start))
            }
            annotated to content
        }
    SelectionContainer {
        Text(
            annotated,
            modifier = if (content.isEmpty()) Modifier else Modifier.testTag("inline-formula"),
            fontSize = 16.sp,
            lineHeight = 24.sp,
            inlineContent = content,
        )
    }
}

// Mixed Markdown needs Android spans for Markwon formatting and link handling.
@Composable
internal fun inlineLayout(text: String, tokens: List<Formula>, dark: Boolean): InlineLayout? {
    if (tokens.isEmpty()) return null
    val exporter = rememberLatexExporter()
    val measurer = rememberLatexMeasurer()
    var layout by remember(text, dark) { mutableStateOf<InlineLayout?>(null) }
    LaunchedEffect(text, dark, exporter, measurer) {
        val images =
            withContext(Dispatchers.Default) {
                tokens.mapNotNull { formula ->
                    ensureActive()
                    val config = LatexConfig(fontSize = 16.sp)
                    val dimensions =
                        measurer.measure(formula.text, config, dark) ?: return@mapNotNull null
                    if (
                        dimensions.widthPx > 4096 ||
                            dimensions.heightPx > 1024 ||
                            dimensions.widthPx * dimensions.heightPx > 512000
                    )
                        return@mapNotNull null
                    exporter
                        .export(
                            formula.text,
                            config,
                            ExportConfig(scale = 1f, transparentBackground = true),
                            dark,
                        )
                        ?.let {
                            formula to it.imageBitmap.asAndroidBitmap()
                        }
                }
            }
        layout = InlineLayout(text, images)
    }
    return layout
}
