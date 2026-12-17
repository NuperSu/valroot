package io.valroot.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import io.valroot.core.application.ActivityFilter
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.model.AccountId
import io.valroot.core.model.OwnerId
import io.valroot.core.ownership.Account
import io.valroot.core.ownership.AccountKind
import io.valroot.core.ownership.Owner
import io.valroot.core.storage.BundledSqliteDatabase
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class CsvImportReviewPaginationTest {
    private fun csv(badType: String) =
        buildString {
            appendLine("Date,Type,Asset,Quantity")
            appendLine("2026-01-15T10:00:00Z,deposit,USD,50")
            repeat(52) { appendLine("2026-01-15T10:00:00Z,$badType,USD,1") }
        }

    @Test
    fun laterIssuesCanBeReviewedAndChoosingAnotherFileRestartsTheReview() {
        BundledSqliteDatabase(":memory:").use { db ->
            ModelWorkspaceRestorationTest.RestorationHost().use { delegate ->
                val app = PortfolioApplication(db) { 1_800_000_000_000L }
                app.snapshot()
                app.accounts.saveOwner(Owner(OwnerId("owner"), "Owner"))
                app.accounts.saveAccount(Account(AccountId("account"), OwnerId("owner"), "Test account", AccountKind.ACCOUNT))
                var reply = "first.csv" to csv("bad-first")
                val host =
                    object : PlatformActions by delegate {
                        override fun openTextFile(
                            maxChars: Int,
                            onResult: (name: String, text: String?) -> Unit,
                        ) = onResult(reply.first, reply.second)
                    }
                runDesktopComposeUiTest(width = 520, height = 760) {
                    setContent { ValrootTheme(AppearanceTheme.LIGHT) { CsvImportFlow(app, host, onClose = {}) } }
                    waitUntil(timeoutMillis = 10_000) {
                        runCatching { onNodeWithTag("csv-choose-file").assertIsEnabled() }.isSuccess
                    }
                    onNodeWithTag("csv-choose-file").performClick()
                    waitUntil(timeoutMillis = 10_000) {
                        onAllNodesWithText("Issues 1–8 of 52").fetchSemanticsNodes().isNotEmpty()
                    }
                    onNodeWithTag("csv-issues-previous").assertIsNotEnabled()
                    onNodeWithText("Line 54: Unknown type \"bad-first\"").assertDoesNotExist()
                    repeat(6) { onNodeWithTag("csv-issues-next").performScrollTo().performClick() }
                    onNodeWithText("Issues 49–52 of 52").assertExists()
                    onNodeWithText("Line 54: Unknown type \"bad-first\"").assertExists()
                    onNodeWithTag("csv-issues-next").assertIsNotEnabled()
                    onNodeWithTag("csv-issues-previous").performScrollTo().performClick()
                    onNodeWithText("Issues 41–48 of 52").assertExists()

                    runOnIdle {
                        assertEquals(0, app.transactions.entries(ActivityFilter()).size)
                        reply = "second.csv" to csv("bad-second")
                    }
                    onNodeWithTag("csv-choose-file").performScrollTo().performClick()
                    waitUntil(timeoutMillis = 10_000) {
                        onAllNodesWithText("Line 3: Unknown type \"bad-second\"").fetchSemanticsNodes().isNotEmpty()
                    }
                    onNodeWithText("Issues 1–8 of 52").assertExists()
                    onNodeWithTag("csv-issues-previous").assertIsNotEnabled()
                    onNodeWithTag("csv-import").performScrollTo().assertIsEnabled().performClick()
                    waitUntil(timeoutMillis = 10_000) {
                        onAllNodesWithText("Imported 1 transaction. Skipped 0 already imported and 52 that can't be imported.")
                            .fetchSemanticsNodes()
                            .isNotEmpty()
                    }
                    runOnIdle { assertEquals(1, app.transactions.entries(ActivityFilter()).size) }
                }
            }
        }
    }
}
