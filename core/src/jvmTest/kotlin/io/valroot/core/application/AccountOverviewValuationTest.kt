package io.valroot.core.application

import io.valroot.core.ledger.Activity
import io.valroot.core.ledger.ActivityKind
import io.valroot.core.ledger.ActivityStatus
import io.valroot.core.ledger.Movement
import io.valroot.core.ledger.MovementRole
import io.valroot.core.market.AssetDefinition
import io.valroot.core.market.AssetIdentity
import io.valroot.core.market.AssetKind
import io.valroot.core.market.AssetMetadata
import io.valroot.core.market.MarketRepository
import io.valroot.core.market.PriceObservation
import io.valroot.core.market.PriceStatus
import io.valroot.core.model.AccountId
import io.valroot.core.model.ActivityId
import io.valroot.core.model.AssetId
import io.valroot.core.model.AtomicAmount
import io.valroot.core.model.EventId
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.ExactInteger
import io.valroot.core.model.OwnerId
import io.valroot.core.model.PortfolioId
import io.valroot.core.model.Price
import io.valroot.core.ownership.Account
import io.valroot.core.ownership.AccountKind
import io.valroot.core.ownership.Owner
import io.valroot.core.ownership.Portfolio
import io.valroot.core.storage.BundledSqliteDatabase
import io.valroot.core.storage.SqliteDatabase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AccountOverviewValuationTest {
    @Test
    fun sharedPriceAndMetadataAreReadOnceWithoutMixingAccountHoldings() {
        BundledSqliteDatabase(":memory:").use { raw ->
            val db = ValuationQueries(raw)
            val app = PortfolioApplication(db) { 1_000L }
            val market = MarketRepository(db)
            val usd = AssetId("USD")
            val eur = AssetId("EUR")
            val token = AssetId("shared-coin")
            val missing = AssetId("unpriced-coin")
            val hidden = AssetId("unlisted:mexc:X")
            val empty = AccountId("empty")
            val ids = (0 until 16).map { AccountId("account-${it.toString().padStart(2, '0')}") }
            val eurPortfolio = PortfolioId("eur")
            val owner = OwnerId("owner")
            val metadata = AssetMetadata("TOKEN", "Shared token", 8, 0)
            val usdPrice = ExactDecimal.parse("123.456789012345678901")
            val eurPrice = ExactDecimal.parse("99.000000000000000003")

            app.assets.ensureDefaults()
            app.accounts.saveOwner(Owner(owner, "Owner"))
            app.accounts.saveAccount(Account(empty, owner, "Empty", AccountKind.ACCOUNT))
            ids.asReversed().forEach { app.accounts.saveAccount(Account(it, owner, it.value, AccountKind.ACCOUNT)) }
            app.accounts.savePortfolio(Portfolio(eurPortfolio, "EUR portfolio", "EUR", accountIds = setOf(ids.first())))
            app.assets.register(AssetDefinition(token, AssetIdentity(AssetKind.CUSTOM, null, token.value)), metadata)
            market.putMetadata(token, metadata.copy(symbol = "FUTURE", decimals = 4, effectiveAtMillis = 1_001L))
            listOf(missing, hidden).forEach { asset ->
                app.assets.register(AssetDefinition(asset, AssetIdentity(AssetKind.CUSTOM, null, asset.value)), metadata)
            }
            app.prices.recordManual(PriceObservation("token-usd", Price(token, usd, usdPrice), null, 900, 900, true))
            app.prices.recordManual(PriceObservation("token-eur", Price(token, eur, eurPrice), null, 900, 900, true))
            // More than 64 bits of atomic units, one extra unit per account.
            val units = ExactInteger.parse("100000000000000000001")
            ids.forEachIndexed { i, id ->
                fun movement(
                    asset: AssetId,
                    amount: ExactInteger,
                ) = Movement(EventId("${id.value}:${asset.value}"), id, AtomicAmount(asset, amount), MovementRole.TRANSFER)
                app.transactions.saveManualActivity(
                    Activity(
                        ActivityId(id.value),
                        10,
                        id.value,
                        ActivityKind.DEPOSIT,
                        ActivityStatus.CONFIRMED,
                        listOf(
                            movement(missing, ExactInteger.parse("2")),
                            movement(token, units + ExactInteger.parse(i.toString())),
                            movement(usd, ExactInteger.parse("150")),
                            movement(hidden, ExactInteger.parse("5")),
                        ),
                        emptySet(),
                        null,
                        manual = true,
                    ),
                )
            }

            db.reads.clear()
            val rows = app.analytics.accountOverview()
            assertEquals(ids + empty, rows.map { it.account.id })
            assertTrue(rows.last().holdings.isEmpty())
            rows.dropLast(1).forEachIndexed { i, row ->
                assertEquals(listOf(usd, token, missing), row.holdings.map { it.asset })
                val (dollars, valued, unpriced) = row.holdings
                assertEquals(ExactDecimal.parse("1.50"), dollars.value)
                assertEquals(PriceStatus.FRESH, dollars.priceStatus)
                assertNull(dollars.price)
                val atomic = units + ExactInteger.parse(i.toString())
                assertEquals(atomic, valued.amount.atomicUnits)
                assertEquals(metadata, valued.metadata)
                assertEquals(ExactDecimal(atomic, 8) * usdPrice, valued.value)
                assertEquals(PriceStatus.FRESH, valued.priceStatus)
                assertEquals(PriceStatus.MISSING, unpriced.priceStatus)
                assertNull(unpriced.value)
                assertEquals(if (i == 0) listOf("EUR portfolio") else emptyList(), row.portfolios)
            }
            assertEquals(listOf("metadata", "presence", "manual:shared-coin:USD"), db.reads)

            // A later USD quote does not replace a directly saved EUR quote. A USD cash balance has no EUR
            // value until an actual historical FX quote is saved, and account batches still share reads.
            val newer = ExactDecimal.parse("124.000000000000000019")
            app.prices.recordManual(PriceObservation("token-usd-new", Price(token, usd, newer), null, 950, 950, true))
            db.reads.clear()
            val selected = app.analytics.accountOverview(eurPortfolio)
            assertEquals(ids + empty, selected.map { it.account.id })
            assertTrue(selected.last().holdings.isEmpty())
            selected.dropLast(1).forEachIndexed { i, row ->
                val (dollars, valued, unpriced) = row.holdings
                assertEquals(listOf(usd, token, missing), row.holdings.map { it.asset })
                assertNull(dollars.value)
                assertEquals(PriceStatus.MISSING, dollars.priceStatus)
                assertEquals(ExactDecimal(units + ExactInteger.parse(i.toString()), 8) * eurPrice, valued.value)
                assertEquals(eur, valued.price?.price?.quoteAssetId)
                assertEquals("token-eur", valued.price?.id)
                assertEquals(if (i == 0) listOf("EUR portfolio") else emptyList(), row.portfolios)
                assertNull(unpriced.value)
            }
            assertEquals(1, db.reads.count { it == "metadata" })
            assertTrue(db.reads.count { it == "presence" } in 1..2)
            assertEquals(1, db.reads.count { it == "manual:shared-coin:EUR" })
            assertTrue(db.reads.none { it == "manual:shared-coin:USD" })
            assertTrue(db.reads.count { it == "manual:USD:EUR" } <= 1, db.reads.toString())
            assertTrue(db.reads.count { it == "manual:EUR:USD" } <= 1, db.reads.toString())
            app.prices.recordManual(
                PriceObservation("dollars-per-euro-reference", Price(eur, usd, ExactDecimal.parse("1.25")), null, 950, 950, true),
            )
            db.reads.clear()
            val afterFx = app.analytics.accountOverview(eurPortfolio)
            afterFx.dropLast(1).forEach { row ->
                val valuation = row.holdings.first { it.asset == usd }
                assertEquals(0, valuation.value?.compareTo(ExactDecimal.parse("1.20")))
                assertEquals(PriceStatus.FRESH, valuation.priceStatus)
            }
            assertEquals(1, db.reads.count { it == "manual:EUR:USD" }, db.reads.toString())
        }
    }

    private class ValuationQueries(
        private val delegate: SqliteDatabase,
    ) : SqliteDatabase by delegate {
        val reads = mutableListOf<String>()

        override fun query(
            sql: String,
            arguments: List<String?>,
        ): List<List<String?>> {
            when {
                sql.startsWith("SELECT asset_id, symbol, name, decimals, effective_at FROM market_metadata WHERE asset_id IN") ->
                    reads += "metadata"
                sql.startsWith("SELECT a.id FROM market_assets a WHERE a.id IN") -> reads += "presence"
                sql.startsWith("SELECT p.id, p.value, p.provider, p.valid_at, p.observed_at, p.manual FROM market_prices p") ->
                    reads += "manual:${arguments[0]}:${arguments[1]}"
            }
            return delegate.query(sql, arguments)
        }
    }
}
