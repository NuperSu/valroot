package io.valroot.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.storage.BundledSqliteDatabase
import io.valroot.ui.model.ChartData
import io.valroot.ui.model.ChartStyle
import io.valroot.ui.model.ModelInteractiveChart
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant

@OptIn(ExperimentalTestApi::class)
class TimeMachineWorkspaceTest {
    @Test fun utcDateAndTimeDoNotSilentlyReadTheFuture() {
        val now = millis("2026-12-18T12:00:00Z")
        assertEquals(millis("2026-12-17T23:59:59.999Z"), historicalInstant("2026-12-17", "", now))
        assertEquals(millis("2026-12-17T08:15:00Z"), historicalInstant("2026-12-17", "08:15", now))
        assertEquals(millis("2026-12-17T08:15:43.125Z"), historicalInstant("2026-12-17", "08:15:43.125", now))
        assertEquals(now, historicalInstant("2026-12-18", "", now))
        assertNull(historicalInstant("2026-12-18", "12:00:01", now))
        assertNull(historicalInstant("2026-12-19", "", now))
        assertNull(historicalInstant("2026-02-30", "08:15", now))
        assertNull(historicalInstant("2026-12-17", "25:00", now))
    }

    @Test fun historicalWorkspaceOffersRealUtcDateNavigationAndReturnAtPhoneWidth() {
        BundledSqliteDatabase(":memory:").use { db ->
            ModelWorkspaceRestorationTest.RestorationHost().use { host ->
                val present = millis("2026-12-18T12:00:00Z")
                val app = PortfolioApplication(db) { present }
                var returned = false
                runDesktopComposeUiTest(width = 390, height = 850) {
                    setContent {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            TimeMachineWorkspace(app, host, null, 0, null, true) { returned = true }
                        }
                    }
                    onNodeWithText("Viewing 2026-12-17 23:59:59.999 UTC · read-only").assertIsDisplayed()
                    onNodeWithTag("time-machine-previous").performClick()
                    onNodeWithText("Viewing 2026-12-16 23:59:59.999 UTC · read-only").assertIsDisplayed()
                    onNodeWithTag("time-machine-date").performClick()
                    onNodeWithTag("time-machine-date-input").performTextReplacement("2026-12-15")
                    onNodeWithTag("time-machine-time-input").performTextReplacement("08:15:03")
                    onNodeWithTag("time-machine-show-date").performClick()
                    onNodeWithText("Viewing 2026-12-15 08:15:03 UTC · read-only").assertIsDisplayed()
                    onNodeWithTag("time-machine-present").performClick()
                    runOnIdle { assertEquals(true, returned) }
                }
            }
        }
    }

    @Test fun pointerKeyboardAndTapChooseActualTimestampWithoutSelectingOnVerticalScroll() {
        val times = listOf(100L, 149L, 420L)
        val points = ChartData(listOf(30.0, 10.0, 20.0), times, Double::toString, Long::toString)
        val inspected = mutableListOf<Long>()
        runDesktopComposeUiTest(width = 390, height = 350) {
            setContent {
                ModelInteractiveChart(
                    points,
                    ChartStyle.LINE,
                    Modifier.fillMaxWidth().height(200.dp),
                    onCursorTime = { inspected.add(it) },
                )
            }
            val chart = onNodeWithTag("interactive-chart")
            chart.performMouseInput { moveTo(Offset(width / 2f, height / 2f)) }
            runOnIdle { assertEquals(149L, inspected.last()) }
            chart.performMouseInput { exit() }
            chart.performSemanticsAction(SemanticsActions.RequestFocus)
            chart.performKeyInput {
                keyDown(Key.DirectionRight)
                keyUp(Key.DirectionRight)
            }
            runOnIdle { assertEquals(100L, inspected.last()) }
            chart.performTouchInput {
                down(Offset(width - 5f, height / 2f))
                up()
            }
            runOnIdle { assertEquals(420L, inspected.last()) }
            chart.performTouchInput {
                down(Offset(width / 2f, height / 2f))
                moveTo(Offset(width / 2f, height / 2f + 60f))
                up()
            }
            runOnIdle { assertEquals(420L, inspected.last()) }
        }
    }

    private fun millis(at: String): Long = Instant.parse(at).toEpochMilliseconds()
}
