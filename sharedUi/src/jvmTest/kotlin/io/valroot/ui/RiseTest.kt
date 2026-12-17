package io.valroot.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.storage.BundledSqliteDatabase
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class RiseTest {
    @Test
    fun holdsTheSettledMarkAcrossHostHandoffUntilPortfolioIsReady() {
        BundledSqliteDatabase(":memory:").use { db ->
            TestHost().use { host ->
                val app = PortfolioApplication(db) { System.currentTimeMillis() }
                app.demo.seed()
                runDesktopComposeUiTest {
                    var opened by mutableStateOf(false)
                    setContent {
                        ValrootStartup {
                            if (opened) ValrootApp(app, host) else ValrootStartScreen()
                        }
                    }
                    waitForIdle()
                    mainClock.advanceTimeBy(5000)
                    val pixels = onNodeWithTag("start-screen").captureToImage().toPixelMap()
                    assertEquals(Color(0xFF080809), pixels[0, 0])
                    assertEquals(Color(0xFF38DC5B), pixels[pixels.width / 2, pixels.height / 2 - 12])
                    runOnIdle { opened = true }
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("start-screen").fetchSemanticsNodes().isEmpty() }
                }
            }
        }
    }

    @Test
    fun quickLaunchCompletesTheRiseOnce() =
        runDesktopComposeUiTest {
            mainClock.autoAdvance = false
            var ready by mutableStateOf(true)
            setContent { ValrootStartup { StartupPending(ready) } }
            mainClock.advanceTimeBy(240)
            val pixels = onNodeWithTag("start-screen").captureToImage().toPixelMap()
            val x = pixels.width / 2
            val y = pixels.height / 2
            kotlin.test.assertTrue(pixels[x - 33, y].green > 0.7f)
            assertEquals(Color(0xFF080809), pixels[x + 32, y])
            mainClock.advanceTimeBy(1000)
            onNodeWithTag("start-screen").assertDoesNotExist()
            runOnIdle { ready = false }
            mainClock.advanceTimeByFrame()
            onNodeWithTag("start-screen").assertDoesNotExist()
        }

    @Test
    fun openingFailureIsVisibleImmediately() =
        runDesktopComposeUiTest {
            mainClock.autoAdvance = false
            setContent { ValrootStartup { ValrootStartScreen(failed = true) } }
            onNodeWithText("Could not open local data").assertIsDisplayed()
        }
}
