package dev.qiyan.app

import org.junit.Assert.*
import org.junit.Test

class UnlockPromptsTest {
    @Test
    fun missingCallbackCanBeRetriedAndStaleCallbacksCannotUnlock() {
        val requests = UnlockPrompts()
        val stalled = requireNotNull(requests.begin(manual = false))
        assertNull(requests.begin(manual = false))
        var acceptedOnCancel = false
        stalled.setOnCancelListener { acceptedOnCancel = requests.finish(stalled) }
        val retry = requireNotNull(requests.begin(manual = true))
        assertTrue(stalled.isCanceled)
        assertFalse(acceptedOnCancel)
        assertFalse(requests.finish(stalled))
        assertTrue(requests.finish(retry))
        assertFalse(requests.finish(retry))
    }

    @Test
    fun cancellationRequiresATapUntilAnotherLockCycle() {
        val requests = UnlockPrompts()
        val first = requireNotNull(requests.begin(manual = false))
        assertTrue(requests.finish(first))
        assertNull(requests.begin(manual = false))
        val retry = requireNotNull(requests.begin(manual = true))
        requests.reset()
        assertTrue(retry.isCanceled)
        val fresh = requireNotNull(requests.begin(manual = false))
        assertFalse(requests.finish(retry))
        assertTrue(requests.finish(fresh))
    }
}
