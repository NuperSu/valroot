package io.valroot.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.exchange.ExchangeKind
import io.valroot.core.futures.FuturesCash
import io.valroot.core.futures.FuturesCashKind
import io.valroot.core.futures.FuturesCoverage
import io.valroot.core.futures.FuturesCoverageState
import io.valroot.core.futures.FuturesOrder
import io.valroot.core.futures.FuturesPosition
import io.valroot.core.futures.FuturesProduct
import io.valroot.core.futures.FuturesSide
import io.valroot.core.futures.FuturesSnapshot
import io.valroot.core.futures.FuturesSource
import io.valroot.core.futures.FuturesStreams
import io.valroot.core.model.AccountId
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.OwnerId
import io.valroot.core.model.TrackingTargetId
import io.valroot.core.ownership.Account
import io.valroot.core.ownership.AccountKind
import io.valroot.core.ownership.Owner
import io.valroot.core.ownership.TargetIdentity
import io.valroot.core.ownership.TargetRole
import io.valroot.core.ownership.TrackingTarget
import io.valroot.core.storage.BundledSqliteDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The Futures view shows every figure it has, with what it misses next to it, and hides amounts on request. */
@OptIn(ExperimentalTestApi::class)
class FuturesScreenTest {
    private val now = System.currentTimeMillis()
    private val hyperliquid = FuturesScopeAccount(AccountId("hl"), "Trading wallet", ExchangeKind.HYPERLIQUID)
    private val binance = FuturesScopeAccount(AccountId("bn"), "Binance main", ExchangeKind.BINANCE)

    private val host =
        object : PlatformActions {
            override val dispatcher = Dispatchers.IO
            override val dataRevision = MutableStateFlow(0L)
            override val syncStatus = MutableStateFlow(SyncStatus())
            override val hasLock = false

            override fun saveFile(
                name: String,
                bytes: ByteArray,
                onResult: (String) -> Unit,
            ) = Unit

            override fun saveBackup(
                password: String,
                onResult: (String) -> Unit,
            ) = Unit

            override fun restoreBackup(
                selection: BackupSelection,
                password: String,
                onResult: (String) -> Unit,
            ) = Unit

            override fun verifyAccountingOrder(onResult: (String) -> Unit) = Unit

            override fun discoverWallet(
                walletId: TrackingTargetId,
                onResult: (String) -> Unit,
            ) = Unit

            override fun fetchHistoricalPrice(
                asset: io.valroot.core.model.AssetId,
                quote: io.valroot.core.model.AssetId,
                dayUtcMillis: Long,
                apiKey: String,
                onResult: (String) -> Unit,
            ) = Unit

            override fun refresh(onResult: (String) -> Unit) = Unit

            override fun recoverBitcoinHistory(onResult: (String) -> Unit) = Unit

            override fun setBackgroundRefresh(enabled: Boolean) = Unit

            override fun backgroundRefreshEnabled() = false

            override fun lock() = Unit

            override fun unlock(
                password: String,
                onResult: (UnlockResult) -> Unit,
            ) = Unit

            override fun setLockPassword(
                password: String,
                onResult: (String) -> Unit,
            ) = Unit

            override fun removeLockPassword(onResult: (String) -> Unit) = Unit
        }

    private fun d(text: String) = ExactDecimal.parse(text)

