package dev.qiyan.app

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import java.text.DateFormat
import java.util.Date

enum class Symbol {
    Goal,
    Completed,
    Blocked,
    Paused,
    Up,
    Settings,
    Chat,
    Spark,
    Stop,
    Code,
    Eye,
    Hidden,
    Arrow,
    Download,
    Clock,
    Copy,
}

@Composable
fun Glyph(
    icon: Symbol,
    label: String? = null,
    tint: Color = LocalContentColor.current,
    size: Int = 22,
) {
    Canvas(Modifier.size(size.dp).semantics { if (label != null) contentDescription = label }) {
        scale(this.size.width / 24f, pivot = Offset.Zero) {
            val stroke = Stroke(1.85f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            fun line(x: Float, y: Float, u: Float, v: Float) =
                drawLine(tint, Offset(x, y), Offset(u, v), 1.85f, StrokeCap.Round)
            fun shape(block: Path.() -> Unit) = drawPath(Path().apply(block), tint, style = stroke)
            fun circle(r: Float) = drawCircle(tint, r, Offset(12f, 12f), style = stroke)
            when (icon) {
                Symbol.Goal -> {
                    circle(9f)
                    circle(5f)
                    drawCircle(tint, 1.6f, Offset(12f, 12f))
                }
                Symbol.Completed -> {
                    circle(9f)
                    shape {
                        moveTo(7.5f, 12f)
                        lineTo(10.5f, 15f)
                        lineTo(16.5f, 9f)
                    }
                }
                Symbol.Blocked -> {
                    circle(9f)
                    line(6f, 6f, 18f, 18f)
                }
                Symbol.Paused -> {
                    circle(9f)
                    line(10f, 8.5f, 10f, 15.5f)
                    line(14f, 8.5f, 14f, 15.5f)
                }
                Symbol.Up -> {
                    line(12f, 20f, 12f, 4f)
                    line(5f, 11f, 12f, 4f)
                    line(19f, 11f, 12f, 4f)
                }
                Symbol.Settings -> {
                    line(3f, 7f, 7f, 7f)
                    line(13f, 7f, 21f, 7f)
                    line(3f, 17f, 11f, 17f)
                    line(17f, 17f, 21f, 17f)
                    drawCircle(tint, 2.8f, Offset(10f, 7f), style = stroke)
                    drawCircle(tint, 2.8f, Offset(14f, 17f), style = stroke)
                }
                Symbol.Code -> {
                    shape {
                        moveTo(7f, 7f)
                        lineTo(2f, 12f)
                        lineTo(7f, 17f)
                    }
                    shape {
                        moveTo(17f, 7f)
                        lineTo(22f, 12f)
                        lineTo(17f, 17f)
                    }
                    line(14f, 4f, 10f, 20f)
                }
                Symbol.Chat -> {
                    shape {
                        moveTo(5f, 17f)
                        cubicTo(-4f, 4f, 15f, -2f, 21f, 8f)
                        cubicTo(24f, 15f, 18f, 22f, 10f, 19f)
                        lineTo(4f, 21f)
                        close()
                    }
                    for (i in 0..2) drawCircle(tint, 1.1f, Offset(8f + i * 4, 12f))
                }
                Symbol.Spark ->
                    shape {
                        moveTo(11f, 3f)
                        quadraticTo(12f, 11f, 20f, 12f)
                        quadraticTo(12f, 13f, 11f, 21f)
                        quadraticTo(10f, 13f, 2f, 12f)
                        quadraticTo(10f, 11f, 11f, 3f)
                        close()
                        moveTo(19f, 3f)
                        lineTo(19f, 7f)
                        moveTo(17f, 5f)
                        lineTo(21f, 5f)
                    }
                Symbol.Stop -> drawRoundRect(tint, Offset(5f, 5f), Size(14f, 14f), CornerRadius(3f))
                Symbol.Eye,
                Symbol.Hidden -> {
                    shape {
                        moveTo(2f, 12f)
                        cubicTo(7f, 2f, 17f, 2f, 22f, 12f)
                        cubicTo(17f, 22f, 7f, 22f, 2f, 12f)
                    }
                    circle(3f)
                    if (icon == Symbol.Hidden) line(3f, 3f, 21f, 21f)
                }
                Symbol.Download -> {
                    line(12f, 3f, 12f, 15f)
                    line(7f, 10f, 12f, 15f)
                    line(17f, 10f, 12f, 15f)
                    line(4f, 16f, 4f, 20f)
                    line(4f, 20f, 20f, 20f)
                    line(20f, 20f, 20f, 16f)
                }
                Symbol.Arrow -> {
                    line(4f, 12f, 20f, 12f)
                    line(14f, 6f, 20f, 12f)
                    line(14f, 18f, 20f, 12f)
                }
                Symbol.Clock -> {
                    circle(9f)
                    line(12f, 7f, 12f, 12f)
                    line(12f, 12f, 16f, 14f)
                }
                Symbol.Copy -> {
                    drawRoundRect(
                        tint,
                        Offset(8f, 8f),
                        Size(12f, 13f),
                        CornerRadius(2f),
                        style = stroke,
                    )
                    shape {
                        moveTo(4f, 16f)
                        lineTo(4f, 5f)
                        quadraticTo(4f, 3f, 6f, 3f)
                        lineTo(15f, 3f)
                    }
                }
            }
        }
    }
}

// A small evening landscape, drawn in the surface's own coordinates at any density.
@Composable
fun Landscape(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        drawRect(
            Brush.linearGradient(listOf(Color(0xff072d55), Color(0xff114878), Color(0xff276d97)))
        )
        drawCircle(Color(0xffffae77), h * .115f, Offset(w * .786f, h * .36f))
        drawCircle(
            Color.White.copy(.14f),
            h * .17f,
            Offset(w * .786f, h * .36f),
            style = Stroke(1.dp.toPx()),
        )
        fun ridge(color: Color, vararg points: Pair<Float, Float>) {
            val path = Path()
            path.moveTo(0f, h)
            for ((x, y) in points) path.lineTo(x * w, y * h)
            path.lineTo(w, h)
            path.close()
            drawPath(path, color)
        }
        ridge(
            Color(0xff347ea3),
            .28f to 1f,
            .55f to .67f,
            .61f to .7f,
            .76f to .46f,
            .85f to .59f,
            1f to .27f,
        )
        ridge(
            Color(0xff185685),
            .33f to 1f,
            .61f to .56f,
            .68f to .68f,
            .72f to .63f,
            .82f to .75f,
            .95f to .52f,
            1f to .57f,
        )
        ridge(
            Color(0xff103f6c),
            .24f to 1f,
            .48f to .83f,
            .56f to .72f,
            .74f to .9f,
            .85f to .72f,
            1f to .61f,
        )
        ridge(Color(0xff0b345c), .12f to 1f, .48f to .87f, .71f to .96f, .85f to .87f, 1f to .76f)
        drawRect(
            Brush.horizontalGradient(
                listOf(Color(0xff082f58), Color.Transparent),
                w * .32f,
                w * .74f,
            )
        )
        for ((x, y) in listOf(.6f to .29f, .66f to .21f, .63f to .36f)) {
            val p = Path()
            p.moveTo(x * w - 4.dp.toPx(), y * h)
            p.relativeLineTo(4.dp.toPx(), 2.dp.toPx())
            p.relativeLineTo(4.dp.toPx(), -2.5.dp.toPx())
            drawPath(p, Color(0xffd7f1ff), style = Stroke(1.1.dp.toPx(), cap = StrokeCap.Round))
        }
    }
}

