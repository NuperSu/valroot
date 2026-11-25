package io.valroot.desktop

/**
 * Elapsed time for the privacy-lock delay that keeps counting while the computer sleeps. The monotonic clock pauses
 * during suspend and the wall clock can be moved, so each reading adds the larger advance of the two since the previous
 * reading: suspend is counted, and setting the clock back never shortens the delay.
 */
internal class LockClock(
    private val nanoTime: () -> Long = System::nanoTime,
    private val wallMillis: () -> Long = System::currentTimeMillis,
) {
    private var lastNanos = nanoTime()
    private var lastWall = wallMillis()
    private var elapsed = 0L

    @Synchronized
    fun elapsedMillis(): Long {
        val nanos = nanoTime()
        val wall = wallMillis()
        elapsed += maxOf((nanos - lastNanos) / 1_000_000L, wall - lastWall, 0L)
        // Sub-millisecond monotonic remainders carry over to the next reading.
        lastNanos = nanos - (nanos - lastNanos) % 1_000_000L
        lastWall = wall
        return elapsed
    }
}