    /** A Hyperliquid account whose last read failed after positions were saved, and a Binance account known only from files. */
    private fun app(db: BundledSqliteDatabase = BundledSqliteDatabase(":memory:")): PortfolioApplication {
        val app = PortfolioApplication(db) { now }
        val position =
            FuturesPosition(
                FuturesProduct.perpDex(""),
                "BTC",
                FuturesSide.LONG,
                d("2"),
                d("100"),
                null,
                d("210"),
                d("10.25"),
                "5x cross",
                d("80.5"),
                d("42"),
                "USDC",
            )
        val order =
            FuturesOrder(
                ExchangeKind.HYPERLIQUID,
                FuturesProduct.perpDex(""),
                "ETH",
                "order:7",
                now,
                "7",
                "Buy",
                "Limit",
                "open",
                d("95"),
                d("3"),
                d("1"),
                true,
                "{}",
            )
        app.futures.saveSnapshot(
            hyperliquid.id,
            FuturesSource.API,
            FuturesSnapshot(ExchangeKind.HYPERLIQUID, now - 60_000, true, mapOf("USDC" to d("1250.5")), listOf(position), listOf(order)),
        )
        app.futures.saveSnapshotFailure(hyperliquid.id, FuturesSource.API, now, "Working orders could not be read: busy")
        app.futures.saveCoverage(
            hyperliquid.id,
            FuturesCoverage("fills", FuturesSource.API, now - 30 * 86_400_000L, now, FuturesCoverageState.RETENTION, ""),
        )
        app.futures.save(
            binance.id,
            FuturesSource.file("b1"),
            listOf(
                FuturesCash(
                    ExchangeKind.BINANCE,
                    FuturesProduct.LINEAR,
                    "",
                    "r",
                    now - 86_400_000L,
                    FuturesCashKind.REALIZED,
                    "USDT",
                    d("42"),
                    true,
                    "Realized Profit and Loss",
                    "{}",
                    "binance.statement",
                ),
                FuturesCash(
                    ExchangeKind.BINANCE,
                    FuturesProduct.LINEAR,
                    "",
                    "f",
                    now - 86_400_000L,
                    FuturesCashKind.FUNDING,
                    "USDT",
                    d("-2.25"),
                    true,
                    "Funding Fee",
                    "{}",
                    "binance.statement",
                ),
            ),
        )
        return app
    }

