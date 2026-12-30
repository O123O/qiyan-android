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
