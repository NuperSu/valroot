package io.valroot.core.imports

import io.valroot.core.application.PortfolioApplication
import io.valroot.core.evm.EVM_FAMILY
import io.valroot.core.evm.EvmAssets
import io.valroot.core.ledger.Activity
import io.valroot.core.ledger.ActivityKind
import io.valroot.core.ledger.ActivityStatus
import io.valroot.core.ledger.Movement
import io.valroot.core.ledger.MovementRole
import io.valroot.core.market.CoingeckoCatalog
import io.valroot.core.market.MarketFeedRepository
import io.valroot.core.model.AccountId
import io.valroot.core.model.ActivityId
import io.valroot.core.model.AssetId
import io.valroot.core.model.AtomicAmount
import io.valroot.core.model.EventId
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.ExactInteger
import io.valroot.core.model.OwnerId
import io.valroot.core.model.TrackingTargetId
import io.valroot.core.ownership.Account
import io.valroot.core.ownership.AccountKind
import io.valroot.core.ownership.Owner
import io.valroot.core.ownership.TargetIdentity
import io.valroot.core.ownership.TargetRole
import io.valroot.core.ownership.TrackingTarget
import io.valroot.core.storage.BundledSqliteDatabase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Ledger Live exports read from synthetic rows; every address and hash is generated. */
class LedgerLiveTest {
    private val now = 1_800_000_000_000L
    private val ethAddress = "0x" + "a1".repeat(20)
    private val otherEth = "0x" + "b2".repeat(20)

    private fun hash(n: Int) = "0x" + n.toString(16).padStart(64, '0')

    private fun row(
        date: String,
        ticker: String,
        type: String,
        amount: String,
        fee: String = "",
        hash: String,
        account: String = "Ethereum 1",
        key: String = ethAddress,
        status: String = "Confirmed",
    ) = "$date,$status,$ticker,$type,$amount,$fee,$hash,$account,$key,USD,1.00,1.00"

    private fun export(vararg rows: String) = (listOf(LedgerLive.HEADER.joinToString(",")) + rows).joinToString("\n") + "\n"

    private fun app(db: BundledSqliteDatabase): PortfolioApplication {
        val app = PortfolioApplication(db) { now }
        app.snapshot()
        val symbols = mapOf("USDC" to listOf("usd-coin" to "USDC"), "STETH" to listOf("staked-ether" to "Lido Staked Ether"))
        MarketFeedRepository(db).saveCatalog(CoingeckoCatalog(emptyList(), emptyMap(), emptyMap(), symbols), now)
        return app
    }

    private fun leg(
        ticker: String,
        amount: String,
        role: MovementRole,
    ) = LedgerLiveLeg(ticker, ExactDecimal.parse(amount), role)

    private fun legs(vararg rows: String): List<List<LedgerLiveLeg>> {
        val family = LedgerLive.family("Ethereum 1")!!
        return LedgerLive.parse(export(*rows)).map { LedgerLive.legs(it, family).getOrThrow() }
    }

    @Test fun theExportIsRecognisedByItsHeader() {
        assertTrue(LedgerLive.detect(export()))
        assertFalse(LedgerLive.detect("date,type,asset,quantity\n"))
        assertEquals("Polygon", LedgerLive.family("Polygon 2")?.name)
        assertEquals(null, LedgerLive.family("My savings"))
        assertEquals("USDT", LedgerLive.cleanTicker("USDT_"))
    }

    @Test fun eachOperationTypeChangesTheBalanceAsTheAccountSawIt() {
        val (send, receive, tokenSend, tokenFee, stake, failed) =
            legs(
                row("2026-01-01T00:00:00.000Z", "ETH", "OUT", "1.5", "0.01", hash(1)),
                row("2026-01-02T00:00:00.000Z", "ETH", "IN", "2", "0.02", hash(2)),
                row("2026-01-03T00:00:00.000Z", "USDC", "OUT", "100", "", hash(3)),
                row("2026-01-03T00:00:00.000Z", "ETH", "FEES", "0.003", "0.003", hash(3)),
                row("2026-01-04T00:00:00.000Z", "ETH", "DELEGATE", "5.001", "0.001", hash(4)),
                row("2026-01-05T00:00:00.000Z", "ETH", "FEES", "0.002", "0.002", hash(5), status = "Failed"),
            )
        // A native send's value includes its fee; a receipt's fee is the sender's.
        assertEquals(listOf(leg("ETH", "-1.49", MovementRole.TRANSFER), leg("ETH", "-0.01", MovementRole.FEE)), send)
        assertEquals(listOf(leg("ETH", "2", MovementRole.TRANSFER)), receive)
        assertEquals(listOf(leg("USDC", "-100", MovementRole.TRANSFER)), tokenSend)
        assertEquals(listOf(leg("ETH", "-0.003", MovementRole.FEE)), tokenFee)
        // Staking keeps the principal in the account; only the fee is spent. A failed operation spends its fee.
        assertEquals(listOf(leg("ETH", "-0.001", MovementRole.FEE)), stake)
        assertEquals(listOf(leg("ETH", "-0.002", MovementRole.FEE)), failed)
        val swap =
            legs(
                row("2026-01-06T00:00:00.000Z", "ETH", "OUT", "1.001", "0.001", hash(6)),
                row("2026-01-06T00:00:00.000Z", "stETH", "IN", "0.999", "", hash(6)),
            ).flatten()
        assertEquals(ActivityKind.TRADE, LedgerLive.kind(swap))
        val unknown = LedgerLive.parse(export(row("2026-01-07T00:00:00.000Z", "ETH", "BURN", "1", "", hash(7))))
        assertTrue(LedgerLive.legs(unknown.single(), LedgerLive.family("Ethereum 1")!!).isFailure)
    }

