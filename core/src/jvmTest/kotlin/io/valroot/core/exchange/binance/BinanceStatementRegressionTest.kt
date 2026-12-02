package io.valroot.core.exchange.binance

import io.valroot.core.application.ActivityFilter
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.exchange.ExchangeKind
import io.valroot.core.exchange.ExchangeRow
import io.valroot.core.exchange.ImportOutcome
import io.valroot.core.exchange.ImportedEvents
import io.valroot.core.exchange.imports.AccountChoice
import io.valroot.core.exchange.imports.EvidenceRole
import io.valroot.core.exchange.imports.ExportCsv
import io.valroot.core.exchange.imports.ImportBudget
import io.valroot.core.exchange.imports.ImportChoices
import io.valroot.core.exchange.imports.ImportStatus
import io.valroot.core.exchange.imports.ImportTable
import io.valroot.core.exchange.imports.ImportedRecord
import io.valroot.core.exchange.imports.ProductFamily
import io.valroot.core.exchange.imports.RecordKind
import io.valroot.core.exchange.imports.RecordLeg
import io.valroot.core.exchange.imports.RecordSource
import io.valroot.core.exchange.imports.RecordStatus
import io.valroot.core.ledger.ActivityKind
import io.valroot.core.ledger.ActivityStatus
import io.valroot.core.ledger.MovementRole
import io.valroot.core.model.AccountId
import io.valroot.core.model.AssetId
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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BinanceStatementRegressionTest {
    private val at = 1_767_254_400_000L
    private val assets = mapOf("BTC" to AssetId("coin:bitcoin"), "USDT" to AssetId("coin:tether"))

    private fun decode(vararg rows: ExchangeRow) =
        BinanceDecoder.decode(AccountId("binance"), "123456", rows.toList(), assets, mapOf("BTCUSDT" to ("BTC" to "USDT")), null)

    private fun imported(
        key: String,
        time: Long,
        kind: RecordKind,
        legs: List<RecordLeg>,
        operation: String? = null,
        wallet: String = "Spot",
        family: ProductFamily = ProductFamily.SPOT,
        role: EvidenceRole = EvidenceRole.PRIMARY,
    ): ExchangeRow {
        val record =
            ImportedRecord(
                exchange = ExchangeKind.BINANCE,
                report = "binance.statement",
                family = family,
                role = role,
                kind = kind,
                status = RecordStatus.COMPLETED,
                atMillis = time,
                legs = legs,
                uid = "123456",
                wallet = wallet,
                details = mapOf("statement" to "1") + (operation?.let { mapOf("operation" to it) } ?: emptyMap()),
                source = RecordSource("statement.csv", "hash", null, null, 2),
                cells = emptyList(),
            )
        return ExchangeRow(ImportedEvents.STREAM, key, time, ImportedEvents.payload(record), "file:$key")
    }

    private fun leg(
        coin: String,
        amount: String,
        role: MovementRole,
    ) = RecordLeg(coin, ExactDecimal.parse(amount), role)

    private fun trade(
        id: Int,
        time: Long,
    ) = ExchangeRow(
        BinanceDecoder.TRADES,
        "BTCUSDT:$id",
        time,
        """{"symbol":"BTCUSDT","id":$id,"orderId":$id,"qty":"0.1","quoteQty":"1000",
            "commission":"0","commissionAsset":"BTC","isBuyer":true,"time":$time}""",
        "api:trade:$id",
    )

    private fun statementTrade(
        key: String,
        time: Long,
    ) = imported(
        key,
        time,
        RecordKind.TRADE,
        listOf(leg("BTC", "0.1", MovementRole.TRADE_LEG), leg("USDT", "-1000", MovementRole.TRADE_LEG)),
    )

    @Test
    fun equalAdjacentFillsAreClaimedOnceByTheirDelayedStatementGroups() {
        val decoded =
            decode(
                trade(1, at),
                trade(2, at + 1_000),
                statementTrade("first", at + 1_000),
                statementTrade("second", at + 2_000),
            )
        assertEquals(2, decoded.activities.count { it.kind == ActivityKind.TRADE })
        assertTrue(decoded.imports.values.all { it is ImportOutcome.Same }, decoded.imports.toString())
        assertEquals(
            2,
            decoded.imports.values
                .filterIsInstance<ImportOutcome.Same>()
                .map { it.activity }
                .distinct()
                .size,
        )
    }

    private fun earn(
        key: String,
        time: Long,
        amount: String,
        wallet: String = "Spot",
    ) = imported(
        key,
        time,
        RecordKind.INTERNAL_TRANSFER,
        listOf(leg("USDT", amount, MovementRole.TRANSFER)),
        if (amount.startsWith("-")) "Simple Earn Flexible Subscription" else "Simple Earn Flexible Redemption",
        wallet,
    )

    private fun reward(
        key: String = "reward",
        time: Long = at + 1_000,
        amount: String = "1",
    ) = ExchangeRow(
        BinanceDecoder.FLEXIBLE_REWARDS,
        key,
        time,
        """{"asset":"USDT","rewards":"$amount","time":$time,"type":"REALTIME","projectId":"USDT001"}""",
        "api:$key",
    )

    @Test
    fun redemptionIncomeAndApiRewardAreOneRewardRegardlessOfRowOrder() {
        val subscription = earn("subscription", at, "-100")
        val redemption = earn("redemption", at + 1_000, "101")
        listOf(listOf(subscription, redemption, reward()), listOf(reward(), redemption, subscription)).forEach { rows ->
            val rewards = decode(*rows.toTypedArray()).activities.filter { it.kind == ActivityKind.REWARD }
            assertEquals(1, rewards.size)
            assertEquals(
                "1000000000000000000000000000000",
                rewards
                    .single()
                    .movements
                    .single()
                    .amount.atomicUnits
                    .toString(),
            )
            assertTrue(rewards.single().sources.size >= 2)
        }
    }

    @Test
    fun unsupportedWalletEarnRedemptionDoesNotBecomeSpotIncome() {
        val row =
            imported(
                "futures-redemption",
                at,
                RecordKind.DERIVATIVE,
                listOf(leg("USDT", "101", MovementRole.TRANSFER)),
                "Simple Earn Flexible Redemption",
                "USD-M Futures",
                ProductFamily.FUTURES,
                EvidenceRole.DEFERRED,
            )
        assertTrue(decode(row).activities.none { it.kind == ActivityKind.REWARD })
    }

    @Test
    fun redemptionWithoutObservedPrincipalDoesNotTreatTheWholeReturnAsIncome() {
        val decoded = decode(earn("redemption", at, "101"))
        assertTrue(decoded.activities.none { it.kind == ActivityKind.REWARD })
        assertTrue(decoded.failures.isNotEmpty(), "Incomplete Earn history must retain its uncertainty")
    }

    @Test
    fun redemptionDoesNotAddIncomeWhenTheApiRecordsSeparateCredits() {
        val decoded =
            decode(
                earn("subscription", at, "-100"),
                reward("first", at + 1_000, "0.4"),
                reward("second", at + 3_000, "0.6"),
                earn("redemption", at + 4_000, "101"),
            )
        assertEquals(2, decoded.activities.count { it.kind == ActivityKind.REWARD })
        assertEquals(ImportOutcome.Conflict, decoded.imports["redemption"])
    }

    @Test
    fun aRewardFromBeforeTheSubscriptionDoesNotSettleRedemptionIncome() {
        val decoded =
            decode(
                reward(time = at - 1_000),
                earn("subscription", at, "-100"),
                earn("redemption", at + 1_000, "101"),
            )
        assertEquals(2, decoded.activities.count { it.kind == ActivityKind.REWARD })
        assertTrue(decoded.imports["redemption"] is ImportOutcome.New)
    }

    @Test
    fun legacyDerivedIncomeIsRebuiltFromItsOriginalStatementCells() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { at + 10_000 }
            app.snapshot()
            val account = AccountId("binance")
            app.accounts.saveOwner(Owner(OwnerId("owner"), "Owner"))
            app.accounts.saveAccountAndTarget(
                Account(account, OwnerId("owner"), "Binance", AccountKind.ACCOUNT),
                TrackingTarget(
                    TrackingTargetId("binance"),
                    account,
                    TargetIdentity(ExchangeKind.BINANCE.network, "uid", "123456"),
                    TargetRole.LEAF,
                    "Binance",
                ),
            )
            val table =
                ImportTable(
                    "Binance-Transaction-History(UTC+4).csv",
                    "statement-hash",
                    null,
                    null,
                    ExportCsv.read(
                        "User ID,Time,Account,Operation,Coin,Change,Remark\n" +
                            "123456,2026-01-01 12:00:00,Spot,Simple Earn Flexible Subscription,USDT,-100,\n" +
                            "123456,2026-01-01 12:00:01,Spot,Simple Earn Flexible Redemption,USDT,101,\n",
                        ImportBudget(),
                    ),
                )
            val choices = ImportChoices(accounts = mapOf("binance:?" to AccountChoice.Existing(account)))
            val original = app.exchangeImports.commit(app.exchangeImports.preview(listOf(table), choices))
            val redemption =
                app.exchanges.savedRows(account).single {
                    it.stream == ImportedEvents.STREAM &&
                        ImportedEvents.parse(it.payload).details["operation"] == "Simple Earn Flexible Redemption"
                }
            val old = Json.parseToJsonElement(redemption.payload).jsonObject
            val legacy =
                JsonObject(
                    old +
                        mapOf(
                            "kind" to JsonPrimitive("REWARD"),
                            "legs" to
                                JsonArray(listOf(JsonArray(listOf(JsonPrimitive("USDT"), JsonPrimitive("1"), JsonPrimitive("REWARD"))))),
                            "details" to JsonObject(old.getValue("details").jsonObject + ("earnIncome" to JsonPrimitive("1"))),
                        ),
                )
            db.execute(
                "UPDATE exchange_rows SET payload=? WHERE account=? AND stream=? AND key=?",
                listOf(legacy.toString(), account.value, ImportedEvents.STREAM, redemption.key),
            )
            db.execute(
                "DELETE FROM exchange_rows WHERE account=? AND stream=? AND key<>?",
                listOf(account.value, ImportedEvents.STREAM, redemption.key),
            )
            db.execute("DELETE FROM exchange_import_events WHERE account=? AND record_key<>?", listOf(account.value, redemption.key))
            val reopened = PortfolioApplication(db) { at + 10_000 }

            fun rewards() =
                reopened
                    .snapshot(ActivityFilter(account = account, status = ActivityStatus.CONFIRMED))
                    .activities
                    .map { it.activity }
                    .filter { it.kind == ActivityKind.REWARD }
            assertEquals(
                listOf("1000000000000000000000000000000"),
                rewards().flatMap { it.movements }.map { it.amount.atomicUnits.toString() },
            )
            val repeated = reopened.exchangeImports.preview(listOf(table), choices)
            assertTrue(repeated.canCommit, repeated.blockers.toString())
            assertEquals(2, repeated.counts[ImportStatus.ALREADY_IMPORTED])
            val copy = reopened.exchangeImports.commit(repeated)
            assertEquals(1, rewards().size)
            reopened.exchangeImports.undo(original.id)
            assertEquals(1, rewards().size)
            reopened.exchangeImports.undo(copy.id)
            assertTrue(rewards().isEmpty())
        }
    }
}
