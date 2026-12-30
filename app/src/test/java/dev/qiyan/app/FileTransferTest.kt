package dev.qiyan.app

import java.util.ArrayDeque
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class FileTransferTest {
    @Test
    fun cancellingBeforeDispatchDoesNotLaunchOrBlockTheNextPicker() {
        val queue = ArrayDeque<Runnable>()
        val scope = CoroutineScope(java.util.concurrent.Executor { queue.add(it) }.asCoroutineDispatcher())
        var resumed = false
        val transfer = FileTransfer(scope) { resumed }
        var opens = 0
        try {
            transfer.launch { opens++ }
            assertFalse(transfer.busy)
            resumed = true
            transfer.launch { opens++ }
            assertTrue(transfer.busy)
            transfer.cancel()
            assertFalse(transfer.busy)
            transfer.launch { opens++ }
            // Completion of the old job must leave the replacement active.
            queue.removeFirst().run()
            assertTrue(transfer.busy)
            transfer.launch { opens++ }
            while (queue.isNotEmpty()) queue.removeFirst().run()
            assertEquals(1, opens)
            assertFalse(transfer.busy)
        } finally {
            scope.cancel()
        }
    }
}