    @Test fun stakingWithNoFeeKeepsItsPrincipal() {
        listOf("", "0").forEach { fee ->
            LedgerLive.FEE_ONLY.forEach { type ->
                val operation = row("2026-01-04T00:00:00.000Z", "ETH", type, "10", fee, hash(4))
                assertTrue(legs(operation).single().isEmpty(), "$type with fee '$fee' must keep its principal")
            }
        }
    }

    private operator fun <T> List<T>.component6() = this[5]

    @Test fun anExportImportsIntoItsOwnAccountOnceAndCanBeUndone() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = app(db)
            val text =
                export(
                    row("2026-01-01T00:00:00.000Z", "ETH", "IN", "2", "", hash(1)),
                    row("2026-01-02T00:00:00.000Z", "USDC", "OUT", "100", "", hash(2)),
                    row("2026-01-02T00:00:00.000Z", "ETH", "FEES", "0.003", "0.003", hash(2)),
                    row("2026-01-02T00:00:00.000Z", "USDC", "IN", "100", "", hash(1)),
                    row("2026-01-03T00:00:00.000Z", "ETH", "OUT", "0", "", hash(3)),
                    row("2026-01-04T00:00:00.000Z", "ADA", "IN", "50", "0.17", "c".repeat(64), "Cardano 1", "ab".repeat(48)),
                )
            val preview = app.ledgerLive.preview("ledger.csv", text)
            assertEquals(listOf("Cardano 1", "Ethereum 1"), preview.accounts.map { it.name })
            val eth = preview.accounts.single { it.name == "Ethereum 1" }
            assertEquals(2, eth.count(LedgerLiveStatus.NEW))
            assertEquals(1, eth.count(LedgerLiveStatus.NO_CHANGE))
            assertEquals(null, eth.target)
            val receipt = app.ledgerLive.commit(preview)
            assertEquals(3, receipt.imported)
            val created =
                app
                    .snapshot()
                    .ownership.accounts
                    .single { it.label == "Ledger · Ethereum 1" }
            val balances =
                app
                    .snapshot()
                    .balances.quantities
                    .filterKeys { it.account == created.id }
                    .mapKeys { it.key.asset }
            assertEquals(ExactInteger.parse("1997000000000000000"), balances[EvmAssets.native(1)])
            assertEquals(ExactInteger.parse("0"), balances[AssetId("coin:usd-coin")])
            assertTrue(
                app
                    .snapshot()
                    .ownership.accounts
                    .any { it.label == "Ledger · Cardano 1" },
            )

            // The same file again changes nothing, and later imports reuse the account.
            val again = app.ledgerLive.preview("ledger.csv", text)
            assertEquals(0, again.importable)
            assertEquals(created.id, again.accounts.single { it.name == "Ethereum 1" }.target)

