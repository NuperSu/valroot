package io.valroot.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.Density
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.onboarding.OnboardingAction
import io.valroot.core.storage.BundledSqliteDatabase
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test

/**
 * Release review captures beyond [ModelProductionCaptureTest]: landscape and narrow enlarged-text viewports, an empty
 * portfolio and a partly covered one. Runs only when `VALROOT_RELEASE_CAPTURES` names an output folder.
 */
@OptIn(ExperimentalTestApi::class)
class ReleaseCaptureTest {
    private val output = System.getenv("VALROOT_RELEASE_CAPTURES")?.let(::File)

    private enum class State { POPULATED, EMPTY, PARTIAL }

    private val now = 1_800_000_000_000L

    private fun ComposeUiTest.capture(
        prefix: String,
        name: String,
    ) {
        ImageIO.write(onAllNodes(isRoot()).onLast().captureToImage().toAwtImage(), "png", File(output, "$prefix-$name.png"))
    }

    private fun ComposeUiTest.scrollThrough(
        prefix: String,
        page: String,
        headings: List<String>,
    ) {
        for (heading in headings) {
            if (onAllNodesWithText(heading).fetchSemanticsNodes().isEmpty() &&
                runCatching { onNodeWithTag("model-content").performScrollToNode(hasText(heading)) }.isFailure
            ) {
                continue
            }
            runCatching { onNodeWithTag("model-content").performScrollToNode(hasText(heading)) }
            capture(prefix, "$page-${heading.lowercase().replace(' ', '-')}")
        }
    }

    private fun journey(
        width: Int,
        height: Int,
        fontScale: Float,
        state: State,
    ) {
        BundledSqliteDatabase(":memory:").use { db ->
            ModelWorkspaceRestorationTest.RestorationHost().use { host ->
                val app = PortfolioApplication(db) { now }
                app.settings.updateOnboarding(OnboardingAction.Skip)
                if (state != State.EMPTY) app.demo.seed()
                if (state == State.PARTIAL) stageHyperEvmDifference(app, now)
                val prefix = "${state.name.lowercase()}-${width}x$height-$fontScale"
                runDesktopComposeUiTest(width = width, height = height) {
                    setContent {
                        val density = LocalDensity.current
                        CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) { ValrootApp(app, host) }
                    }
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("model-MAIN").fetchSemanticsNodes().isNotEmpty() }
                    waitForIdle()
                    capture(prefix, "main")
                    onNodeWithTag("model-PORTFOLIO").performClick()
                    waitForIdle()
                    capture(prefix, "portfolio")
                    scrollThrough(prefix, "portfolio", listOf("Performance", "Portfolio tools and currency"))
                    if (state != State.EMPTY) {
                        onNodeWithTag("coin-BTC").performScrollTo().performClick()
                        waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("coin-accounting-ready").fetchSemanticsNodes().isNotEmpty() }
                        capture(prefix, "coin-general")
                        onNodeWithTag("detail-Transactions").performScrollTo().performClick()
                        waitForIdle()
                        capture(prefix, "coin-transactions")
                        onNodeWithTag("model-back").performClick()
                    }
                    onNodeWithTag("add-transaction").performClick()
                    capture(prefix, "add-method")
                    onNodeWithContentDescription("Close").performClick()
                    onNodeWithTag("model-INSIGHTS").performClick()
                    waitForIdle()
                    capture(prefix, "insights")
                    scrollThrough(
                        prefix,
                        "insights",
                        listOf("Portfolio Performance", "Portfolio Diversity", "Gains Reporting", "Asset Location", "Fees", "Asset Worth"),
                    )
                    openConnections()
                    waitForIdle()
                    capture(prefix, "accounts")
                    if (state == State.PARTIAL) {
                        onAllNodesWithText("HyperEVM wallet").onLast().performScrollTo().performClick()
                        waitForIdle()
                        capture(prefix, "accounts-hyperevm")
                        onAllNodesWithText("Close").onLast().performClick()
                        waitForIdle()
                    }
                    repeat(3) {
                        if (onAllNodesWithTag("model-menu").fetchSemanticsNodes().isEmpty()) {
                            onNodeWithTag("model-back").performClick()
                            waitForIdle()
                        }
                    }
                    openSettings()
                    waitForIdle()
                    capture(prefix, "settings")
                }
            }
        }
    }

    /**
     * Loading states: the host's database queue is held by a task that waits, so every screen shows what it shows before
     * its data arrives; releasing it lets the same screens finish loading.
     */
    private fun loading(
        width: Int,
        height: Int,
    ) {
        BundledSqliteDatabase(":memory:").use { db ->
            ModelWorkspaceRestorationTest.RestorationHost().use { host ->
                val app = PortfolioApplication(db) { now }
                app.settings.updateOnboarding(OnboardingAction.Skip)
                app.demo.seed()
                val opening = java.util.concurrent.CountDownLatch(1)
                val screens = java.util.concurrent.CountDownLatch(1)

                fun hold(latch: java.util.concurrent.CountDownLatch) =
                    host.dispatcher.dispatch(kotlin.coroutines.EmptyCoroutineContext, Runnable { latch.await() })
                hold(opening)
                val prefix = "loading-${width}x$height-1.0"
                try {
                    runDesktopComposeUiTest(width = width, height = height) {
                        setContent { ValrootApp(app, host) }
                        mainClock.advanceTimeBy(1_000)
                        waitForIdle()
                        capture(prefix, "opening")
                        opening.countDown()
                        waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("model-PORTFOLIO").fetchSemanticsNodes().isNotEmpty() }
                        waitForIdle()
                        // Screens opened while the queue is busy (for example during a refresh) show their loading state.
                        hold(screens)
                        onNodeWithTag("model-PORTFOLIO").performClick()
                        mainClock.advanceTimeBy(1_000)
                        capture(prefix, "portfolio")
                        onNodeWithTag("model-INSIGHTS").performClick()
                        mainClock.advanceTimeBy(1_000)
                        capture(prefix, "insights")
                        screens.countDown()
                        waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("Balance").fetchSemanticsNodes().isNotEmpty() }
                        capture(prefix, "insights-loaded")
                    }
                } finally {
                    opening.countDown()
                    screens.countDown()
                }
            }
        }
    }

    @Test fun captureReleaseReviewStates() {
        val folder = output ?: return
        folder.mkdirs()
        for ((width, height, scale) in listOf(Triple(800, 360, 1f), Triple(320, 700, 1.5f))) journey(width, height, scale, State.POPULATED)
        for ((width, height, scale) in listOf(Triple(360, 800, 1f), Triple(1440, 900, 1f))) {
            journey(width, height, scale, State.EMPTY)
            journey(width, height, scale, State.PARTIAL)
            loading(width, height)
        }
    }
}
