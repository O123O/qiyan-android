package dev.qiyan.app

import java.util.UUID
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class ConversationActionsTest {
    private val worker =
        JSONArray(javaClass.getResource("/http.json")!!.readText())
            .getJSONObject(0)
            .getJSONArray("conversations")
            .sessions()
            .single { it.worker }
            .copy(turn = "first")

    @Test
    fun writesUseTheDisplayedMapping() {
        val message = worker.messageBody(Draft("  send this  "))
        assertEquals(worker.mapping, message.getString("mappingId"))
        assertEquals("send this", message.getString("text"))
        UUID.fromString(message.getString("clientId"))
        val goal = worker.goalBody("set", " ship ")
        assertEquals(worker.mapping, goal.getString("mappingId"))
        assertEquals("ship", goal.getString("objective"))
        UUID.fromString(goal.getString("requestId"))
        for (action in listOf("pause", "resume", "cancel")) {
            val control = worker.goalBody(action, null)
            assertEquals(worker.mapping, control.getString("mappingId"))
            assertEquals(action, control.getString("action"))
            assertFalse(control.has("objective"))
        }
    }

    @Test
    fun unchangedRetryReusesItsIdAfterAnUncertainSend() {
        val first = Draft("run")
        fun id(draft: Draft) = worker.messageBody(draft).getString("clientId")
        val original = id(first)
        assertEquals(original, id(first))
        assertNotEquals(original, id(Draft("run")))
    }

    @Test
    fun interruptRequiresTheSameActiveTurnAndMapping() {
        val body = requireNotNull(worker.interruptBody(worker.copy(activityAt = 123)))
        assertEquals(worker.turn, body.getString("turnId"))
        assertEquals(worker.mapping, body.getString("mappingId"))
        assertNull(worker.interruptBody(null))
        assertNull(worker.interruptBody(worker.copy(key = "worker:other")))
        assertNull(worker.interruptBody(worker.copy(mapping = "replacement")))
        assertNull(worker.interruptBody(worker.copy(turn = "second")))
        val idle = worker.copy(turn = "")
        assertNull(idle.interruptBody(idle))
    }

    @Test
    fun delayedSuccessLeavesNewDraftsIntactEvenWithIdenticalText() {
        val sent = Draft("run")
        val drafts = mutableMapOf(worker.key to sent, "qiyan" to Draft("other"))
        val replacement = Draft("run")
        drafts[worker.key] = replacement
        drafts.acknowledge(worker.key, sent)
        assertSame(replacement, drafts[worker.key])
        drafts.acknowledge(worker.key, replacement)
        assertFalse(drafts.containsKey(worker.key))
        assertEquals("other", drafts["qiyan"]?.text)
    }
}
