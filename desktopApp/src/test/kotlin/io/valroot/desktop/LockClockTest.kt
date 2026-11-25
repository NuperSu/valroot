package io.valroot.desktop

import kotlin.test.Test
import kotlin.test.assertEquals

class LockClockTest {
    @Test fun sleepCountsAndSettingTheClockBackDoesNotShortenTheDelay() {
        var nanos = 5_000_000_000L
        var wall = 1_800_000_000_000L
        val clock = LockClock({ nanos }, { wall })
        val left = clock.elapsedMillis()
        // Awake for one second, then asleep for an hour: the monotonic clock stops, the wall clock does not.
        nanos += 1_000_000_000L
        wall += 1_000L + 3_600_000L
        assertEquals(3_601_000L, clock.elapsedMillis() - left)
        // The wall clock is set back a day; awake time still counts and the reading never decreases.
        wall -= 86_400_000L
        nanos += 2_000_000_000L
        assertEquals(3_603_000L, clock.elapsedMillis() - left)
    }
}
