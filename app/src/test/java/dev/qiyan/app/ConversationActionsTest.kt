package dev.qiyan.app

import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ConversationActionsTest {
    @Test
    fun serverPagesWrapInBothDirections() {
        for (count in 2..8) {
            for (current in 0 until count) {
                val previous = serverPageIndex(current, 0, count)
                val next = serverPageIndex(current, 2, count)
                assertEquals(if (current == 0) count - 1 else current - 1, previous)
                assertEquals(current, serverPageIndex(current, 1, count))
                assertEquals(if (current == count - 1) 0 else current + 1, next)
                assertEquals(current, serverPageIndex(next, 0, count))
            }
        }
    }

    @Test
    fun offlineSendExplainsDnsAndPreservesSpecificConnectionErrors() {
        assertEquals(
            "DNS lookup failed. Check your Wi-Fi or VPN.",
            offlineSendReason(true, null),
        )
        val certificate = "Could not verify this server."
        assertEquals(certificate, offlineSendReason(false, certificate))
        assertEquals("Offline. Check your connection or VPN.", offlineSendReason(false, null))
    }

    private val worker =
        JSONArray(javaClass.getResource("/http.json")!!.readText())
            .getJSONObject(0)
            .getJSONArray("conversations")
            .sessions()
            .single { it.worker }
            .copy(turn = "first")

    @Test
    fun restoreWorkerPositionAfterRepliesReorderTheList() {
        val a = worker.copy(key = "worker:a", status = "idle")
        val b = worker.copy(key = "worker:b", status = "working")
        val position = ProjectPosition(a.key, 2, 35)
        val reordered = listOf(a, b).projectWorkers()
        assertEquals(3, position.resolve(reordered, hasAssistant = true))
        assertEquals(2, position.resolve(reordered, hasAssistant = false))
        assertEquals(2, position.resolve(listOf(b), hasAssistant = true))
        assertEquals(0, ProjectPosition("heading", 1, 0).resolve(reordered, hasAssistant = false))
        assertEquals(0, ProjectPosition("qiyan", 0, 0).resolve(reordered, hasAssistant = true))
    }

    @Test
    fun workingWorkersLeadBeforeTheirFirstMessageAndStayInOrder() {
        val assistant = worker.copy(key = "qiyan", status = "working")
        val idle = worker.copy(key = "worker:a", status = "idle", activityAt = 100)
        val first = worker.copy(key = "worker:b", status = "working", activityAt = 0)
        val waiting = worker.copy(key = "worker:c", status = "waiting", activityAt = 90)
        val second = worker.copy(key = "worker:d", status = "working", activityAt = 50)
        val sessions = listOf(assistant, idle, first, waiting, second)
        val expected = listOf(first, second, idle, waiting)
        assertEquals(expected, sessions.projectWorkers())

        val incoming = sessions.mapIndexed { index, session ->
            session.copy(activityAt = 200L + index)
        }
        assertEquals(
            listOf(first, second, waiting, idle).map { it.key },
            incoming.projectWorkers().map { it.key },
        )
        assertEquals(204L, incoming.projectWorkers()[1].activityAt)
    }

    @Test
    fun workersMoveWhenTheirStatusChanges() {
        val a = worker.copy(key = "worker:a", status = "idle")
        val b = worker.copy(key = "worker:b", status = "working")
        val c = worker.copy(key = "worker:c", status = "idle")
        assertEquals(listOf(b, a, c), listOf(a, b, c).projectWorkers())
        val finished = b.copy(status = "idle", activityAt = worker.activityAt + 1)
        val started = c.copy(status = "working")
        assertEquals(listOf(started, finished, a), listOf(a, finished, started).projectWorkers())
    }

    @Test
    fun finalRepliesOutrankActivityAndTiesKeepNicknameOrder() {
        val snapshot =
            JSONArray(javaClass.getResource("/http.json")!!.readText())
                .getJSONObject(0)
                .getJSONArray("conversations")
        snapshot.getJSONObject(1).put("lastReplyAt", 10001).put("lastActivityAt", 10000)
        val a = snapshot.sessions().single { it.worker }.copy(key = "worker:a", status = "idle")
        val b = a.copy(key = "worker:b")
        val c = a.copy(key = "worker:c", activityAt = 30000, replyAt = 0)
        assertEquals(listOf(a, b, c), listOf(a, b, c).projectWorkers())
        val replied = b.withActivity(JSONObject().put("at", 10000).put("lastReplyAt", 10002))
        val statusOnly = a.withActivity(JSONObject().put("at", 20000))
        assertEquals(10001L, statusOnly.listTime)
        assertEquals(20000L, statusOnly.copy(status = "working").listTime)
        assertEquals(0L, c.listTime)
        assertEquals(
            listOf(replied, statusOnly, c),
            listOf(statusOnly, replied, c).projectWorkers(),
        )
    }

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
        val editor = EditorDraft()
        editor.replace("run")
        val revision = editor.revision
        editor.replace("other")
        editor.replace("run")
        editor.acknowledge(revision, emptyList())
        assertEquals("run", editor.text)
        editor.acknowledge(editor.revision, emptyList())
        assertEquals("", editor.text)
    }
}