@Composable
fun Avatar(s: Session, size: Int = 42) {
    if (!s.worker) {
        Logo(size)
        return
    }
    val bounds = Modifier.size(size.dp)
    // Provider IDs are independent of the selected model and worker nickname.
    when (s.provider) {
        "codex" -> Image(painterResource(R.drawable.worker_codex), "Codex worker", bounds)
        "cursor" ->
            Image(
                painterResource(R.drawable.worker_grok_build),
                "Grok Build (Cursor) worker",
                bounds,
            )
        "claude" ->
            Image(
                painterResource(R.drawable.worker_claude),
                "Claude worker",
                bounds.clip(RoundedCornerShape(22)),
            )
        "pi" ->
            Image(
                painterResource(R.drawable.worker_pi),
                "Pi worker",
                bounds.padding((size / 6f).dp),
            )
        else -> {
            val accent = MaterialTheme.colorScheme.primary
            Box(
                bounds.background(accent.copy(alpha = .11f), RoundedCornerShape(32)),
                contentAlignment = Alignment.Center,
            ) {
                Glyph(Symbol.Code, tint = accent, size = size / 2)
            }
        }
    }
}

@Composable
internal fun AppVersion(modifier: Modifier = Modifier) {
    Text(
        "QiYan for Android · ${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})",
        modifier = modifier,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
fun StatusPill(status: String) {
    val base =
        when (status) {
            "working",
            "online" -> Color(0xff08765c)
            "waiting" -> Color(0xff99560a)
            "idle" -> Color(0xff596c82)
            else -> Color(0xffb3331e)
        }
    val color = if (isSystemInDarkTheme()) lerp(base, Color.White, .48f) else base
    Row(
        Modifier.background(color.copy(.09f), CircleShape)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.size(6.dp).background(color, CircleShape))
        Text(
            status.replaceFirstChar { it.uppercase() },
            fontSize = 12.sp,
            lineHeight = 15.sp,
            fontWeight = FontWeight.Medium,
            color = color,
        )
    }
}

@Composable
fun SlideIn(enabled: Boolean = true, content: @Composable () -> Unit) {
    if (!enabled) {
        content()
        return
    }
    val position = remember { Animatable(0f) }
    LaunchedEffect(Unit) { position.animateTo(1f, tween(210, easing = LinearOutSlowInEasing)) }
    Box(
        Modifier.graphicsLayer {
            alpha = position.value
            translationY = 14.dp.toPx() * (1 - position.value)
        }
    ) {
        content()
    }
}

fun Long.shortTime(): String =
    if (this > 0) DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(this)) else ""
