package io.valroot.core.market

import io.valroot.core.application.PortfolioApplication
import io.valroot.core.model.ExactDecimal
import io.valroot.core.storage.BundledSqliteDatabase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MarketCandlesTest {
    private val now = 1_800_000_000_000L
    private val halfHour = 30 * 60_000L

    /** CoinGecko rows: close time, then open, high, low and close as JSON numbers. */
    private val coingecko = """[[${now - halfHour},100,110,95,105],[$now,105,106,104,104.5]]"""

    private fun kraken(pairKey: String) =
        """{"error":[],"result":{"$pairKey":[[${(now - 120_000) / 1000},"100.5","101","99.5","100.9","100.4","3.2",12],""" +
            """[${(now - 60_000) / 1000},"100.9","102","100.8","101.7","101.2","1.1",7]],"last":${(now - 60_000) / 1000}}}"""

    @Test fun coingeckoRowsAreCandlesEndingAtTheirTimestamp() {
        val candles = CoingeckoCandles.parse(coingecko, halfHour)
        assertEquals(2, candles.size)
        val first = candles.first()
        assertEquals(now - 2 * halfHour, first.openMillis)
        assertEquals(now - halfHour, first.closeMillis)
        assertEquals(ExactDecimal.parse("110"), first.high)
        assertEquals(ExactDecimal.parse("95"), first.low)
        assertEquals(ExactDecimal.parse("104.5"), candles.last().close)
        // Small prices arrive with an exponent.
        val tiny = CoingeckoCandles.parse("""[[$now,4.47e-06,4.5e-06,4.46e-06,4.48e-06]]""", halfHour).single()
        assertEquals(ExactDecimal.parse("0.00000448"), tiny.close)
    }

    @Test fun inconsistentOrUnorderedCandlesAreRejected() {
        assertFailsWith<IllegalArgumentException> { CoingeckoCandles.parse("""[[$now,100,99,95,98]]""", halfHour) }
        assertFailsWith<IllegalArgumentException> {
            CoingeckoCandles.parse("""[[$now,100,110,95,105],[${now - 1},100,110,95,105]]""", halfHour)
        }
        assertFailsWith<IllegalArgumentException> { CoingeckoCandles.parse("""[[$now,0,110,0,105]]""", halfHour) }
    }

    @Test fun eachRangeAsksForTheShortestCoveringRequest() {
        // 2026-11-30T12:00:00Z and 2026-02-10T12:00:00Z.
        val november = 1_796_040_000_000L
        val february = 1_770_724_800_000L
        assertEquals(listOf("4H", "12H", "1D", "3D", "1W", "1M", "3M", "6M", "YTD", "1Y"), CandleRange.entries.map { it.label })
        assertEquals(1_767_225_600_000L, CandleRange.YEAR_TO_DATE.startMillis(november))
        assertEquals(1_767_225_600_000L, CandleRange.YEAR_TO_DATE.startMillis(february))
        assertEquals(november - 4 * 3_600_000L, CandleRange.FOUR_HOURS.startMillis(november))
        assertEquals(
            listOf(1, 1, 1, 7, 7, 30, 90, 180, 365, 365),
            CandleRange.entries.map { CoingeckoCandles.days(it, november) },
        )
        assertEquals(90, CoingeckoCandles.days(CandleRange.YEAR_TO_DATE, february))
        assertEquals(
            listOf(5, 15, 30, 60, 240, 1440, 1440, 10080, 10080, 10080),
            CandleRange.entries.map { KrakenCandles.intervalMinutes(it, november) },
        )
        assertEquals(1440, KrakenCandles.intervalMinutes(CandleRange.YEAR_TO_DATE, february))
    }

    @Test fun krakenRowsStartAtTheirTimestamp() {
        val candles = KrakenCandles.parse(kraken("XXBTZUSD"), 1)
        assertEquals(2, candles.size)
        assertEquals(now - 120_000, candles.first().openMillis)
        assertEquals(now - 60_000, candles.first().closeMillis)
        assertEquals(ExactDecimal.parse("102"), candles.last().high)
    }

    @Test fun coingeckoComesFirstAndKrakenOnlyWhenItCannotAnswerAndIsAllowed() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { now }
            app.market.setConsent(true)
            val requests = mutableListOf<String>()
            val fromCoingecko = { url: String, _: String? -> coingecko.also { requests += url } }
            val fromKraken = { url: String -> kraken("XXBTZUSD").also { requests += url } }

            val day = app.market.candles("bitcoin", CandleRange.DAY, fromCoingecko, fromKraken)!!
            assertEquals(CoingeckoCandles.SOURCE, day.source)
            assertEquals(halfHour, day.intervalMillis)
            assertEquals(listOf("https://api.coingecko.com/api/v3/coins/bitcoin/ohlc?vs_currency=usd&days=1"), requests)

            // Without market data consent, Kraken answers only with its own consent, with candles sized to the range.
            app.market.setConsent(false)
            requests.clear()
            assertNull(app.market.candles("bitcoin", CandleRange.FOUR_HOURS, fromCoingecko, fromKraken))
            assertTrue(requests.isEmpty())
            app.market.setOrderBookConsent(true)
            val short = app.market.candles("bitcoin", CandleRange.FOUR_HOURS, fromCoingecko, fromKraken)!!
            assertEquals("Kraken XBT/USD", short.source)
            assertEquals(5 * 60_000L, short.intervalMillis)
            assertTrue(requests.single().startsWith("https://api.kraken.com/0/public/OHLC?pair=XBTUSD&interval=5&since="))
            app.market.setConsent(true)

            // A saved range survives a failed CoinGecko request.
            val failing = { _: String, _: String? -> throw CoingeckoProviderException(CoingeckoProviderFailure.OFFLINE) }
            assertEquals(CoingeckoCandles.SOURCE, app.market.candles("bitcoin", CandleRange.DAY, failing, fromKraken)!!.source)
            // A range not saved yet falls back to Kraken.
            requests.clear()
            assertEquals("Kraken XBT/USD", app.market.candles("bitcoin", CandleRange.WEEK, failing, fromKraken)!!.source)

            // Without Kraken, the CoinGecko failure is reported.
            app.market.setOrderBookConsent(false)
            assertFailsWith<CoingeckoProviderException> { app.market.candles("bitcoin", CandleRange.MONTH, failing, fromKraken) }
        }
    }

    @Test fun theCandleStillFormingIsBuiltFromShorterClosedCandles() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { now }
            app.market.setConsent(true)
            val hour = 3_600_000L
            val fourDays = 96 * hour
            val lastClose = now - 9 * hour
            val requests = mutableListOf<String>()
            val transport = { url: String, _: String? ->
                requests += url
                when (url.substringAfter("days=")) {
                    // Closed 4-day candles only; the last closed 9 hours ago.
                    "90" -> """[[${lastClose - fourDays},90,100,80,95],[$lastClose,95,99,90,96]]"""
                    // 4-hour candles: one before the last close, then two after it.
                    "7" -> """[[$lastClose,95,96,94,95],[${lastClose + 4 * hour},96,120,93,97],[${lastClose + 8 * hour},97,98,70,72]]"""
                    // 30-minute candles: older ones are covered by the 4-hour candles already.
                    else -> """[[${lastClose + 8 * hour},97,98,96,97],[${lastClose + 8 * hour + halfHour},72,75,71,74]]"""
                }
            }
            val series = app.market.candles("bitcoin", CandleRange.QUARTER, transport, { error("Kraken is not needed") })!!
            assertEquals(listOf("days=90", "days=7", "days=1"), requests.map { "days=" + it.substringAfter("days=") })
            assertEquals(3, series.candles.size)
            val forming = series.candles.last()
            assertTrue(forming.forming)
            assertEquals(lastClose, forming.openMillis)
            assertEquals(lastClose + 8 * hour + halfHour, forming.closeMillis)
            assertEquals(ExactDecimal.parse("96"), forming.open)
            assertEquals(ExactDecimal.parse("120"), forming.high)
            assertEquals(ExactDecimal.parse("70"), forming.low)
            assertEquals(ExactDecimal.parse("74"), forming.close)
        }
        // A failed shorter request leaves the closed candles.
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { now }
            app.market.setConsent(true)
            val hour = 3_600_000L
            val fourDays = 96 * hour
            val lastClose = now - 9 * hour
            val transport = { _: String, _: String? -> """[[${lastClose - fourDays},90,100,80,95],[$lastClose,95,99,90,96]]""" }
            val failing = { url: String, key: String? ->
                if (url.endsWith(
                        "days=90",
                    )
                ) {
                    transport(url, key)
                } else {
                    throw CoingeckoProviderException(CoingeckoProviderFailure.RATE_LIMITED)
                }
            }
            val closed = app.market.candles("bitcoin", CandleRange.QUARTER, failing, { error("Kraken is not needed") })!!
            assertEquals(2, closed.candles.size)
            assertTrue(closed.candles.none { it.forming })
        }
    }

    /**
     * The first view asks for the whole range; later views ask only for the shortest window that covers the gap since
     * the newest saved candle, and longer candles are built from shorter ones.
     */
    @Test fun laterViewsAskOnlyForTheGapSinceTheNewestSavedCandle() {
        BundledSqliteDatabase(":memory:").use { db ->
            var at = now
            val app = PortfolioApplication(db) { at }
            app.market.setConsent(true)
            val requests = mutableListOf<String>()
            // Closed candles at CoinGecko's length for the days asked, ending at the last whole interval.
            val transport = { url: String, _: String? ->
                val days = url.substringAfter("days=").toInt()
                requests += days.toString()
                val interval = CoingeckoCandles.intervalMillis(days)
                val first = (at - days * 86_400_000L) / interval + 1
                ((first..at / interval).joinToString(",", "[", "]") { "[${it * interval},100,101,99,100]" })
            }

            fun view() = app.market.candles("bitcoin", CandleRange.YEAR, transport, { error("Kraken is not needed") })!!

            val first = view()
            assertEquals(listOf("365", "7", "1"), requests)
            assertTrue(first.candles.last().forming)
            // Within three minutes nothing is asked again.
            requests.clear()
            at += 60_000L
            view()
            assertEquals(emptyList(), requests)
            // Two hours later only the last day's half-hour candles; the 4-hour and 4-day ones are built from them.
            at += 2 * 3_600_000L
            view()
            assertEquals(listOf("1"), requests)
            // Three days later, the 4-hour candles of the last week, then the half-hour ones.
            requests.clear()
            at += 3 * 86_400_000L
            view()
            assertEquals(listOf("7", "1"), requests)
            // Twenty days later, the last month.
            requests.clear()
            at += 20 * 86_400_000L
            view()
            assertEquals(listOf("30", "1"), requests)
            // After more than a month, the 4-day candles too.
            requests.clear()
            at += 40 * 86_400_000L
            val late = view()
            assertEquals(listOf("90", "30", "1"), requests)
            val closed = late.candles.filter { !it.forming }
            assertEquals(closed.map { it.closeMillis }.distinct(), closed.map { it.closeMillis })
            assertTrue(closed.zipWithNext().all { (a, b) -> b.closeMillis > a.closeMillis })
        }
    }

    @Test fun aPastBucketWithNoLaterPiecesStillRequestsTheNativeCandle() {
        BundledSqliteDatabase(":memory:").use { db ->
            val hour = 3_600_000L
            val start = now - 5 * hour
            var at = now
            val app = PortfolioApplication(db) { at }
            app.market.setConsent(true)
            var native = "[[$start,100,101,99,100]]"
            val requests = mutableListOf<String>()
            val transport = { url: String, _: String? ->
                val days = url.substringAfter("days=")
                requests += days
                if (days == "7") native else "[[${start + halfHour},100,150,99,100]]"
            }

            fun view() = app.market.candles("bitcoin", CandleRange.WEEK, transport, { error("Kraken is not needed") })!!

            assertEquals(listOf(start), view().candles.map { it.closeMillis })
            requests.clear()
            at += 4 * 60_000L
            native = "[[$start,100,101,99,100],[${start + 4 * hour},100,120,95,110]]"
            assertEquals(listOf(start, start + 4 * hour), view().candles.map { it.closeMillis })
            assertTrue("7" in requests)
        }
    }

    @Test fun coarseCoinGeckoCacheIsRebuiltOnceAndOtherCandleSeriesStay() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { now }
            app.market.setConsent(true)
            val store = CandleStore(db)
            val coarse = CoingeckoTier.FOUR_HOURS.intervalMillis
            val latest = now - now % coarse
            val from = now - 7 * 86_400_000L
            val legacy = store.series("coingecko", "bitcoin", "USD", coarse)
            val fine = store.series("coingecko", "bitcoin", "USD", halfHour)
            val kraken = store.series("kraken:XBT/USD", "bitcoin", "USD", coarse)
            val old = CoingeckoCandles.parse("[[$latest,8,9,7,8]]", coarse)
            store.save(legacy, old, now, from)
            store.save(fine, CoingeckoCandles.parse("[[$latest,8,9,7,8]]", halfHour), now, from)
            store.save(kraken, old, now, from)
            val requests = mutableListOf<String>()
            val transport = { url: String, _: String? ->
                requests += url.substringAfter("days=")
                "[[$latest,100,110,90,105]]"
            }

            fun view() = app.market.candles("bitcoin", CandleRange.WEEK, transport, { error("Kraken is not needed") })!!

            assertEquals(ExactDecimal.parse("105"), view().candles.single().close)
            assertEquals(ExactDecimal.parse("105"), view().candles.single().close)
            assertEquals(listOf("7"), requests)
            assertEquals(ExactDecimal.parse("8"), store.candles(fine, from).single().close)
            assertEquals(old, store.candles(kraken, from))
        }
    }

    /**
     * Old candles go only where a longer candle of the same source covers their whole period; the longest ones and those
     * of other sources stay, so no high or low is lost.
     */
    @Test fun oldCandlesGoOnlyWhereALongerCandleCoversThem() {
        BundledSqliteDatabase(":memory:").use { db ->
            PortfolioApplication(db) { now }
            val store = CandleStore(db)
            val hour = 3_600_000L
            val start = 1_000 * 4 * hour

            fun candles(
                interval: Long,
                count: Int,
            ) = (0 until count).map {
                val open = start + it * interval
                MarketCandle(
                    open,
                    open + interval,
                    ExactDecimal.parse("1"),
                    ExactDecimal.parse("2"),
                    ExactDecimal.parse("1"),
                    ExactDecimal.parse("1"),
                )
            }
            val fine = store.series("coingecko", "bitcoin", "USD", halfHour)
            val coarse = store.series("coingecko", "bitcoin", "USD", 4 * hour)
            val other = store.series("kraken:XBT/USD", "bitcoin", "USD", 4 * hour)
            // Twelve hours of 30-minute candles; a 4-hour candle covers only the first four hours.
            store.save(fine, candles(halfHour, 24))
            store.save(coarse, candles(4 * hour, 1))
            store.save(other, candles(4 * hour, 3))
            store.prune(fine, start + 12 * hour + 1)
            store.prune(coarse, start + 12 * hour + 1)
            store.prune(other, start + 12 * hour + 1)
            assertEquals(start + 4 * hour, store.candles(fine, 0).first().openMillis)
            assertEquals(16, store.candles(fine, 0).size)
            assertEquals(1, store.candles(coarse, 0).size)
            assertEquals(3, store.candles(other, 0).size)
        }
    }

    /** A 4-hour bucket with a hole in its 30-minute candles is not saved as closed; the provider's own candle fills it. */
    @Test fun aBucketWithAHoleIsNotSavedAsClosed() {
        BundledSqliteDatabase(":memory:").use { db ->
            val hour = 3_600_000L
            val start = (now / (4 * hour)) * (4 * hour) - 8 * hour
            var at = start + 6 * hour
            val app = PortfolioApplication(db) { at }
            app.market.setConsent(true)
            val requests = mutableListOf<String>()
            var fourHourRows = "[[$start,100,101,99,100]]"
            val transport = { url: String, _: String? ->
                val days = url.substringAfter("days=")
                requests += days
                when (days) {
                    "7" -> fourHourRows
                    // One 30-minute candle at the start of the next bucket, a hole, then candles in the bucket after it.
                    else ->
                        "[[${start + halfHour},100,150,99,100],[${start + 4 * hour + halfHour},100,101,99,100]," +
                            "[${start + 5 * hour},100,101,99,100]]"
                }
            }

            fun view() = app.market.candles("bitcoin", CandleRange.WEEK, transport, { error("Kraken is not needed") })!!

            val initial = view()
            assertTrue(initial.candles.none { it.openMillis in start until start + 4 * hour })
            assertTrue(initial.candles.last().forming)
            val saved =
                db.query(
                    "SELECT COUNT(*) FROM market_candles c JOIN market_candle_series s ON (c.id >> 43) = s.id WHERE s.interval_millis = ${4 * hour}",
                )
            assertEquals(listOf(listOf("1")), saved, "only the provider's 4-hour candle is saved")
            // Once the last fetch is not fresh, the gap is asked for again and the provider's candle replaces the built one.
            requests.clear()
            fourHourRows = "[[$start,100,101,99,100],[${start + 4 * hour},100,120,90,110]]"
            at += 4 * 60_000L
            val later = view()
            assertTrue("7" in requests)
            val filled = later.candles.single { it.closeMillis == start + 4 * hour }
            assertEquals(ExactDecimal.parse("120"), filled.high)
        }
    }

    /** Kraken's forming candle stays on screen between requests, and a failed refresh leaves the saved candles. */
    @Test fun krakenKeepsItsFormingCandleAndSavedCandlesWhenARefreshFails() {
        BundledSqliteDatabase(":memory:").use { db ->
            var at = now
            val app = PortfolioApplication(db) { at }
            app.market.setOrderBookConsent(true)
            val noCoingecko = { _: String, _: String? -> error("no CoinGecko") }
            var fail = false
            // One closed 5-minute candle, then the one forming.
            val fiveMinutes = 300_000L
            val open = now / fiveMinutes * fiveMinutes - fiveMinutes
            val kraken = { _: String ->
                if (fail) throw KrakenRateLimitedException(60_000)
                """{"error":[],"result":{"XXBTZUSD":[[${open / 1000},"100","101","99","100.5","100","1",3],""" +
                    """[${(open + fiveMinutes) / 1000},"100.5","102","100","101","101","1",2]],"last":0}}"""
            }

            fun view() = app.market.candles("bitcoin", CandleRange.FOUR_HOURS, noCoingecko, kraken)!!

            assertTrue(view().candles.last().forming)
            // Within three minutes no request is made, and the forming candle still shows.
            fail = true
            at += 60_000L
            val again = view()
            assertTrue(again.candles.last().forming)
            assertTrue(!again.stale)
            // Later, a failed refresh shows the saved candles, marked as not updated.
            at += 4 * 60_000L
            val failed = view()
            assertEquals(1, failed.candles.count { !it.forming })
            assertTrue(failed.stale)
            assertTrue(failed.candles.none { it.forming }, "the five-minute candle has ended")
        }
    }

    @Test fun krakensLastRowIsTheCandleStillForming() {
        val candles = KrakenCandles.parse(kraken("XXBTZUSD"), 1)
        assertEquals(listOf(false, true), candles.map { it.forming })
    }

    @Test fun rangesShareRecentResponsesAndARateLimitPausesCandleRequests() {
        BundledSqliteDatabase(":memory:").use { db ->
            var at = now
            val app = PortfolioApplication(db) { at }
            app.market.setConsent(true)
            val requests = mutableListOf<String>()
            val transport = { url: String, _: String? -> coingecko.also { requests += url.substringAfter("days=") } }
            app.market.candles("bitcoin", CandleRange.QUARTER, transport, { error("Kraken is not needed") })
            assertEquals(listOf("90", "7", "1"), requests)
            // 1W and 1D reuse the 7-day and 1-day responses 3M fetched.
            app.market.candles("bitcoin", CandleRange.WEEK, transport, { error("Kraken is not needed") })
            app.market.candles("bitcoin", CandleRange.DAY, transport, { error("Kraken is not needed") })
            assertEquals(listOf("90", "7", "1"), requests)

            // A refused request pauses candle requests for a minute.
            val limited = { _: String, _: String? ->
                requests += "limited"
                throw CoingeckoProviderException(CoingeckoProviderFailure.RATE_LIMITED)
            }
            assertFailsWith<CoingeckoProviderException> {
                app.market.candles(
                    "bitcoin",
                    CandleRange.MONTH,
                    limited,
                    { error("no Kraken") },
                )
            }
            assertFailsWith<CoingeckoProviderException> {
                app.market.candles(
                    "bitcoin",
                    CandleRange.MONTH,
                    transport,
                    { error("no Kraken") },
                )
            }
            assertEquals(listOf("90", "7", "1", "limited"), requests)
            at += 61_000L
            app.market.candles("bitcoin", CandleRange.MONTH, transport, { error("no Kraken") })
            assertEquals("30", requests[4])
        }
    }
}
