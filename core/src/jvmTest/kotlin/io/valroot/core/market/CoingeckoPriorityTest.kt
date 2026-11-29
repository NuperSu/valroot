package io.valroot.core.market

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CoingeckoPriorityTest {
    @Test fun backgroundHistoryWaitsAMinuteAfterARequestForTheScreen() {
        val now = 1_800_000_000_000L
        CoingeckoPriority.foreground(now)
        assertFalse(CoingeckoPriority.backgroundMayRun(now + 1_000))
        assertFalse(CoingeckoPriority.backgroundMayRun(now + CoingeckoPriority.YIELD_MILLIS - 1))
        assertTrue(CoingeckoPriority.backgroundMayRun(now + CoingeckoPriority.YIELD_MILLIS))
    }
}
