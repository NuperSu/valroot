package io.valroot.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.storage.BundledSqliteDatabase
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Only a phone refreshes prices by pulling a page down. On desktop a mouse or trackpad scroll would only reveal the
 * indicator, so pages are plain and the header keeps its refresh button.
 */
@OptIn(ExperimentalTestApi::class)
class PullToRefreshTest {
    @Test fun onlyAPhonePullsPagesDownToRefresh() {
        for (phone in listOf(false, true)) {
            BundledSqliteDatabase(":memory:").use { db ->
                TestHost().use { delegate ->
                    val host =
                        object : PlatformActions by delegate {
                            override val pullToRefresh = phone
                        }
                    val app = PortfolioApplication(db) { System.currentTimeMillis() }
                    app.demo.seed()
                    runDesktopComposeUiTest(width = 390, height = 844) {
                        setContent { ValrootApp(app, host) }
                        waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("model-content").fetchSemanticsNodes().isNotEmpty() }
                        assertEquals(
                            if (phone) 1 else 0,
                            onAllNodesWithTag("pull-to-refresh").fetchSemanticsNodes().size,
                            "Main, phone=$phone",
                        )
                        assertEquals(
                            if (phone) 0 else 1,
                            onAllNodesWithTag("model-refresh").fetchSemanticsNodes().size,
                            "Main, phone=$phone",
                        )
                        openAdvancedTools()
                        waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("page-content").fetchSemanticsNodes().isNotEmpty() }
                        assertEquals(
                            if (phone) 1 else 0,
                            onAllNodesWithTag("pull-to-refresh").fetchSemanticsNodes().size,
                            "detailed pages, phone=$phone",
                        )
                    }
                }
            }
        }
    }
}
