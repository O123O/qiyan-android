package dev.qiyan.app

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject

fun serverOrigin(input: String): String? {
    val url = input.trim().toHttpUrlOrNull() ?: return null
    if (
        url.username.isNotEmpty() ||
            url.password.isNotEmpty() ||
            url.encodedPath != "/" ||
            url.query != null ||
            url.fragment != null
    )
        return null
    return url.toString().removeSuffix("/")
}

data class Session(
    val key: String,
    val title: String,
    val mapping: String,
    val status: String,
    val provider: String,
    val host: String,
    val project: String,
    val model: String,
    val effort: String,
    val goal: String,
    val goalStatus: String,
    val activityAt: Long,
    val turn: String = "",
    val replyAt: Long? = null,
) {
    val worker
        get() = key.startsWith("worker:")

    fun conversation(): JSONObject =
        if (worker) JSONObject().put("kind", "worker").put("nickname", key.substringAfter(':'))
        else JSONObject().put("kind", "qiyan")
}

fun JSONObject.key(): String =
    when (optString("kind")) {
        "qiyan" -> "qiyan"
        "worker" -> "worker:" + getString("nickname")
        else -> ""
    }

fun JSONArray.sessions() =
    (0 until length()).mapNotNull {
        val o = getJSONObject(it)
        val key = o.getJSONObject("conversation").key()
        if (key.isEmpty()) return@mapNotNull null
        val goal = o.optJSONObject("goal")
        Session(
            key,
            o.getString("title"),
            o.getString("mappingId"),
            o.optString("status"),
            o.optString("provider"),
            o.optString("host"),
            o.optString("projectDir"),
            o.optString("model"),
            o.optString("effort"),
            goal?.optString("objective").orEmpty(),
            goal?.optString("status").orEmpty(),
            o.optLong("lastActivityAt"),
            o.optString("activeTurnId"),
            o.replyTime(),
        )
    }

// Zero means no reply yet. Older servers omit the field entirely.
private fun JSONObject.replyTime() = if (isNull("lastReplyAt")) null else getLong("lastReplyAt")

internal fun Session.withActivity(event: JSONObject) =
    copy(activityAt = event.getLong("at"), replyAt = event.replyTime() ?: replyAt)

fun JSONObject.traceText(): String {
    val entries = getJSONArray("entries")
    return (0 until entries.length()).joinToString("\n\n") {
        entries.getJSONObject(it).getString("text")
    }
}

data class Row(
    val id: String,
    val order: String,
    val body: String,
    val role: String,
    val state: String,
    val turn: String,
    val author: String,
    val at: Long,
    val status: String,
    val revision: String = "",
) {
    constructor(o: JSONObject, revision: String = "") : this(
        o.getString("id"),
        o.getString("order"),
        o.getString("body"),
        o.getString("role"),
        o.optString("state"),
        o.optString("turnId"),
        o.optString("author"),
        o.optLong("at"),
        o.optString("turnStatus"),
        revision,
    )
}

private val revisionPattern = Regex("[A-Za-z0-9+/]{43}=")

private fun JSONObject.cursor() =
    if (optBoolean("hasOlder") && !isNull("olderCursor")) getString("olderCursor") else null

internal data class AgentInfo(val description: String, val model: String?)

internal data class RunningTasks(val background: Int, val subagents: Int, val agents: List<AgentInfo>) {
    val summary = listOfNotNull(
        if (background == 1) "1 background task" else if (background > 1) "$background background tasks" else null,
        if (subagents == 1) "1 subagent" else if (subagents > 1) "$subagents subagents" else null,
    ).joinToString(", ") + " running"
}

internal fun JSONObject.runningTasks(): RunningTasks? {
    val background = optInt("background").coerceAtLeast(0)
    val count = optInt("subagents").coerceAtLeast(0)
    if (background == 0 && count == 0) return null
    val details = optJSONArray("agents")
    // Old servers can mix shell commands and subagents in the description list.
    val labels = if (background == 0 && details == null) optJSONArray("descriptions") else null
    return RunningTasks(background, count, List(minOf(count, 32)) { i ->
        val agent = details?.optJSONObject(i)
        val label = agent?.opt("description") as? String ?: labels?.opt(i) as? String
        AgentInfo(
            label?.trim()?.takeIf { it.isNotEmpty() }?.take(256) ?: "Subagent ${i + 1}",
            (agent?.opt("model") as? String)?.trim()?.takeIf { it.isNotEmpty() }?.take(128),
        )
    })
}

