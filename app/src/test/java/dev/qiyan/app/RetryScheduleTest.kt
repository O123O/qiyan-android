package dev.qiyan.app

import org.junit.Assert.*
import org.junit.Test

class RetryScheduleTest {
    private val retry = RetrySchedule()

    @Test
    fun activeWorkerKeepsFastRetriesAndStableConnectionResetsThem() {
        for (seconds in listOf(1, 2, 4, 8, 16, 30, 30, 30, 30, 30, 30)) {
            retry.started(1L)
            retry.failed(100L)
            val delay = retry.remaining(100L, selected = true, canPause = true)!!
            assertTrue(delay in seconds * 1000L until seconds * 1200L)
        }
        retry.started(1L)
        retry.failed(100L, stable = true)
        assertTrue(retry.remaining(100L, true, true)!! in 1000L..1199L)
    }

    @Test
    fun reopeningDoesNotRestartOrExtendTheWait() {
        retry.started(1L)
        retry.failed(100L)
        val delay = retry.remaining(100L, false, true)!!
        assertEquals(delay - 500, retry.remaining(600L, false, true))
        assertEquals(0L, retry.remaining(2000L, false, true))
        assertFalse(retry.changedNetwork(1L))
        assertFalse(retry.changedNetwork(null))
    }

    @Test
    fun hiddenServerPausesUnlessMonitoringOrNetworkDetectionIsUnavailable() {
        for (attempt in 1..12) {
            retry.started(1L)
            retry.failed(0L)
            if (attempt < 5) assertNotNull(retry.remaining(0L, false, true))
            else assertNull(retry.remaining(Long.MAX_VALUE, false, true))
        }
        assertTrue(retry.remaining(0L, false, false)!! in 300000L..359999L)
        assertTrue(retry.remaining(0L, true, true)!! in 30000L..35999L)
        assertTrue(retry.changedNetwork(2L))
        retry.started(2L)
        assertFalse(retry.pending)
        retry.failed(0L)
        assertTrue(retry.remaining(0L, false, true)!! in 1000L..1199L)
    }

    @Test
    fun plannedStopAfterRecoveryDoesNotCarryOldFailuresIntoANewOutage() {
        repeat(5) {
            retry.started(1L)
            retry.failed(100L)
        }
        retry.started(1L)
        retry.reset()
        retry.started(1L)
        retry.failed(200L)
        assertTrue(retry.remaining(200L, false, true)!! in 1000L..1199L)
    }

    @Test
    fun firstNetworkAfterOfflineCountsAsAChange() {
        retry.started(null)
        retry.failed(0L)
        assertTrue(retry.changedNetwork(1L))
    }

    @Test
    fun transportAndDnsChangesWakeTheSameVpnOnlyOnce() {
        val path = NetworkChanges()
        path.available(45L)
        assertFalse(path.transports(45L, 1))
        assertFalse(path.links(45L, setOf("dns1", "route1")))
        repeat(5) {
            retry.started(45L, path.revision)
            retry.failed(0L)
        }
        assertNull(retry.remaining(50000L, false, true))
        path.available(45L)
        assertFalse(path.transports(45L, 1))
        assertFalse(path.links(45L, setOf("route1", "dns1")))
        assertFalse(retry.changedNetwork(45L, path.revision))
        assertTrue(path.transports(45L, 2))
        assertTrue(retry.changedNetwork(45L, path.revision))
        retry.started(45L, path.revision)
        assertFalse(path.transports(45L, 2))
        assertFalse(retry.changedNetwork(45L, path.revision))
        assertTrue(path.links(45L, setOf("dns2", "route1")))
        assertTrue(retry.changedNetwork(45L, path.revision))
        path.available(100L)
        assertFalse(path.links(45L, emptySet()))
        assertFalse(path.links(100L, setOf("dns3")))
    }

    @Test
    fun stoppingDuringLoginKeepsACooldownWithoutCountingAnOutage() {
        repeat(8) {
            retry.started(1L)
            retry.interrupted(100L)
            assertTrue(retry.remaining(200L, false, true)!! > 0)
        }
        retry.started(1L)
        retry.failed(500L)
        assertTrue(retry.remaining(500L, false, true)!! in 1000L..1199L)
    }
}
