package dev.qiyan.app

import android.os.CancellationSignal

// All calls and callbacks run on the main thread. A vendor prompt may disappear
// without delivering either callback, so an explicit retry always replaces it.
internal class UnlockPrompts {
    private var current: CancellationSignal? = null
    private var autoPending = true

    fun begin(manual: Boolean): CancellationSignal? {
        if (!manual && !autoPending) return null
        autoPending = false
        cancelCurrent()
        return CancellationSignal().also { current = it }
    }

    fun finish(signal: CancellationSignal): Boolean {
        if (signal !== current) return false
        current = null
        return true
    }

    fun reset() {
        cancelCurrent()
        autoPending = true
    }

    private fun cancelCurrent() {
        val old = current
        current = null
        old?.cancel()
    }
}
