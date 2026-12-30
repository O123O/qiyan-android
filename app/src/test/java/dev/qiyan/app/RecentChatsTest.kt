package dev.qiyan.app

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class RecentChatsTest {
    private val worker =
        JSONArray(javaClass.getResource("/http.json")!!.readText())
            .getJSONObject(0)
            .getJSONArray("conversations")
            .sessions()
            .single { it.worker }

    private fun row(n: Int) =
        Row("id$n", "$n", "body$n", "agent", "complete", "t", "", 0, "completed")

    @Test
    fun keepsOnlyTheLastCompletePageAndTransfersOwnership() {
        val cache = RecentChats()
        val history = (1..10).map(::row)
        val pending = row(11).copy(state = "pending")
        val partial = row(12).copy(state = "streaming")
        cache.save("home", worker, history + pending + partial)
        val page = cache.take("home", worker)
        assertEquals(history.takeLast(6), page)
        assertSame(history.last(), page.last())
        assertTrue(cache.take("home", worker).isEmpty())
    }

    @Test
    fun scopesByServerAndMappingAndEvictsOnRemapUnlinkAndTrim() {
        val cache = RecentChats()
        val other = worker.copy(mapping = "new")
        cache.save("a", worker, listOf(row(1)))
        cache.save("b", worker, listOf(row(2)))
        assertTrue(cache.take("a", other).isEmpty())
        cache.retain("a", mapOf(other.key to other.mapping))
        assertTrue(cache.take("a", worker).isEmpty())
        assertEquals(listOf(row(2)), cache.take("b", worker))
        cache.save("a", other, listOf(row(3)))
        cache.retain("a", emptyMap())
        assertTrue(cache.take("a", other).isEmpty())
        cache.save("b", worker, listOf(row(4)))
        cache.clear()
        assertTrue(cache.take("b", worker).isEmpty())
    }

    @Test
    fun evictsLeastRecentAcrossServersAndEnforcesTheByteBudget() {
        val cache = RecentChats()
        for (i in 1..4) cache.save("$i", worker, listOf(row(i)))
        cache.save("1", worker, cache.take("1", worker))
        cache.save("5", worker, listOf(row(5)))
        assertTrue(cache.take("2", worker).isEmpty())
        assertEquals(listOf(row(1)), cache.take("1", worker))
        val small = RecentChats(3500)
        val large = row(1).copy(body = "a".repeat(700))
        small.save("a", worker, listOf(large))
        small.save("b", worker, listOf(large, row(2)))
        assertTrue(small.take("a", worker).isEmpty())
        assertEquals(listOf(large, row(2)), small.take("b", worker))
        small.save("a", worker, listOf(row(1), large.copy(body = "b".repeat(2000))))
        assertTrue(small.take("a", worker).isEmpty())
    }
}
