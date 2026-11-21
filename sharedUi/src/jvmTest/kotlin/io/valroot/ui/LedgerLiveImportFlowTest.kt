package io.valroot.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.imports.LedgerLive
import io.valroot.core.storage.BundledSqliteDatabase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Choosing a Ledger Live export in the CSV import opens the Ledger import; every address and hash is generated. */
@OptIn(ExperimentalTestApi::class)
class LedgerLiveImportFlowTest {
    private val address = "0x" + "c3".repeat(20)

    private fun hash(n: Int) = "0x" + n.toString(16).padStart(64, '0')

    private val export =
        LedgerLive.HEADER.joinToString(",") + "\n" +
            "2026-01-01T00:00:00.000Z,Confirmed,ETH,IN,2,,${hash(1)},Ethereum 1,$address,USD,1,1\n" +
            "2026-01-02T00:00:00.000Z,Confirmed,WOM,IN,10,,${hash(2)},Ethereum 1,$address,USD,1,1\n" +
            "2026-01-03T00:00:00.000Z,Confirmed,ETH,OUT,1.001,0.001,${hash(3)},Ethereum 1,$address,USD,1,1\n"

    @Test
    fun aLedgerExportIsImportedIntoItsOwnAccountAfterItsCoinsAreChosen() {
        BundledSqliteDatabase(":memory:").use { db ->
            ModelWorkspaceRestorationTest.RestorationHost().use { delegate ->
                val app = PortfolioApplication(db) { 1_800_000_000_000L }
                app.snapshot()
                val host =
                    object : PlatformActions by delegate {
                        override fun openTextFile(
                            maxChars: Int,
                            onResult: (name: String, text: String?) -> Unit,
                        ) = onResult("ledger.csv", export)
                    }
                var changed = 0
                runDesktopComposeUiTest(width = 900, height = 1600) {
                    setContent {
                        ValrootTheme(AppearanceTheme.LIGHT) {
                            CsvImportFlow(app, host, onClose = {}, onChanged = { changed++ })
                        }
                    }
                    waitUntil(timeoutMillis = 10_000) { runCatching { onNodeWithTag("csv-choose-file").assertIsEnabled() }.isSuccess }
                    onNodeWithTag("csv-choose-file").performClick()
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("ledger-account-Ethereum 1").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithText("Into a new local account, “Ledger · Ethereum 1”.").assertIsDisplayed()
                    onNodeWithText("2 new · 1 need a coin").assertIsDisplayed()
                    // No CoinGecko coin is known here, so the token is counted without a price.
                    onNodeWithText("Which coin is WOM?").assertIsDisplayed()
                    onNodeWithTag("ledger-coin-WOM-none").performClick()
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("3 new").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithTag("ledger-import-confirm").performScrollTo().assertIsEnabled().performClick()
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("ledger-receipt").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithText("Imported 3 transactions.", substring = true).assertIsDisplayed()
                    runOnIdle {
                        assertEquals(1, changed)
                        assertTrue(
                            app
                                .snapshot()
                                .ownership.accounts
                                .any { it.label == "Ledger · Ethereum 1" },
                        )
                    }
                }
            }
        }
    }
}