    private fun SemanticsNodeInteractionsProvider.texts(): String =
        onAllNodes(isRoot())
            .fetchSemanticsNodes()
            .flatMap { root -> generateSequence(listOf(root)) { level -> level.flatMap { it.children }.ifEmpty { null } }.flatten() }
            .flatMap { node -> node.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Text) { emptyList() } }
            .joinToString("\n") { it.text }

    @Test
    fun orderStatusesReadAsPlainWords() {
        assertEquals("filled", orderStatus("Filled"))
        assertEquals("partially filled, then cancelled", orderStatus("PartiallyFilledCanceled"))
        assertEquals("cancelled (reduce only)", orderStatus("reduceOnlyCanceled"))
        assertEquals("rejected (below the minimum order value)", orderStatus("minTradeNtlRejected"))
        assertEquals("open", orderStatus("open"))
        assertEquals("status not given", orderStatus(""))
    }

    @Test
    fun resultsLabelAnInferredMatchAsProvisional() {
        val app = app()
        val bybit = FuturesScopeAccount(AccountId("bybit"), "Bybit", ExchangeKind.BYBIT)
        val row =
            FuturesCash(
                ExchangeKind.BYBIT,
                FuturesProduct.LINEAR,
                "BTCUSDT",
                "trade:t1:pnl",
                now,
                FuturesCashKind.REALIZED,
                "USDT",
                d("10"),
                true,
                "Realized",
                "{}",
                "bybit.api.log",
            )
        app.futures.save(bybit.id, FuturesSource.API, listOf(row))
        app.futures.save(bybit.id, FuturesSource.file("b"), listOf(row.copy(key = "log:other:pnl", origin = "bybit.unified")))
        runDesktopComposeUiTest(width = 1000, height = 1000) {
            setContent { FuturesDialog(app, host, "Futures", listOf(bybit), null, {}) {} }
            waitUntil(timeoutMillis = 10_000) {
                onAllNodesWithText("provisional total due to overlapping reports", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            assertTrue("Net result: +10 USDT" in texts())
            assertTrue("1 possible copy counted once" in texts())
            assertTrue("Coverage details are unavailable for the saved history." in texts())
        }
    }

    @Test
    fun incompleteDataIsShownWithWhatItMisses() {
        val app = app()
        runDesktopComposeUiTest(width = 1000, height = 2400) {
            setContent { FuturesDialog(app, host, "Futures", listOf(binance, hyperliquid), null, {}) {} }
            waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("futures-position-BTC").fetchSemanticsNodes().isNotEmpty() }
            val shown = texts()
            assertTrue("The last read failed: Working orders could not be read: busy" in shown, shown)
            assertTrue("Equity: 1,250.5 USDC" in shown, shown)
            assertTrue("+10.25 USDC" in shown, shown)
            assertTrue("Binance futures cannot be read with a read-only key" in shown, shown)
            assertTrue("Saved futures history is available." in shown, shown)
            assertTrue("Net result: +39.75 USDT" in shown, shown)
            assertTrue("Fees:" !in shown, shown)
            assertTrue("History before" in shown && "import Hyperliquid futures files for that period" in shown, shown)

            onNodeWithTag("futures-tab-Orders").performClick()
            waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("futures-row-order:7").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag("futures-tab-History").performClick()
            waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("futures-row-r").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag("futures-row-r").performClick()
            waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("Sources: imported file").fetchSemanticsNodes().isNotEmpty() }
        }
    }

    @Test
    fun amountsAreHiddenEverywhereWhenAsked() {
        val app = app()
        runDesktopComposeUiTest(width = 400, height = 2400) {
            setContent {
                CompositionLocalProvider(LocalAmountsHidden provides true) {
                    FuturesDialog(app, host, "Futures", listOf(binance, hyperliquid), null, {}) {}
                }
            }
            waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("futures-position-BTC").fetchSemanticsNodes().isNotEmpty() }
            val positions = texts()
            onNodeWithTag("futures-tab-History").performClick()
            waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("futures-row-r").fetchSemanticsNodes().isNotEmpty() }
            val shown = positions + "\n" + texts()
            for (amount in listOf("1250.5", "10.25", "80.5", "39.75", "2.25")) {
                assertTrue(amount !in shown, "$amount shown while hidden:\n$shown")
            }
            assertTrue(HIDDEN_AMOUNT in shown)
            assertTrue("BTC · Long" in shown, "what is held stays visible")
        }
    }

    @Test
    fun anExchangeAccountOpensTheViewForItselfOnly() {
        val app = app()
        runDesktopComposeUiTest(width = 800, height = 2400) {
            setContent { ExchangeAccountDetails(ExchangeKind.BINANCE, app, host, binance.id, 0, onChanged = {}, label = "Binance main") }
            // The details load first and add lines above the button; click once they are in place.
            waitUntil(timeoutMillis = 10_000) {
                onAllNodesWithText("Enter this account's API key again", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            waitForIdle()
            onNodeWithTag("binance-futures").performClick()
            waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("futures-status-bn").fetchSemanticsNodes().isNotEmpty() }
            val shown = texts()
            assertTrue("Binance main futures" in shown, shown)
            assertTrue("Trading wallet" !in shown, "another account's futures stay out:\n$shown")
        }
    }

    @Test
    fun coverageNotesNameEachStreamAndThePeriodNoSourceHas() {
        val day = 86_400_000L
        val t0 = 1_767_225_600_000L
        val notes =
            coverageNotes(
                ExchangeKind.BYBIT,
                listOf(
                    FuturesCoverage(
                        "futures-executions-linear",
                        FuturesSource.API,
                        t0 + 40 * day,
                        t0 + 400 * day,
                        FuturesCoverageState.RETENTION,
                        "",
                    ),
                    FuturesCoverage(
                        "bybit.derivatives.0",
                        FuturesSource.file("b1"),
                        t0,
                        t0 + 10 * day,
                        FuturesCoverageState.COMPLETE,
                        "Bybit derivatives transaction log",
                    ),
                ),
            )
        assertTrue(
            notes[0].startsWith("Fills, linear contracts (read from Bybit): 2026-02-10 to 2027-02-05 · Bybit keeps nothing older"),
            notes[0],
        )
        assertTrue(notes[1].startsWith("Bybit derivatives transaction log (imported file): 2026-01-01 to 2026-01-11"), notes[1])
        assertTrue(notes[2] == "History from 2026-01-11 to 2026-02-10 is missing: import Bybit futures files for that period.", notes[2])

        val orders =
            coverageNotes(
                ExchangeKind.BYBIT,
                listOf(
                    FuturesCoverage(
                        FuturesStreams.BYBIT_CANCELLED_ORDERS + "inverse",
                        FuturesSource.API,
                        t0,
                        t0 + 3 * day,
                        FuturesCoverageState.GAP,
                        "not read from 2026-01-02 00:00 UTC to 2026-01-03 00:00 UTC",
                    ),
                ),
            )
        assertEquals(
            "Cancelled and rejected orders, inverse contracts (read from Bybit): 2026-01-01 to 2026-01-04 · " +
                "incomplete: not read from 2026-01-02 00:00 UTC to 2026-01-03 00:00 UTC",
            orders.single(),
        )
    }

    @Test
    fun portfolioFuturesLeaveArchivedAccountsOut() {
        val app = PortfolioApplication(BundledSqliteDatabase(":memory:")) { now }
        app.accounts.saveOwner(Owner(OwnerId("owner"), "Owner"))
        listOf(
            Account(AccountId("active"), OwnerId("owner"), "Active", AccountKind.ACCOUNT),
            Account(AccountId("archived"), OwnerId("owner"), "Archived", AccountKind.ACCOUNT, tags = setOf("valroot:archived")),
            Account(AccountId("old-group"), OwnerId("owner"), "Old group", AccountKind.GROUP, tags = setOf("valroot:archived")),
            Account(AccountId("in-old-group"), OwnerId("owner"), "In old group", AccountKind.ACCOUNT, parentId = AccountId("old-group")),
        ).forEachIndexed { i, account ->
            app.accounts.saveAccountAndTarget(
                account,
                TrackingTarget(
                    TrackingTargetId(account.id.value),
                    account.id,
                    TargetIdentity(ExchangeKind.BYBIT.network, "uid", "${1001 + i}"),
                    TargetRole.LEAF,
                    account.label,
                ),
            )
        }
        assertEquals(listOf("Active"), futuresAccounts(app.snapshot().ownership, null).map { it.label })
    }

    @Test
    fun addingRowsOfEarlierImportsTellsTheViewThatOpenedIt() {
        val db = BundledSqliteDatabase(":memory:")
        val app = app(db)
        db.execute("INSERT INTO exchange_import_batches VALUES ('b9', $now, '[]', 'bn', NULL)")
        db.execute(
            "INSERT INTO exchange_import_sources (batch, seq, file_name, file_hash, member, sheet, rows, report, parser_version, " +
                "time_offset, account, record_key, status, cells) VALUES ('b9', 0, 'statement.csv', 'h', NULL, NULL, '2', " +
                "'binance.statement', 1, 0, 'bn', NULL, 'DEFERRED', ?)",
            listOf("[\"1\",\"2026-01-04 15:00:00\",\"USD-M Futures\",\"Funding Fee\",\"USDT\",\"-1.5\",\"\"]"),
        )
        var changed = 0
        runDesktopComposeUiTest(width = 1000, height = 2400) {
            setContent { FuturesDialog(app, host, "Futures", listOf(binance), null, { changed++ }) {} }
            waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("futures-reread").fetchSemanticsNodes().isNotEmpty() }
            onNodeWithTag("futures-reread").performClick()
            waitUntil(timeoutMillis = 10_000) { changed == 1 }
            waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("futures-reread").fetchSemanticsNodes().isEmpty() }
        }
    }
}