            assertEquals(3, app.csv.reverse(receipt.id))
            val restored = app.ledgerLive.preview("ledger.csv", text)
            assertEquals(3, restored.accounts.sumOf { it.count(LedgerLiveStatus.RESTORE) })
            app.ledgerLive.commit(restored)
            assertEquals(
                1,
                app
                    .snapshot()
                    .ownership.accounts
                    .count { it.label == "Ledger · Ethereum 1" },
            )
        }
    }

    @Test fun aTrackedAddressGetsOnlyTheTransactionsItsSyncDoesNotHave() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = app(db)
            val account = AccountId("wallet")
            app.accounts.saveOwner(Owner(OwnerId("o"), "Owner"))
            app.accounts.saveAccountAndTarget(
                Account(account, OwnerId("o"), "Wallet", AccountKind.WALLET),
                TrackingTarget(
                    TrackingTargetId("evm"),
                    account,
                    TargetIdentity(EVM_FAMILY, "address", ethAddress),
                    TargetRole.LEAF,
                    "Wallet",
                ),
            )
            // The live sync's activity for hash 1 (its ID carries the chain, hash and address).
            app.transactions.saveManualActivity(
                Activity(
                    ActivityId("eip155:1:${hash(1)}:$ethAddress"),
                    1_000,
                    "synced",
                    ActivityKind.DEPOSIT,
                    ActivityStatus.CONFIRMED,
                    listOf(
                        Movement(
                            EventId("synced"),
                            account,
                            AtomicAmount(EvmAssets.native(1), ExactInteger.parse("2000000000000000000")),
                            MovementRole.TRANSFER,
                        ),
                    ),
                    emptySet(),
                    null,
                    manual = true,
                ),
            )
            val preview =
                app.ledgerLive.preview(
                    "ledger.csv",
                    export(
                        row("2026-01-01T00:00:00.000Z", "ETH", "IN", "2", "", hash(1)),
                        row("2026-01-02T00:00:00.000Z", "ETH", "IN", "1", "", hash(2)),
                    ),
                )
            val eth = preview.accounts.single()
            assertEquals(account, eth.target)
            assertTrue(eth.synced)
            assertEquals(1, eth.count(LedgerLiveStatus.ALREADY_SYNCED))
            assertEquals(1, eth.count(LedgerLiveStatus.NEW))
            app.ledgerLive.commit(preview)
            assertEquals(
                ExactInteger.parse("3000000000000000000"),
                app
                    .snapshot()
                    .balances.quantities
                    .filterKeys { it.account == account && it.asset == EvmAssets.native(1) }
                    .values
                    .single(),
            )
        }
    }

    @Test fun aTransactionSyncedAfterPreviewIsSkippedAtCommit() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = app(db)
            val account = AccountId("wallet")
            app.accounts.saveOwner(Owner(OwnerId("o"), "Owner"))
            app.accounts.saveAccountAndTarget(
                Account(account, OwnerId("o"), "Wallet", AccountKind.WALLET),
                TrackingTarget(
                    TrackingTargetId("evm"),
                    account,
                    TargetIdentity(EVM_FAMILY, "address", ethAddress),
                    TargetRole.LEAF,
                    "Wallet",
                ),
            )
            val preview =
                app.ledgerLive.preview(
                    "ledger.csv",
                    export(row("2026-01-01T00:00:00.000Z", "ETH", "IN", "2", "", hash(1))),
                )
            assertEquals(1, preview.importable)
            app.transactions.saveManualActivity(
                Activity(
                    ActivityId("eip155:1:${hash(1)}:$ethAddress"),
                    1_000,
                    "synced",
                    ActivityKind.DEPOSIT,
                    ActivityStatus.CONFIRMED,
                    listOf(
                        Movement(
                            EventId("synced"),
                            account,
                            AtomicAmount(EvmAssets.native(1), ExactInteger.parse("2000000000000000000")),
                            MovementRole.TRANSFER,
                        ),
                    ),
                    emptySet(),
                    null,
                    manual = true,
                ),
            )
            val receipt = app.ledgerLive.commit(preview)
            assertEquals(0, receipt.imported)
            assertEquals(1, receipt.alreadyImported)
            assertEquals(
                ExactInteger.parse("2000000000000000000"),
                app
                    .snapshot()
                    .balances.quantities
                    .filterKeys { it.account == account && it.asset == EvmAssets.native(1) }
                    .values
                    .single(),
            )
            assertEquals(0, app.csv.reverse(receipt.id))
        }
    }

    @Test fun aTransferBetweenTwoLedgerAccountsIsLinkedByItsHash() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = app(db)
            app.ledgerLive.commit(
                app.ledgerLive.preview(
                    "ledger.csv",
                    export(
                        row("2026-01-01T00:00:00.000Z", "ETH", "OUT", "1.001", "0.001", hash(9)),
                        row("2026-01-01T00:00:00.000Z", "ETH", "IN", "1", "0.001", hash(9), "Ethereum 2", otherEth),
                    ),
                ),
            )
            val link = app.accounting.transferLinks().single()
            val accounts =
                app
                    .snapshot()
                    .ownership.accounts
                    .associate { it.label to it.id }
            val ids =
                app
                    .snapshot()
                    .activities
                    .map { it.activity }
                    .associate { it.id to it.movements.first().accountId }
            assertEquals(accounts.getValue("Ledger · Ethereum 1"), ids[link.outgoingActivity])
            assertEquals(accounts.getValue("Ledger · Ethereum 2"), ids[link.incomingActivity])
        }
    }

    @Test fun anAccountWhoseHistoryFallsBelowZeroIsFlagged() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = app(db)
            val preview =
                app.ledgerLive.preview(
                    "ledger.csv",
                    export(
                        row("2026-01-01T00:00:00.000Z", "ETH", "IN", "1", "", hash(1)),
                        row("2026-01-02T00:00:00.000Z", "ETH", "OUT", "1.5", "0.001", hash(2)),
                    ),
                )
            assertEquals(listOf("ETH"), preview.accounts.single().fallsBelowZero)
        }
    }
}
