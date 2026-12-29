package dev.qiyan.app

import org.json.*
import org.junit.Assert.*
import org.junit.Test

class TimelineTest {
    private fun examples(file: String) =
        JSONArray(javaClass.getResource("/$file.json")!!.readText())

    private val events = examples("events")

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
