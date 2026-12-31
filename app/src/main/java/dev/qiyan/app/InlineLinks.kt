package dev.qiyan.app

import android.content.Context
import android.text.Selection
import android.text.Spannable
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ClickableSpan
import android.text.style.URLSpan
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.TextView
import kotlin.math.abs

internal class MessageLinks(
    val open: (Destination) -> Unit,
    val menu: (Destination) -> Unit,
)

private class MessageLink(
    val target: Destination,
    private val open: (Destination) -> Unit,
) : ClickableSpan() {
    override fun onClick(widget: View) = open(target)
}

// A selectable TextView normally uses arrow-key movement. Replacing it with
// LinkMovementMethod interferes with long-press selection and dragging handles.
internal class MessageText(context: Context) : TextView(context) {
    private var down: ClickableSpan? = null
    var linkMenu: ((Destination) -> Unit)? = null

    override fun performLongClick(): Boolean {
        val span = down as? MessageLink
        val menu = linkMenu
        if (span == null || menu == null || (text as? Spanned)?.getSpanStart(span) == -1)
            return super.performLongClick()
        down = null
        (text as? Spannable)?.let { Selection.removeSelection(it) }
        menu(span.target)
        return true
    }

    private var x0 = 0f
    private var y0 = 0f
    private val slop = ViewConfiguration.get(context).scaledTouchSlop

    init {
        textSize = 16f
        setLineSpacing(0f, 1.25f)
        setTextIsSelectable(true)
        linksClickable = false
    }

    private fun hit(e: MotionEvent): ClickableSpan? {
        val l = layout ?: return null
        val content = text as? Spanned ?: return null
        val x = e.x - totalPaddingLeft + scrollX
        val y = e.y - totalPaddingTop + scrollY
        if (y < 0 || y >= l.height) return null
        val line = l.getLineForVertical(y.toInt())
        if (x < l.getLineLeft(line) || x > l.getLineRight(line)) return null
        val at = l.getOffsetForHorizontal(line, x)
        val spans = content.getSpans(at, at, ClickableSpan::class.java)
        if (spans.size <= 1) return spans.firstOrNull()
        // At a shared caret Android returns both adjacent links. Choose the
        // span whose glyphs are under the finger, including RTL runs.
        val before = (x < l.getPrimaryHorizontal(at)) != l.isRtlCharAt(at)
        return spans.firstOrNull {
            if (before) content.getSpanStart(it) < at else content.getSpanEnd(it) > at
        }
    }

    // Accessibility services activate individual ClickableSpans directly. There
    // is no single view-level action for a paragraph containing several links.
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                x0 = e.x
                y0 = e.y
                down = if (hasSelection()) null else hit(e)
            }
            MotionEvent.ACTION_MOVE -> if (abs(x0 - e.x) > slop || abs(y0 - e.y) > slop) down = null
            MotionEvent.ACTION_CANCEL,
            MotionEvent.ACTION_POINTER_DOWN -> down = null
        }
        if (e.actionMasked == MotionEvent.ACTION_UP) {
            val span = down
            down = null
            if (
                span != null &&
                    e.eventTime - e.downTime < ViewConfiguration.getLongPressTimeout() &&
                    span === hit(e)
            ) {
                val cancel = MotionEvent.obtain(e)
                cancel.action = MotionEvent.ACTION_CANCEL
                super.onTouchEvent(cancel)
                cancel.recycle()
                (text as? Spannable)?.let { Selection.removeSelection(it) }

                span.onClick(this)
                return true
            }
        }
        return super.onTouchEvent(e)
    }
}

internal fun SpannableString.linkDestinations(open: ((Destination) -> Unit)?) {
    fun link(start: Int, end: Int, dest: Destination?) {
        if (open == null || dest == null || start >= end) return
        setSpan(
            MessageLink(dest, open),
            start,
            end,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
        )
    }
    // Markwon URLs (including non-file labels) take priority. Block unsafe spans
    // even when their visible text happens to look like a valid file path.
    val occupied = BooleanArray(length)
    for (span in getSpans(0, length, ClickableSpan::class.java)) {
        val start = getSpanStart(span)
        val end = getSpanEnd(span)
        removeSpan(span)
        occupied.fill(true, start, end)
        link(start, end, (span as? URLSpan)?.url?.let { destination(it) })
    }
    if (open == null) return
    for (ref in inlineReferences(toString())) {
        if ((ref.start until ref.end).none { occupied[it] }) link(ref.start, ref.end, ref.target)
    }
}
