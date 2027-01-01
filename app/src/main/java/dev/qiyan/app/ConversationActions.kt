package dev.qiyan.app

import java.util.UUID
import org.json.JSONObject

// Each edit has its own identity, including retyping the same text while a send is pending.
internal class Draft(val text: String) {
    // Allocate only when sending. A lost HTTP response leaves this ID on the draft.
    val clientId by lazy(LazyThreadSafetyMode.NONE) { UUID.randomUUID().toString() }
}

internal val Session.listTime: Long
    get() = if (status == "working") activityAt else replyAt ?: activityAt

// Stable sorting preserves nickname order for working sessions and tied or unknown replies.
internal fun List<Session>.projectWorkers(): List<Session> {
    val (working, others) = filter { it.worker }.partition { it.status == "working" }
    return working + others.sortedByDescending { it.listTime }
}

// Match the LazyColumn keys. Replies can reorder hidden lists, so use
// the old index only when the visible item no longer exists.
internal data class ProjectPosition(val key: String?, val index: Int, val offset: Int) {
    fun resolve(workers: List<Session>, hasAssistant: Boolean): Int {
        val heading = if (hasAssistant) 1 else 0
        if (key == "qiyan") return 0
        if (key == "heading") return heading
        val row = workers.indexOfFirst { it.key == key }
        return if (row >= 0) heading + 1 + row else index.coerceAtMost(heading + workers.size)
    }
}

internal fun Session.matches(current: Session?) =
    current != null && current.key == key && current.mapping == mapping

internal fun offlineSendReason(lookupFailed: Boolean, connectionError: String?): String =
    if (lookupFailed) "DNS lookup failed. Check your Wi-Fi or VPN."
    else connectionError ?: "Offline. Check your connection or VPN."

internal fun Session.messageBody(draft: Draft) =
    JSONObject()
        .put("mappingId", mapping)
        .put("clientId", draft.clientId)
        .put("text", draft.text.trim())

internal fun Session.interruptBody(current: Session?): JSONObject? {
    if (turn.isBlank() || !matches(current) || current?.turn != turn) return null
    return JSONObject().put("mappingId", mapping).put("turnId", turn)
}

internal fun Session.goalBody(action: String, objective: String?) =
    JSONObject()
        .put("mappingId", mapping)
        .put("requestId", UUID.randomUUID().toString())
        .put("action", action)
        .put("objective", objective?.trim())
