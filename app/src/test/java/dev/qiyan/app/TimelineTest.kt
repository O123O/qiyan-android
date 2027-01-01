package dev.qiyan.app

import org.json.*
import org.junit.Assert.*
import org.junit.Test

class TimelineTest {
    private fun examples(file: String) =
        JSONArray(javaClass.getResource("/$file.json")!!.readText())

    private val events = examples("events")

    @Test
    fun agentModelsNeverShiftToAnotherTaskOrSurviveAnEmptySnapshot() {
        val timeline = Timeline()
        val event = events.getJSONObject(4)
        val tasks = event.getJSONObject("tasks")
        tasks.put("agents", JSONArray("""[{"model":"small"},{"description":"Review","model":"pi/large"}]"""))
        assertTrue(timeline.apply(event))
        assertEquals("Testing · 1 scheduled", timeline.state)
        assertEquals(listOf(AgentInfo("Subagent 1", "small"), AgentInfo("Review", "pi/large")),
            timeline.tasks!!.agents)
        tasks.remove("agents")
        timeline.apply(event)
        assertEquals(AgentInfo("Subagent 1", null), timeline.tasks!!.agents.first())
        tasks.put("subagents", 1000000)
        timeline.apply(event)
        assertEquals(32, timeline.tasks!!.agents.size)
        timeline.apply(JSONObject("""{"type":"state"}"""))
        assertNull(timeline.tasks)
        assertTrue(timeline.state.isEmpty())
    }

    @Test
    fun cachedRowsRequireAnExactMatchInsideAnAtomicReset() {
        val timeline = Timeline()
        val reuse = events.getJSONObject(events.length() - 1).put("seq", 2)
        val revision = reuse.getString("revision")
        val row = Row(events.getJSONObject(6).getJSONObject("row"), revision).copy(state = "complete")
        val cached = listOf(row, row.copy(id = "removed", revision = "old"))
        assertTrue(timeline.apply(events.getJSONObject(5)))
        assertFalse(timeline.apply(reuse))
        assertFalse(timeline.apply(reuse, listOf(row.copy(state = "streaming"))))
        assertTrue(timeline.apply(reuse, cached))
        assertTrue(timeline.rows().isEmpty())
        assertTrue(timeline.apply(events.getJSONObject(7)))
        assertSame(row, timeline.rows().single())
        assertFalse(timeline.apply(reuse.put("seq", 4), cached))
        assertTrue(timeline.apply(events.getJSONObject(8)))
        assertTrue(timeline.rows().single().revision.isEmpty())
        assertTrue(timeline.apply(events.getJSONObject(6).put("seq", 5).put("revision", "invalid")))
        assertTrue(timeline.rows().single().revision.isEmpty())
    }

    @Test
    fun sharedFixtures() {
        val list = events.getJSONObject(1).getJSONArray("conversations").sessions()
        assertEquals(listOf("qiyan", "worker:mobile"), list.map { it.key })
        val timeline = Timeline()
        for (i in 4..9) assertTrue(timeline.apply(events.getJSONObject(i)))
        assertEquals("Hello world", timeline.rows().single().body)
        assertEquals("002", timeline.rows().single().order)
        assertEquals("prev", timeline.cursor)
        assertTrue(timeline.state.contains("Testing"))
        assertTrue(timeline.apply(events.getJSONObject(10)))
        assertTrue(timeline.rows().isEmpty())
        assertTrue(timeline.apply(JSONObject().put("type", "future")))
        assertEquals(6L, timeline.seq)
        val http = examples("http")
        timeline.older(http.getJSONObject(1))
        assertNull(timeline.cursor)
        assertEquals("a:0", timeline.rows().single().id)
        assertEquals("Checking", http.getJSONObject(2).traceText())
        assertEquals(1, examples("commands").getJSONObject(0).getInt("protocol"))
    }

    @Test
    fun resetIsAtomicAndRangePreservesOlderPages() {
        val timeline = Timeline()
        for (i in 5..7) timeline.apply(events.getJSONObject(i))
        timeline.older(examples("http").getJSONObject(1))
        val begin = events.getJSONObject(5).put("from", "000").put("seq", 9)
        assertTrue(timeline.apply(begin))
        assertEquals(2, timeline.rows().size)
        assertTrue(timeline.apply(events.getJSONObject(7).put("seq", 10)))
        assertEquals("a:0", timeline.rows().single().id)
        assertFalse(timeline.apply(events.getJSONObject(10).put("seq", 12)))
        assertEquals(10L, timeline.seq)
        timeline.apply(begin.put("seq", 11).put("from", JSONObject.NULL))
        timeline.apply(events.getJSONObject(7).put("seq", 12))
        assertTrue(timeline.rows().isEmpty())
    }

