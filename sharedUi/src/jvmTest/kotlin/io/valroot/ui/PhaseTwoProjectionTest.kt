package io.valroot.ui

import io.valroot.core.accounting.AccountingReport
import io.valroot.core.accounting.DisposalReport
import io.valroot.core.accounting.Lot
import io.valroot.core.accounting.LotValuation
import io.valroot.core.application.AccountingView
import io.valroot.core.application.AssetValuation
import io.valroot.core.application.HistoryPoint
import io.valroot.core.market.PriceStatus
import io.valroot.core.model.AccountId
import io.valroot.core.model.ActivityId
import io.valroot.core.model.AssetId
import io.valroot.core.model.AtomicAmount
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.ExactInteger
import io.valroot.core.model.OwnerId
import io.valroot.core.model.Rational
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PhaseTwoProjectionTest {
    private val asset = AssetId("BTC")
    private val account = AccountId("wallet")

    private fun valuation(
        value: String?,
        status: PriceStatus = PriceStatus.FRESH,
    ) = AssetValuation(
        asset,
        AtomicAmount(asset, ExactInteger.parse("1")),
        null,
        status,
        value?.let(ExactDecimal::parse),
        null,
    )

    @Test
    fun usdDisplayIsBoundedToCentsWithoutChangingTinyPrices() {
        val original = ExactDecimal.parse("1234.56789123456789")
        assertEquals("$1,234.57", quotePrice(original, AssetId("USD")))
        assertEquals("1234.56789123456789", original.toString())
        assertEquals("<$0.01", quotePrice(ExactDecimal.parse("0.000000001"), AssetId("USD")))
        assertEquals("$0.00", quotePrice(ExactDecimal.parse("0"), AssetId("USD")))
    }

    @Test
    fun contributionsUseExactNativeDifferencesAndExcludeTransfers() {
        val before =
            io.valroot.core.application.AnalyticsSnapshot(
                0,
                AssetId("USD"),
                emptyList(),
                emptyList(),
                listOf(
                    io.valroot.core.application.CategoryAnalytics(
                        io.valroot.core.ledger.ActivityKind.DEPOSIT,
                        asset,
                        ExactInteger.parse("100"),
                        ExactInteger.ZERO,
                        1,
                    ),
                ),
                io.valroot.core.holdings.BalanceCoverage.UNKNOWN,
            )
        val after =
            before.copy(
                atMillis = 1000,
                categories =
                    listOf(
                        before.categories.single().copy(incoming = ExactInteger.parse("150")),
                        io.valroot.core.application.CategoryAnalytics(
                            io.valroot.core.ledger.ActivityKind.TRANSFER,
                            asset,
                            ExactInteger.parse("999"),
                            ExactInteger.ZERO,
                            1,
                        ),
                    ),
            )
        val btc =
            io.valroot.core.market
                .AssetMetadata("BTC", "Bitcoin", 8, 0)
        val summary = portfolioMovementSummary(before, after) { if (it == asset) btc else null }
        assertEquals("Deposits · +0.0000005 BTC", summary)
        val nft = AssetId("eip155:10/nft:0x0028:1")
        val unknown = AssetId("eip155:56/erc20:0x16b3")

        fun deposit(id: AssetId) =
            io.valroot.core.application.CategoryAnalytics(
                io.valroot.core.ledger.ActivityKind.DEPOSIT,
                id,
                ExactInteger.parse("20801324000000000000000000000000"),
                ExactInteger.ZERO,
                1,
            )
        val mixed = after.copy(categories = after.categories + deposit(nft) + deposit(unknown))
        assertEquals(
            "Deposits · +0.0000005 BTC, 1 NFT, 1 other token",
            portfolioMovementSummary(before, mixed) {
                if (it ==
                    asset
                ) {
                    btc
                } else {
                    null
                }
            },
        )
        assertEquals("No deposits or payments in this period.", portfolioMovementSummary(before, before) { btc })
    }

    @Test
    fun pooledHyperCorePerpActivitiesAreNamed() {
        fun activity(key: String) =
            io.valroot.core.ledger.Activity(
                ActivityId("hyperliquid:0xabc:$key"),
                0,
                "0",
                io.valroot.core.ledger.ActivityKind.OTHER,
                io.valroot.core.ledger.ActivityStatus.CONFIRMED,
                listOf(
                    io.valroot.core.ledger.Movement(
                        io.valroot.core.model
                            .EventId("e"),
                        account,
                        AtomicAmount(asset, ExactInteger.parse("1")),
                        io.valroot.core.ledger.MovementRole.TRANSFER,
                    ),
                ),
                setOf(
                    io.valroot.core.model
                        .SourceRecordId("s"),
                ),
                "1",
            )
        assertEquals("Perp funding", activityName(activity("pooled:perp-funding:2026-11-29")))
        assertEquals("Perp result", activityName(activity("pooled:perp-fills:BTC:1:A")))
        assertEquals(null, activityName(activity("ledger:1")))
    }

    @Test
    fun savedStatusTimesReadAsLocalDates() {
        val at = 1_800_000_000_000L
        val text = readableTimes("Last refresh succeeded at ${kotlin.time.Instant.fromEpochMilliseconds(at)}")
        assertEquals("Last refresh succeeded at ${dateTime(at)}", text)
        assertTrue(!text.contains('T') || !text.contains('Z'), text)
        assertEquals("CoinGecko", providerName(io.valroot.core.market.CoingeckoPrices.PROVIDER_ID))
    }

    @Test
    fun scamTokenNamesAreRecognised() {
        assertTrue(looksLikeSpam("OPEN LIDOV5.COM FOR YOUR AIRDROP"))
        assertTrue(looksLikeSpam("\uA4D1\uA4F2 claim at site"))
        assertTrue(looksLikeSpam("Visit usdc-gift.io"))
        assertTrue(!looksLikeSpam("USD Coin"))
        assertTrue(!looksLikeSpam("Wrapped Ether"))
    }

    @Test
    fun hiddenAssetsHaveMetadataIndependentCompactIdentifiers() {
        val token = AssetId("eip155:56/erc20:0x0123456789abcdef0123456789abcdef01234567")
        val nft = AssetId("eip155:10/nft:0x0123456789abcdef0123456789abcdef01234567:987654")
        assertEquals("Contract …01234567", safeAssetIdentifier(token))
        assertEquals("Contract …01234567 · token #987654", safeAssetIdentifier(nft))
        assertEquals(null, safeAssetIdentifier(AssetId("BTC")))
    }

    @Test
    fun aMarketCoinIsHeldThroughItsLinkedAssets() {
        val market = AssetId("coingecko:ethereum")
        val base = AssetId("eip155:8453/native")
        val mainnet = AssetId("eip155:1/native")

        fun held(id: AssetId) = AssetValuation(id, AtomicAmount(id, ExactInteger.parse("1")), null, PriceStatus.FRESH, null, null)
        val valuations = listOf(held(base), held(mainnet), held(asset))
        assertEquals(listOf(base, mainnet), coinHoldings(valuations, market, setOf(base, mainnet)).map { it.asset })
        assertEquals(listOf(asset), coinHoldings(valuations, asset, emptySet()).map { it.asset })
        assertEquals(emptyList(), coinHoldings(valuations, market, emptySet()))
    }

    @Test
    fun everydayQuantitiesAreGroupedAndShortened() {
        assertEquals("20,801.32", quantity(ExactInteger.parse("20801324000"), 6))
        assertEquals("1,287.57", quantity(ExactInteger.parse("1287568581952836602739"), 18))
        assertEquals("2.4991", quantity(ExactInteger.parse("2499059809745801615"), 18))
        assertEquals("0.00842173", quantity(ExactInteger.parse("8421728295594743688"), 21))
        assertEquals("0.1006627", quantity(ExactInteger.parse("10066270"), 8))
        assertEquals("24,995", quantity(ExactInteger.parse("24995"), 0))
        assertEquals("<0.00000001", quantity(ExactInteger.parse("17943"), 18))
        assertEquals("-1.5", quantity(ExactInteger.parse("-150"), 2))
        assertEquals("0", quantity(ExactInteger.ZERO, 18))
        assertEquals("Base", assetPlace(AssetId("eip155:8453/erc20:0x833589fcd6edb6e08f4c7c32d4f71b54bda02913")))
        assertEquals("HyperEVM", assetPlace(AssetId("eip155:999/native")))
        assertEquals(null, assetPlace(AssetId("coin:usd-coin")))
    }

    @Test
    fun historyRangesUseDistinctIntradayAndUtcYearBoundaries() {
        val end =
            kotlin.time.Instant
                .parse("2026-06-15T12:00:00Z")
                .toEpochMilliseconds()
        assertEquals(end - 3_600_000L, historyRangeStart(-1, end, null))
        assertEquals(
            kotlin.time.Instant
                .parse("2026-01-01T00:00:00Z")
                .toEpochMilliseconds(),
            historyRangeStart(-2, end, null),
        )
        assertEquals(end - 86_400_000L, historyRangeStart(1, end, null))
        assertEquals(123L, historyRangeStart(0, end, 123L))
    }

    @Test
    fun valueChangesUseEndpointsAndRejectUnpricedOrStaleBoundaries() {
        val points = listOf(HistoryPoint(0, listOf(valuation("100"))), HistoryPoint(1000, listOf(valuation("125"))))
        assertEquals(null, reportedChangeNote(points, AssetId("USD"), amountsHidden = false))
        assertEquals("25.00%", portfolioValuePercent(points))
        assertTrue(portfolioValueChange(points, AssetId("USD"), "1D").contains("25.00"))
        assertEquals("—", portfolioValuePercent(listOf(points.first(), HistoryPoint(1000, listOf(valuation(null))))))
        assertEquals("—", portfolioValuePercent(listOf(HistoryPoint(0, listOf(valuation("100", PriceStatus.STALE))), points.last())))
        assertEquals("—", portfolioValuePercent(listOf(HistoryPoint(0, listOf(valuation("0"))), points.last())))
    }

    @Test
    fun aReportedBalanceKeepsTheValueChangeAndSaysWhatItAdds() {
        val hype = AssetId("HYPE")
        val metadata =
            io.valroot.core.market
                .AssetMetadata("HYPE", "Hyperliquid", 8, 0)

        fun hype(value: String) =
            AssetValuation(hype, AtomicAmount(hype, ExactInteger.parse("1")), metadata, PriceStatus.FRESH, ExactDecimal.parse(value), null)
        val reported =
            HistoryPoint(
                1000,
                listOf(valuation("125"), hype("40")),
                setOf(
                    io.valroot.core.holdings
                        .BalanceKey(account, hype),
                ),
                recordedValuations = listOf(hype("10")),
            )
        val points = listOf(HistoryPoint(0, listOf(valuation("100"), hype("10"))), reported)
        assertEquals("$55.00", portfolioValueDelta(points, AssetId("USD")))
        assertEquals("50.00%", portfolioValuePercent(points))
        assertEquals("Value change · 1D · $55.00 (50.00%)", portfolioValueChange(points, AssetId("USD"), "1D"))
        assertEquals("Value change · 1D · ***** (50.00%)", portfolioValueChange(points, AssetId("USD"), "1D", amountsHidden = true))
        assertEquals(
            "Includes +$30.00 from HYPE balances that recorded activity does not account for. " +
                "Current reported value is shown separately from recorded history.",
            reportedChangeNote(points, AssetId("USD"), amountsHidden = false),
        )
        assertTrue(reportedChangeNote(points, AssetId("USD"), amountsHidden = true)!!.contains("*"))
    }

    @Test
    fun reportedCurrentBalanceIsSeparateWithoutRemovingHistoryOrCurrentValue() {
        val historical = HistoryPoint(0, listOf(valuation("100")))
        val recent = HistoryPoint(500, listOf(valuation("98")))
        val current =
            HistoryPoint(
                1000,
                listOf(valuation("40")),
                setOf(
                    io.valroot.core.holdings
                        .BalanceKey(account, asset),
                ),
                recordedValuations = listOf(valuation("97")),
            )
        val chart = requireNotNull(portfolioChartData(listOf(historical, recent, current), AssetId("USD"), false))
        assertEquals(listOf(100.0, 98.0, 40.0), chart.values)
        assertEquals(listOf(0L, 500L, 1000L), chart.times)
        assertEquals(setOf(2), chart.breakBefore)
        assertEquals(REPORTED_CURRENT_POINT_NOTE, chart.pointNotes[2])
        val note = reportedChangeNote(listOf(historical, recent, current), AssetId("USD"), false)
        assertTrue(requireNotNull(note).contains("-$57.00"))

        val consistent =
            requireNotNull(
                portfolioChartData(
                    listOf(historical, recent, current.copy(reportedBalanceDifferences = emptySet())),
                    AssetId("USD"),
                    false,
                ),
            )
        assertEquals(chart.values, consistent.values)
        assertEquals(emptySet(), consistent.breakBefore)
        assertEquals(emptyMap(), consistent.pointNotes)
        val noCurrentValue = current.copy(valuations = listOf(valuation(null)))
        assertTrue(hasReportedCurrentPoint(listOf(noCurrentValue)))
        assertEquals(false, hasReportedCurrentPoint(listOf(noCurrentValue.copy(recordedValuations = emptyList()))))
    }

    @Test
    fun portfolioCursorGetsExactCentsFromTheSelectedObservation() {
        val points =
            listOf(
                HistoryPoint(0, listOf(valuation("9999999999999999.01"))),
                HistoryPoint(1, emptyList()),
                HistoryPoint(2, listOf(valuation("9999999999999999.02"))),
            )
        val shown = requireNotNull(portfolioChartData(points, AssetId("USD"), false))
        assertEquals(shown.values.first(), shown.values.last())
        assertEquals("$9,999,999,999,999,999.01", shown.exactValueAt?.invoke(0))
        assertEquals(null, shown.exactValueAt?.invoke(1))
        assertEquals("$9,999,999,999,999,999.02", shown.exactValueAt?.invoke(2))
        val hidden = requireNotNull(portfolioChartData(points, AssetId("USD"), true))
        assertTrue(hidden.hideValues)
        assertEquals(null, hidden.exactValueAt)
    }

    @Test
    fun sparseHistoryCoverageCountsMissingAndPartialChartPoints() {
        val priced = valuation("100")
        val unpriced = valuation(null)
        val points =
            listOf(
                HistoryPoint(0, listOf(priced)),
                HistoryPoint(1, emptyList()),
                HistoryPoint(2, listOf(unpriced)),
                HistoryPoint(3, emptyList()),
                HistoryPoint(4, listOf(priced, unpriced)),
            )
        val coverage = portfolioHistoryCoverage(points)
        assertEquals(2, coverage.available)
        assertEquals(1, coverage.partial)
        assertTrue(coverage.compact)
        assertEquals(
            "2 of 5 chart points have a saved value. Some chart points exclude holdings without fresh prices.",
            coverage.note,
        )
        assertEquals("No saved portfolio values in this range.", portfolioHistoryCoverage(points.subList(1, 4)).note)
        assertEquals(null, portfolioHistoryCoverage(points.take(1) + points.take(1)).note)
    }

    @Test
    fun incompletePerpetualEndpointsCannotProduceAHeadlineChange() {
        val first = HistoryPoint(0, listOf(valuation("100")))
        val last = HistoryPoint(1, listOf(valuation("150")), historicalPerpPnlEstimated = true)
        val currency = AssetId("USD")
        assertEquals("$50.00", portfolioValueDelta(listOf(first, last), currency))
        assertEquals("50.00%", portfolioValuePercent(listOf(first, last)))
        listOf(
            listOf(first.copy(historicalPerpPnlIncomplete = true), last),
            listOf(first, last.copy(historicalPerpPnlIncomplete = true)),
            listOf(first.copy(historicalPerpPnlIncomplete = true), last.copy(historicalPerpPnlIncomplete = true)),
        ).forEach { points ->
            assertEquals(null, historyComparisonDelta(points))
            assertEquals("—", portfolioValueDelta(points, currency))
            assertEquals("—", portfolioValuePercent(points))
            assertEquals("Value change · 1D · —", portfolioValueChange(points, currency, "1D"))
            assertEquals("Value change · 1D · —", portfolioValueChange(points, currency, "1D", amountsHidden = true))
        }
    }

    @Test
    fun historicalPerpetualPnlNoteExplainsEstimatesAndOmissions() {
        val ledger = HistoryPoint(0, listOf(valuation("100")))
        assertEquals(null, historicalPerpPnlNote(listOf(ledger)))
        assertEquals(
            "Hyperliquid historical unrealized P&L is estimated using perpetual candle closes.",
            historicalPerpPnlNote(listOf(ledger.copy(historicalPerpPnlEstimated = true))),
        )
        assertEquals(
            "Some Hyperliquid historical unrealized P&L is missing because fill or price history is incomplete.",
            historicalPerpPnlNote(listOf(ledger.copy(historicalPerpPnlIncomplete = true))),
        )
        assertEquals(
            "Hyperliquid historical unrealized P&L is estimated using perpetual candle closes. " +
                "Some Hyperliquid historical unrealized P&L is missing because fill or price history is incomplete.",
            historicalPerpPnlNote(
                listOf(
                    ledger.copy(historicalPerpPnlEstimated = true),
                    ledger.copy(atMillis = 1, historicalPerpPnlIncomplete = true),
                ),
            ),
        )
        val series =
            requireNotNull(
                portfolioChartData(
                    listOf(
                        ledger.copy(historicalPerpPnlEstimated = true),
                        ledger.copy(atMillis = 1, historicalPerpPnlIncomplete = true),
                    ),
                    AssetId("USD"),
                    false,
                ),
            )
        assertEquals(setOf(1), series.breakBefore)
    }

    @Test
    fun unitPricePercentPreservesTinyExactPricesAndMissingEvidence() {
        assertEquals(
            "Price change · 1H · +100.00%",
            unitPriceChange(ExactDecimal.parse("0.000000000000000001"), ExactDecimal.parse("0.000000000000000002"), "1H"),
        )
        assertEquals("Price change · 1H · —", unitPriceChange(null, ExactDecimal.parse("1"), "1H"))
    }

    @Test
    fun accountingMetricsReconcileAndDoNotInventOpeningBasis() {
        val lot = Lot("lot", OwnerId("owner"), account, asset, 0, "0", ExactInteger.parse("1"), Rational.of("100"), false)
        val sale =
            DisposalReport(
                ActivityId("sale"),
                account,
                asset,
                ExactInteger.parse("1"),
                Rational.of("20"),
                Rational.of("13"),
                Rational.of("7"),
                false,
                emptyList(),
            )
        val report =
            AccountingReport(AssetId("USD"), listOf(lot), listOf(sale), listOf(LotValuation(lot, Rational.of("130"), Rational.of("30"))))
        val view = AccountingView(report, emptyList(), emptyList(), emptyList())
        val metrics = coinAccountingMetrics(view, valuation("130")).associate { it.label to it.value }
        assertEquals("+$37.00", metrics["Total Gains"])
        assertEquals("$100.00", metrics["Total Cost Basis"])
        val opening = lot.copy(basis = null, opening = true)
        val unknown =
            view.copy(
                report = report.copy(lots = listOf(opening), valuations = listOf(LotValuation(opening, Rational.of("130"), null))),
            )
        val missing = coinAccountingMetrics(unknown, valuation("130")).associate { it.label to it.value }
        assertEquals("—", missing["Total Cost Basis"])
        assertEquals("—", missing["Total Gains"])
        // Bitcoin order not yet verified stays internal: the figures show as normal.
        assertEquals(
            metrics,
            coinAccountingMetrics(view.copy(orderingUncertain = listOf(ActivityId("sale"))), valuation("130")).associate {
                it.label to
                    it.value
            },
        )
    }

    /** "What's going on?" names how the largest holdings' prices moved, apart from money moved in or out. */
    @Test
    fun priceSummaryNamesTheLargestHoldingsPriceMoves() {
        val usd = AssetId("USD")

        fun priced(
            id: String,
            symbol: String,
            price: String,
            value: String,
        ) = AssetValuation(
            AssetId(id),
            AtomicAmount(AssetId(id), ExactInteger.parse("1")),
            io.valroot.core.market
                .AssetMetadata(symbol, symbol, 0, 0),
            PriceStatus.FRESH,
            ExactDecimal.parse(value),
            io.valroot.core.market.PriceObservation(
                "p:$id:$price",
                io.valroot.core.model
                    .Price(AssetId(id), usd, ExactDecimal.parse(price)),
                null,
                0,
                0,
                manual = true,
            ),
        )
        val points =
            listOf(
                HistoryPoint(0, listOf(priced("btc", "BTC", "80000", "8000"), priced("eth", "ETH", "2000", "100"))),
                HistoryPoint(
                    1,
                    listOf(priced("btc", "BTC", "40000", "4000"), priced("eth", "ETH", "2200", "110"), priced("new", "NEW", "1", "1")),
                ),
            )
        // Largest first; a holding without a price at the start is left out.
        assertEquals("Prices: BTC -50.00%, ETH +10.00%", portfolioPriceSummary(points))
        assertEquals(null, portfolioPriceSummary(points.take(1)))
    }

    /** A holding row shows its unrealized gain against cost, never a balance change from deposits. */
    @Test
    fun holdingRowsShowUnrealizedGainAgainstCost() {
        val lot = Lot("lot", OwnerId("owner"), account, asset, 0, "0", ExactInteger.parse("1"), Rational.of("100"), false)
        val report =
            AccountingReport(
                AssetId("USD"),
                listOf(lot),
                emptyList(),
                listOf(LotValuation(lot, Rational.of("70"), Rational.of("-30"))),
            )
        val view = AccountingView(report, emptyList(), emptyList(), emptyList())
        val (gain, percent, tone) = holdingGain(view, valuation("70"), reportedBalanceDifference = false)
        assertEquals("-$30.00", gain)
        assertEquals("-30.00%", percent)
        assertEquals(io.valroot.ui.model.ModelChangeTone.NEGATIVE, tone)
        // Unknown while the report loads, or when the balance differs from recorded activity.
        assertEquals("—", holdingGain(null, valuation("70"), false).first)
        assertEquals("—", holdingGain(view, valuation("70"), reportedBalanceDifference = true).first)
    }

    @Test
    fun coinMetricsCoverEveryChainTheCoinIsHeldOn() {
        val base = AssetId("evm:8453/native")

        fun lot(
            id: String,
            on: AssetId,
            basis: String?,
        ) = Lot(id, OwnerId("owner"), account, on, 0, "0", ExactInteger.parse("1"), basis?.let(Rational::of), false)
        val main = lot("a", asset, "100")
        val other = lot("b", base, "50")
        val held = listOf(valuation("130"), valuation("60").copy(asset = base, amount = AtomicAmount(base, ExactInteger.parse("1"))))
        val report = AccountingReport(AssetId("USD"), listOf(main, other), emptyList(), emptyList())
        val view = AccountingView(report, emptyList(), emptyList(), emptyList())
        assertEquals("$150.00", coinAccountingMetrics(view, held).associate { it.label to it.value }["Total Cost Basis"])
        // A chain held without lots leaves the basis unknown rather than partial.
        val partial = view.copy(report = report.copy(lots = listOf(main)))
        assertEquals("—", coinAccountingMetrics(partial, held).associate { it.label to it.value }["Total Cost Basis"])
    }

    @Test
    fun aReportedBalanceDifferenceLeavesOutOnlyItsOwnHolding() {
        val usdc = AssetId("coin:usd-coin")

        fun lot(
            id: String,
            on: AssetId,
            basis: String,
        ) = Lot(id, OwnerId("owner"), account, on, 0, "0", ExactInteger.parse("1"), Rational.of(basis), false)
        val btc = lot("a", asset, "100")
        val cash = lot("b", usdc, "40")
        val report =
            AccountingReport(
                AssetId("USD"),
                listOf(btc, cash),
                emptyList(),
                listOf(LotValuation(btc, Rational.of("130"), Rational.of("30")), LotValuation(cash, Rational.of("40"), Rational.of("0"))),
            )
        val view = AccountingView(report, emptyList(), emptyList(), emptyList())
        val performance =
            portfolioPerformance(
                view,
                setOf(
                    io.valroot.core.holdings
                        .BalanceKey(account, usdc),
                ),
            )!!
        assertEquals(Rational.of("100"), performance.basis)
        assertEquals(Rational.of("30"), performance.unrealized)
        assertEquals(1, performance.differing)
        assertEquals(0, portfolioPerformance(view)!!.differing)
        assertEquals(Rational.of("140"), portfolioPerformance(view)!!.basis)
    }
}
