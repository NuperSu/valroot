package io.valroot.ui

import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

@OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
class DateTimeFieldTest {
    /** Back from the clock returns to the day chosen, and Done keeps it. */
    @Test fun backKeepsTheChosenDay() {
        val zone = TimeZone.currentSystemDefault()
        val now = Instant.parse("2026-12-20T12:00:00Z").toEpochMilliseconds()
        val picked = mutableListOf<Long>()
        androidx.compose.ui.test.v2.runDesktopComposeUiTest(width = 500, height = 900) {
            setContent {
                androidx.compose.material3.MaterialTheme {
                    DateTimeField("Date & time", now, now, { picked += it })
                }
            }
            onNodeWithTag("date-time-field").performClick()
            onAllNodesWithText("December 15, 2026", substring = true).onFirst().performClick()
            onNodeWithText("Next").performClick()
            onNodeWithText("Back").performClick()
            onNodeWithText("Next").performClick()
            onNodeWithText("Done").performClick()
            runOnIdle {
                assertEquals(
                    Instant.parse("2026-12-15T00:00:00Z").toEpochMilliseconds(),
                    pickerDay(picked.single(), zone),
                )
            }
        }
    }

    /** The pickers show the local day and time, and the chosen local day and time become the right moment. */
    @Test fun pickedDaysAndTimesAreLocal() {
        val berlin = TimeZone.of("Europe/Berlin")
        val lateUtc = Instant.parse("2026-12-01T23:30:00Z").toEpochMilliseconds()
        // 23:30 UTC on 1 December is already 2 December in Berlin.
        assertEquals(Instant.parse("2026-12-02T00:00:00Z").toEpochMilliseconds(), pickerDay(lateUtc, berlin))
        assertEquals(lateUtc, pickedMoment(pickerDay(lateUtc, berlin), 0, 30, berlin))
        assertEquals(Instant.parse("2026-12-01T00:00:00Z").toEpochMilliseconds(), pickerDay(lateUtc, TimeZone.UTC))
        assertEquals(lateUtc, pickedMoment(pickerDay(lateUtc, TimeZone.UTC), 23, 30, TimeZone.UTC))
    }

    @Test fun formNumbersAcceptACommaAndMarketPricesStartAtCents() {
        assertEquals("0.5", entered("0,5", "the amount").toString())
        assertEquals(
            "Enter the amount as a number, such as 12.5",
            kotlin.runCatching { entered("abc", "the amount") }.exceptionOrNull()?.message,
        )
        assertEquals(
            "69.56",
            entryPrice(
                io.valroot.core.model.ExactDecimal
                    .parse("69.5563"),
            ).toString(),
        )
        assertEquals(
            "0.00001235",
            entryPrice(
                io.valroot.core.model.ExactDecimal
                    .parse("0.0000123456"),
            ).toString(),
        )
        assertEquals(
            "4938.27",
            plainNumber(
                io.valroot.core.model.ExactDecimal
                    .parse("4938.2700"),
            ),
        )
    }
}