    @Test
    fun rangeWithoutHistoryOverlapRestartsPagingEvenWithAPendingRowInCommon() {
        val timeline = Timeline()
        for (i in 5..7) assertTrue(timeline.apply(events.getJSONObject(i)))
        timeline.older(examples("http").getJSONObject(1))
        assertNull(timeline.cursor)
        val pending = JSONObject(events.getJSONObject(6).toString()).put("seq", 4)
        pending
            .getJSONObject("row")
            .put("id", "pending:message")
            .put("state", "pending")
            .put("order", "zz005")
        assertTrue(timeline.apply(pending))

        val composite = "1780000000000:assistant-final:turn:part+1/&?"
        val begin =
            events.getJSONObject(5).put("seq", 700).put("from", "051").put("olderCursor", composite)
        assertTrue(timeline.apply(begin))
        val newest = events.getJSONObject(6).put("seq", 701)
        newest.getJSONObject("row").put("id", "a:51").put("order", "051").put("state", "complete")
        assertTrue(timeline.apply(newest))
        assertTrue(timeline.apply(pending.put("seq", 702)))
        assertEquals(listOf("a:0", "a:1", "pending:message"), timeline.rows().map { it.id })
        assertNull(timeline.cursor)
        assertTrue(timeline.apply(events.getJSONObject(7).put("seq", 703)))
        assertEquals(listOf("a:51", "pending:message"), timeline.rows().map { it.id })
        assertEquals(composite, timeline.cursor)

        val page = examples("http").getJSONObject(1)
        page.getJSONArray("rows").getJSONObject(0).put("id", "a:50").put("order", "050")
        page.put("hasOlder", true).put("olderCursor", "1780000000000:assistant:earlier")
        timeline.older(page)
        assertEquals(listOf("a:50", "a:51", "pending:message"), timeline.rows().map { it.id })
        assertEquals("1780000000000:assistant:earlier", timeline.cursor)
    }

    @Test
    fun overlappingRangeKeepsLoadedPagesAndTheirCursor() {
        val timeline = Timeline()
        for (i in 5..7) assertTrue(timeline.apply(events.getJSONObject(i)))
        val page = examples("http").getJSONObject(1)
        page.put("hasOlder", true).put("olderCursor", "1780000000000:assistant:earlier")
        timeline.older(page)
        assertTrue(timeline.apply(events.getJSONObject(5).put("seq", 900).put("from", "001")))
        val updated = events.getJSONObject(6).put("seq", 901)
        updated.getJSONObject("row").put("body", "Finished").put("state", "complete")
        assertTrue(timeline.apply(updated))
        assertTrue(timeline.apply(events.getJSONObject(7).put("seq", 902)))
        assertEquals(listOf("a:0", "a:1"), timeline.rows().map { it.id })
        assertEquals("Finished", timeline.rows().last().body)
        assertEquals("1780000000000:assistant:earlier", timeline.cursor)
    }

    @Test
    fun newerOperationsAndUnknownEnumsRemainForwardCompatible() {
        val timeline = Timeline()
        timeline.apply(events.getJSONObject(5))
        val upsert = events.getJSONObject(6)
        upsert.getJSONObject("row").put("state", "future").put("extra", true)
        timeline.apply(upsert)
        timeline.apply(events.getJSONObject(7))
        assertTrue(timeline.apply(JSONObject().put("type", "future").put("seq", 4)))
        assertTrue(timeline.apply(events.getJSONObject(8).put("seq", 5)))
        assertEquals("Hello world", timeline.rows().single().body)
        assertFalse(timeline.apply(events.getJSONObject(8).put("seq", 6).put("id", "missing")))
    }

    @Test
    fun streamingBurstsKeepSequenceAndRespectCorrectionsBeforeDisplay() {
        val timeline = Timeline()
        for (i in 5..7) assertTrue(timeline.apply(events.getJSONObject(i)))
        val initial = timeline.rows().single()
        val append = events.getJSONObject(8)
        for (n in 4..103) assertTrue(timeline.apply(append.put("seq", n)))
        assertEquals(103L, timeline.seq)
        assertFalse(timeline.apply(append.put("seq", 105)))
        assertEquals("Hello" + " world".repeat(100), timeline.rows().single().body)
        assertEquals("Hello", initial.body)
        assertTrue(timeline.apply(append.put("seq", 104)))
        val final = events.getJSONObject(6).put("seq", 105)
        final.getJSONObject("row").put("body", "Corrected").put("state", "complete")
        assertTrue(timeline.apply(final))
        assertEquals("Corrected", timeline.rows().single().body)
    }

    @Test
    fun staleOlderPageDoesNotOverwriteLiveText() {
        val timeline = Timeline()
        for (i in 5..8) timeline.apply(events.getJSONObject(i))
        val page = examples("http").getJSONObject(1)
        page.getJSONArray("rows").getJSONObject(0).put("id", "a:1")
        timeline.older(page)
        assertEquals("Hello world", timeline.rows().single().body)
    }

    @Test
    fun refusesEmbeddedCredentialsOrUnexpectedRoutes() {
        for (url in
            listOf(
                "file:///tmp",
                "https://user:secret@example.org",
                "http://example.org/?token=x",
                "http://localhost/a",
            )) assertNull(serverOrigin(url))
        assertEquals("https://example.org", serverOrigin("https://example.org/"))
    }
}
