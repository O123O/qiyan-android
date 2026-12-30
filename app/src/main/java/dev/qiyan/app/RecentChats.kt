package dev.qiyan.app

internal const val HISTORY_PAGE = 6

// Main thread only. Active chats own their rows. On navigation, retain just the
// last completed page, never a live timeline, attachment, draft or subscription.
internal class RecentChats(private val maxBytes: Long = 5L * 1024 * 1024) {
    private data class Key(val route: String, val chat: String, val mapping: String)
    private data class Page(val rows: List<Row>, val bytes: Long)

    private val pages = linkedMapOf<Key, Page>()

    fun save(route: String, session: Session, rows: List<Row>) {
        val key = Key(route, session.key, session.mapping)
        pages.remove(key)
        val recent = ArrayList<Row>(HISTORY_PAGE)
        var bytes = 512L + 2L * (route.length + session.key.length + session.mapping.length)
        for (i in rows.indices.reversed()) {
            val row = rows[i]
            if (row.state != "complete") continue
            // Estimate UTF-16 storage and allow space for row and string objects.
            val size =
                512L +
                    2L * (row.body.length + row.id.length + row.order.length + row.role.length +
                        row.turn.length + row.author.length + row.status.length + row.revision.length)
            if (bytes + size > maxBytes) break
            recent.add(row)
            bytes += size
            if (recent.size == HISTORY_PAGE) break
        }
        if (recent.isEmpty()) return
        recent.reverse()
        pages[key] = Page(recent, bytes)
        while (pages.size > 4 || pages.values.sumOf { it.bytes } > maxBytes)
            pages.remove(pages.keys.first())
    }

    fun take(route: String, session: Session): List<Row> =
        pages.remove(Key(route, session.key, session.mapping))?.rows.orEmpty()

    fun retain(route: String, mappings: Map<String, String>) {
        pages.keys.removeAll { it.route == route && mappings[it.chat] != it.mapping }
    }

    fun clear() = pages.clear()
}
