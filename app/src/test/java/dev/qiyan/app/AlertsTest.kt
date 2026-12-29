package dev.qiyan.app

import org.junit.Assert.*
import org.junit.Test

class AlertsTest {
    @Test
    fun quietHoursWrapMidnight() {
        assertTrue(quietNow(1320, 420, 0))
        assertTrue(quietNow(1320, 420, 1320))
        assertFalse(quietNow(1320, 420, 420))
        assertFalse(quietNow(1320, 420, 1319))
    }

    @Test
    fun daytimeAndEqualBoundaries() {
        assertTrue(quietNow(600, 660, 600))
        assertFalse(quietNow(600, 660, 660))
        assertFalse(quietNow(600, 600, 600))
    }
}