// A reset can span many frames. Keep the previous view intact until reset-end.
class Timeline {
    private val data = mutableMapOf<String, Row>()
    private val paged = mutableSetOf<String>()
    private var reset: MutableMap<String, Row>? = null
    private var from: String? = null
    private var nextCursor: String? = null
    var cursor: String? = null
        private set

    var state = ""
        private set

    internal var tasks: RunningTasks? = null
        private set

    var seq = 0L
        private set

    val resetting
        get() = reset != null

    // Keep deltas separate until display, so each token does not copy a growing answer.
    private val appends = mutableMapOf<String, StringBuilder>()

    private fun flushAppends() {
        if (appends.isEmpty()) return
        val target = reset ?: data
        for ((id, text) in appends) {
            val row = target.getValue(id)
            target[id] = row.copy(body = row.body + text, revision = "")
        }
        appends.clear()
    }

    fun rows(): List<Row> {
        flushAppends()
        return data.values.sortedBy { it.order }
    }

    fun older(page: JSONObject) {
        val items = page.getJSONArray("rows")
        for (index in 0 until items.length()) {
            val row = Row(items.getJSONObject(index))
            if (data.putIfAbsent(row.id, row) == null) paged.add(row.id)
        }
        cursor = page.cursor()
    }

    fun apply(event: JSONObject, cached: List<Row> = emptyList()): Boolean {
        val type = event.getString("type")
        if (type == "state") {
            tasks = event.optJSONObject("tasks")?.runningTasks()
            state =
                listOfNotNull(
                        event.optJSONObject("activity")?.optString("text"),
                        event.optJSONObject("schedule")?.let { "${it.optInt("count")} scheduled" },
                    )
                    .joinToString(" · ")
            return true
        }
        if (!event.has("seq")) return true
        val number = event.getLong("seq")
        // A new reset establishes the baseline after a replay buffer overflow.
        if (type != "reset-begin" && number != seq + 1) return false
        val target = reset ?: data
        val id = event.optString("id")
        when (type) {
            "reset-begin" -> {
                flushAppends()
                reset = mutableMapOf()
                from = if (event.isNull("from")) null else event.getString("from")
                nextCursor = event.cursor()
            }
            "reset-end" -> {
                flushAppends()
                val replacement = reset ?: return false
                val lower = from
                // A replay overflow can skip more than one page. Only the page boundary
                // proves continuity, since pending or streaming rows may appear in both views.
                val overlaps =
                    replacement.values.any {
                        it.order == lower && data[it.id]?.order == lower
                    }
                if (lower == null || (replacement.isNotEmpty() && !overlaps)) {
                    data.clear()
                    paged.clear()
                } else data.entries.removeAll { it.key !in paged && it.value.order >= lower }
                data.putAll(replacement)
                if (paged.isEmpty()) cursor = nextCursor
                reset = null
            }
            "reuse" -> {
                val revision = event.optString("revision")
                if (reset == null || revision.isEmpty()) return false
                val row = cached.singleOrNull { it.revision == revision } ?: return false
                if (row.state != "complete" || row.id in target) return false
                target[row.id] = row
            }
            "upsert" -> {
                val version = event.optString("revision").takeIf(revisionPattern::matches).orEmpty()
                val row = Row(event.getJSONObject("row"), version)
                appends.remove(row.id)
                target[row.id] = row
            }
            "append" -> {
                if (id !in target) return false
                appends.getOrPut(id) { StringBuilder() }.append(event.getString("text"))
            }
            "reorder" ->
                target[id]?.let { target[id] = it.copy(order = event.getString("order"), revision = "") }
            "remove" -> {
                appends.remove(id)
                target.remove(id)
                paged.remove(id)
            }
        }
        seq = number
        return true
    }
}
