package io.valroot.core.fuzz

import io.valroot.core.bitcoin.parseBitcoinGraphTransaction
import io.valroot.core.evm.Alchemy
import io.valroot.core.evm.Etherscan
import io.valroot.core.exchange.binance.BinanceParsers
import io.valroot.core.exchange.bybit.Bybit
import io.valroot.core.exchange.hyperliquid.Hyperliquid
import io.valroot.core.exchange.mexc.Mexc
import io.valroot.core.market.CoingeckoCatalog
import io.valroot.core.market.CoingeckoMarkets
import io.valroot.core.market.CoingeckoPrices
import io.valroot.core.model.ExactDecimal
import io.valroot.core.solana.Helius
import kotlin.test.Test

/**
 * Provider answers are read by parsers whose failures the sync reports as a source error. A malformed or hostile
 * answer may fail with any [Exception], but never with an [Error] (a stack overflow, running out of memory) and never
 * without finishing, which would stop the sync or the app.
 */
class ProviderFuzzTest {
    private fun resource(path: String) = requireNotNull(javaClass.getResource("/$path")) { path }.readText()

    private val exception: (Throwable) -> Boolean = { it is Exception }

    private fun fuzz(
        name: String,
        seeds: List<String>,
        count: Int = 400,
        parse: (String) -> Unit,
    ) = Fuzzer.run(name, seeds, count, JsonMutations::mutate, { it.take(500) }, exception, timeoutMillis = 10_000, target = parse)

    @Test fun alchemyAnswers() {
        fuzz("alchemy transfers", listOf(resource("alchemy/transfers-bnb-op.json"))) { Alchemy.parseTransfers(it) }
        fuzz("alchemy tokens", listOf(resource("alchemy/tokens.json"))) { Alchemy.parseTokenBalances(it) }
        fuzz(
            "etherscan internal",
            listOf(
                """{"status":"1","message":"OK","result":[{"blockNumber":"1","timeStamp":"1700000000","hash":"0xab","from":"0x1","to":"0x2","value":"1000","isError":"0","traceId":"0"}]}""",
            ),
        ) {
            Etherscan.parseInternal(it)
        }
    }

    @Test fun bitcoinTransactions() =
        fuzz("esplora transaction", listOf(resource("bitcoin-mainnet-608636/parent.json"))) { parseBitcoinGraphTransaction(it) }

    @Test fun coingeckoAnswers() {
        fuzz("coingecko markets", listOf(resource("coingecko/markets.json")), 150) { CoingeckoMarkets.parseMarkets(it) }
        fuzz("coingecko trending", listOf(resource("coingecko/trending.json")), 150) {
            CoingeckoMarkets.parseTrending(it, "usd", ExactDecimal.parse("90000"))
        }
        fuzz("coingecko symbols", listOf(resource("coingecko/coins_list.json"))) { CoingeckoCatalog.parseSymbols(it) }
        fuzz("coingecko platforms", listOf(resource("coingecko/asset_platforms.json"))) { CoingeckoCatalog.parsePlatforms(it) }
        fuzz("coingecko chart", listOf("""{"prices":[[1700000000000,42000.5],[1700003600000,42100]]}""")) { CoingeckoPrices.parseChart(it) }
        fuzz("coingecko history", listOf("""{"market_data":{"current_price":{"usd":42000.5,"eur":39000}}}""")) {
            CoingeckoPrices.parseHistorical(it, "usd")
        }
    }

    @Test fun exchangeAnswers() {
        fuzz(
            "binance trades",
            listOf(
                """[{"symbol":"BTCUSDT","id":1,"orderId":"9","qty":"0.1","quoteQty":"1000","commission":"0.0001","commissionAsset":"BTC","isBuyer":true,"time":1767254400000}]""",
            ),
        ) { BinanceParsers.parseTrades(it) }
        fuzz(
            "mexc trades",
            listOf(
                """[{"symbol":"BTCUSDT","id":"1","qty":"0.1","quoteQty":"1000","commission":"0.0001","commissionAsset":"BTC","isBuyer":true,"time":1767254400000}]""",
            ),
        ) { Mexc.parseTrades(it) }
        fuzz(
            "bybit transaction log",
            listOf(
                """{"retCode":0,"retMsg":"OK","result":{"nextPageCursor":"abc","list":[{"id":"log-1","type":"TRADE","category":"spot","symbol":"BTCUSDT","currency":"BTC","change":"0.1","cashFlow":"0.1","fee":"0","cashBalance":"0.1","tradeId":"fill-1","transactionTime":"1767254400000"}]},"time":1767254400000}""",
            ),
        ) { Bybit.parseTransactionLog(it) }
        fuzz(
            "hyperliquid fills",
            listOf(
                """[{"coin":"HYPE","px":"40.1","sz":"2","side":"B","time":1767254400000,"startPosition":"0","dir":"Buy","closedPnl":"0","hash":"0xab","oid":1,"crossed":true,"fee":"0.01","tid":12345,"feeToken":"USDC"}]""",
            ),
        ) { Hyperliquid.parseFills(it) }
        fuzz(
            "hyperliquid ledger",
            listOf("""[{"time":1767254400000,"hash":"0xab","delta":{"type":"deposit","usdc":"100.5"}}]"""),
        ) { Hyperliquid.parseLedger(it) }
        fuzz(
            "hyperliquid perp state",
            listOf(
                """{"marginSummary":{"accountValue":"100.5","totalNtlPos":"0","totalRawUsd":"100.5","totalMarginUsed":"0"},"withdrawable":"100.5","assetPositions":[]}""",
            ),
        ) { Hyperliquid.parsePerpState(it) }
    }

    @Test fun solanaAnswers() =
        fuzz(
            "helius history",
            listOf(
                """{"jsonrpc":"2.0","id":1,"result":{"data":[{"signature":"5h","slot":1,"blockTime":1767254400,"meta":{"err":null,"fee":5000}}],"paginationToken":"t"}}""",
            ),
        ) { Helius.parseHistory(it) }
}
