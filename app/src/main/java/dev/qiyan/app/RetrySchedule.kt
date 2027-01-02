package dev.qiyan.app

import kotlin.random.Random

// One per pairing, retained in memory even if the activity releases the client.
// Use elapsed time so stopping the app neither restarts nor extends a wait.
internal class RetrySchedule {
    private var network: Long? = null
    private var revision = 0L
    private var failures = 0
    private var failedAt = 0L
    private var jitter = 0L
    var pending = false
        private set

    fun changedNetwork(current: Long?, version: Long = 0L) =
        current != null && (current != network || version != revision)

    fun reset() {
        failures = 0
        pending = false
    }

    fun started(current: Long?, version: Long = 0L) {
        if (changedNetwork(current, version)) failures = 0
        revision = version
        network = current
        pending = false
    }

    fun failed(now: Long, stable: Boolean = false) {
        failures = if (stable) 1 else (failures + 1).coerceAtMost(10)
        interrupted(now)
    }

    // A lifecycle cancellation is not a server failure.
    fun interrupted(now: Long) {
        failedAt = now
        jitter = Random.nextLong(200)
        pending = true
    }

    // Null means no timer. Selection, a new network or monitoring can wake the server.
    fun remaining(now: Long, selected: Boolean, canPause: Boolean): Long? {
        check(pending)
        if (!selected && canPause && failures >= 5) return null
        val seconds = if (failures == 0) 5L
        else (1L shl (failures - 1)).coerceAtMost(if (selected) 30L else 300L)
        return (failedAt + seconds * (1000 + jitter) - now).coerceAtLeast(0)
    }
}

// Android can keep the same VPN handle while its underlying network changes.
// Remember the last snapshot through re-registration. Only transport and
// routing changes matter, never signal strength, bandwidth or callback order.
internal class NetworkChanges {
    private var handle: Long? = null
    private var transports: Int? = null
    private var links: Set<String>? = null
    var revision = 0L
        private set

    fun available(network: Long) {
        if (network == handle) return
        handle = network
        transports = null
        links = null
    }

    fun transports(network: Long, next: Int): Boolean {
        if (network != handle || transports == next) return false
        val changed = transports != null
        transports = next
        if (changed) revision++
        return changed
    }

    fun links(network: Long, next: Set<String>): Boolean {
        if (network != handle || links == next) return false
        val changed = links != null
        links = next
        if (changed) revision++
        return changed
    }
}
