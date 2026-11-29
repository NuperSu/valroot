package io.valroot.core.evm

import io.valroot.core.application.ActivityFilter
import io.valroot.core.application.AssetValuation
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.application.SourceRefreshOptions
import io.valroot.core.holdings.BalanceKey
import io.valroot.core.market.AssetDefinition
import io.valroot.core.market.AssetIdentity
import io.valroot.core.market.AssetKind
import io.valroot.core.market.AssetMetadata
import io.valroot.core.market.MarketRepository
import io.valroot.core.market.PriceObservation
import io.valroot.core.model.AccountId
import io.valroot.core.model.AssetId
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.ExactInteger
import io.valroot.core.model.OwnerId
import io.valroot.core.model.Price
import io.valroot.core.model.TrackingTargetId
import io.valroot.core.ownership.Account
import io.valroot.core.ownership.AccountKind
import io.valroot.core.ownership.Owner
import io.valroot.core.ownership.TargetIdentity
import io.valroot.core.ownership.TargetRole
import io.valroot.core.ownership.TrackingTarget
import io.valroot.core.storage.BundledSqliteDatabase
import io.valroot.core.sync.JobState
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.math.BigInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** An address on HyperEVM replayed through fakes of Alchemy's per-network API, HyperEVM's RPC and Etherscan. */
class HyperEvmSyncTest {
    private val me = "0x1111111111111111111111111111111111111111"
    private val other = "0x4444444444444444444444444444444444444444"
    private val router = "0x3333333333333333333333333333333333333333"
    private val tokenSystem = "0x20000000000000000000000000000000000000c8"
    private val token = "0x" + "c".repeat(40)

    /** A token the address holds without any listed transfer. */
    private val airdrop = "0x" + "d".repeat(40)

    /** A held token whose decimals Alchemy does not know; its contract says 8. */
    private val bare = "0x" + "e".repeat(40)
    private val latest = 12_000_000L
    private val hype: BigInteger = BigInteger.TEN.pow(18)

    private fun h(n: Int) = "0x" + n.toString(16).padStart(64, '0')

    private fun hex(value: BigInteger) = "0x" + value.toString(16)

    private fun hex(value: Long) = "0x" + value.toString(16)

    private fun units(value: BigInteger) = ExactInteger.parse(value.toString())

    private data class Transfer(
        val n: Int,
        val block: Long,
        val from: String,
        val to: String,
        val value: BigInteger,
        val contract: String? = null,
    )

    private inner class Fake {
        val transfers =
            mutableListOf(
                // HyperCore credits: HYPE from the HYPE system address, a token from its token's system address.
                Transfer(1, 6_000_001, HyperEvm.HYPE_SYSTEM, me, hype * BigInteger.valueOf(5)),
                Transfer(2, 6_000_002, tokenSystem, me, BigInteger.valueOf(100_000_000), token),
                Transfer(3, 7_000_000, me, other, hype),
                Transfer(4, 7_000_001, me, router, BigInteger.valueOf(50_000_000), token),
                // A credit no system transaction of its block makes.
                Transfer(5, 8_000_000, HyperEvm.HYPE_SYSTEM, me, hype),
            )

        /** Transactions the address sent, by nonce: two listed, and a failed approval no transfer lists. */
        val sent = mutableListOf(h(3) to 7_000_000L, h(4) to 7_000_001L, h(6) to 9_000_000L)

        /** A contract paying the address 2 HYPE in someone else's transaction, with no transfer or log of the address. */
        val payment = 10_500_000L
        var paymentExists = true
        val blocks get() = transfers.associate { h(it.n) to it.block } + sent.toMap() + (h(7) to payment)
        var nativeBalance: BigInteger = hype * BigInteger.valueOf(7) - BigInteger.valueOf(300)
        var failBalances = false
        var failToken: String? = null
        var hideAirdrop = false
        var emptyAirdrop = false
        var airdropBalance: BigInteger = hype * BigInteger.valueOf(3)
        var failReceipts = false

        /** Token decimals in Alchemy's transfer listing (null leaves them out), what decimals() answers, and whether null reverts. */
        var listedDecimals: String? = "0x6"
        var contractDecimals: BigInteger? = null
        var revertDecimals = false
        var emptyNative = false

        /** After this many transfer requests the chain is reorganised: hashes change and the first credit is replaced. */
        var reorgAfter: Int? = null
        private var transferRequests = 0
        var failListing = false

        /** Changes every block hash, as a reorganisation does. */
        var chainVersion = "b"

        /** Transfers per page; null answers with one page. */
        var pageSize: Int? = null
        val systemRequests = mutableListOf<String>()
        var etherscanAnswer: String? = null
        var saturatedBlock: Long? = null
        val etherscanWindows = mutableListOf<Pair<Long, Long>>()

        fun blockHash(n: Long) = "0x" + chainVersion + n.toString(16).padStart(63, '0')

        fun post(
            url: String,
            body: String,
        ): String {
            if (url == Alchemy.tokensUrl()) {
                if (failListing) return """{"error":{"message":"busy"}}"""
                val airdropRow =
                    if (hideAirdrop) {
                        ""
                    } else {
                        """{"address":"$me","network":"hyperliquid-mainnet","tokenAddress":"$airdrop","tokenBalance":"0x1",""" +
                            """"tokenMetadata":{"decimals":18,"symbol":"AIR","name":"Airdrop"}},"""
                    }
                return """{"data":{"tokens":[$airdropRow""" +
                    """{"address":"$me","network":"hyperliquid-mainnet","tokenAddress":null,"tokenBalance":"0x0"},""" +
                    """{"address":"$me","network":"hyperliquid-mainnet","tokenAddress":"$token","tokenBalance":"0x1",""" +
                    """"tokenMetadata":{"decimals":6,"symbol":"USDT0","name":"USDT0"}},""" +
                    """{"address":"$me","network":"hyperliquid-mainnet","tokenAddress":"$bare","tokenBalance":"0x1",""" +
                    """"tokenMetadata":{"decimals":null,"symbol":"BARE","name":null}}]}}"""
            }
            require(url == Alchemy.rpcUrl(HyperEvm.CHAIN)) { "Unexpected $url" }
            val parsed = Json.parseToJsonElement(body)
            if (parsed is JsonObject) return """{"jsonrpc":"2.0","id":1,"result":${single(parsed)}}"""
            return parsed.jsonArray
                .mapIndexed { index, call ->
                    val result = batched(call.jsonObject)
                    if (result == null) {
                        val revert = revertDecimals && "0x313ce567" in call.toString()
                        val error = if (revert) """3,"message":"execution reverted"""" else """-32000,"message":"state unavailable""""
                        """{"jsonrpc":"2.0","id":$index,"error":{"code":$error}}"""
                    } else {
                        """{"jsonrpc":"2.0","id":$index,"result":$result}"""
                    }
                }.joinToString(",", "[", "]")
        }

        private fun single(call: JsonObject): String {
            val params = call["params"]!!.jsonArray
            return when (call["method"]!!.jsonPrimitive.content) {
                "eth_blockNumber" -> "\"${hex(latest)}\""
                "eth_getTransactionCount" -> {
                    val at = params[1].jsonPrimitive.content
                    val block = if (at == "latest") latest else at.removePrefix("0x").toLong(16)
                    "\"${hex(sent.count { it.second <= block }.toLong())}\""
                }
                "eth_getBlockByNumber" -> {
                    val block =
                        params[0]
                            .jsonPrimitive.content
                            .removePrefix("0x")
                            .toLong(16)
                    val mine =
                        sent.withIndex().filter { it.value.second == block }.joinToString("") { (nonce, tx) ->
                            """,{"hash":"${tx.first}","from":"$me","to":"$token","nonce":"${hex(nonce.toLong())}",""" +
                                """"transactionIndex":"0x1","value":"0x0"}"""
                        }
                    """{"number":"${hex(
                        block,
                    )}","timestamp":"${hex(1_760_000_000L + block)}","hash":"${blockHash(block)}","transactions":[""" +
                        """{"hash":"${h(999)}","from":"$other","to":"$me","nonce":"0x5","transactionIndex":"0x0","value":"0x0"}$mine]}"""
                }
                "alchemy_getAssetTransfers" -> {
                    transferRequests++
                    val p = params[0].jsonObject
                    val from =
                        p["fromBlock"]!!
                            .jsonPrimitive.content
                            .removePrefix("0x")
                            .toLong(16)
                    val to = p["toBlock"]!!.jsonPrimitive.content.let { if (it == "latest") latest else it.removePrefix("0x").toLong(16) }
                    val start = p["pageKey"]?.jsonPrimitive?.content?.toInt() ?: 0
                    val matching =
                        transfers
                            .filter { it.block in from..to }
                            .filter { t ->
                                (p["fromAddress"]?.jsonPrimitive?.content == t.from) || (p["toAddress"]?.jsonPrimitive?.content == t.to)
                            }.sortedBy { it.block }
                    val size = pageSize ?: matching.size.coerceAtLeast(1)
                    val listed =
                        matching.drop(start).take(size).joinToString(",") { t ->
                            val erc20 = t.contract != null
                            """{"blockNum":"${hex(
                                t.block,
                            )}","uniqueId":"${h(t.n)}:${if (erc20) "log:3" else "external"}","hash":"${h(t.n)}",""" +
                                """"from":"${t.from}","to":"${t.to}","value":1.0,"asset":"${if (erc20) "USDT0" else "ETH"}",""" +
                                """"category":"${if (erc20) "erc20" else "external"}","rawContract":{"value":"${hex(t.value)}",""" +
                                """"address":${if (erc20) "\"${t.contract}\"" else "null"},""" +
                                """"decimal":${if (erc20) listedDecimals?.let { "\"$it\"" } ?: "null" else "\"0x12\""}},""" +
                                """"metadata":null}"""
                        }
                    val next = if (start + size < matching.size) ""","pageKey":"${start + size}"""" else ""
                    if (transferRequests == reorgAfter) {
                        chainVersion = "e"
                        transfers[0] = Transfer(9, 6_000_001, HyperEvm.HYPE_SYSTEM, me, hype * BigInteger.valueOf(5))
                    }
                    """{"transfers":[$listed]$next}"""
                }
                else -> error("Unexpected ${call["method"]}")
            }
        }

        private fun batched(call: JsonObject): String? {
            val params = call["params"]!!.jsonArray
            return when (call["method"]!!.jsonPrimitive.content) {
                "eth_getBlockByNumber" -> {
                    val block =
                        params[0]
                            .jsonPrimitive.content
                            .removePrefix("0x")
                            .toLong(16)
                    """{"number":"${hex(block)}","timestamp":"${hex(1_760_000_000L + block)}","hash":"${blockHash(block)}"}"""
                }
                "eth_getTransactionReceipt" -> {
                    if (failReceipts) return null
                    val hash = params[0].jsonPrimitive.content
                    val mine = sent.any { it.first == hash }
                    val block = blocks[hash] ?: requireNotNull(saturatedBlock)
                    """{"transactionHash":"$hash","from":"${if (mine) me else other}","blockNumber":"${hex(block)}",""" +
                        """"blockHash":"${blockHash(block)}","transactionIndex":"0x1","status":"${if (hash == h(6)) "0x0" else "0x1"}",""" +
                        """"gasUsed":"${if (mine) "0x64" else "0x0"}","effectiveGasPrice":"0x1"}"""
                }
                "eth_getTransactionByHash" -> {
                    val hash = params[0].jsonPrimitive.content
                    """{"hash":"$hash","nonce":"${hex(sent.indexOfFirst { it.first == hash }.toLong())}"}"""
                }
                "eth_getBalance" -> {
                    assertEquals(hex(latest), params[1].jsonPrimitive.content)
                    when {
                        failBalances -> null
                        emptyNative -> "\"0x\""
                        else -> "\"${hex(nativeBalance)}\""
                    }
                }
                "eth_call" -> {
                    assertEquals(hex(latest), params[1].jsonPrimitive.content)
                    val target = params[0].jsonObject["to"]!!.jsonPrimitive.content
                    val data = params[0].jsonObject["data"]!!.jsonPrimitive.content
                    val amount =
                        when {
                            data == "0x313ce567" -> if (target == bare) BigInteger.valueOf(8) else contractDecimals
                            target == failToken -> null
                            target == airdrop && emptyAirdrop -> return "\"0x\""
                            target == airdrop -> airdropBalance
                            target == bare -> BigInteger.valueOf(123_456_789)
                            else -> BigInteger.valueOf(50_000_000)
                        }
                    amount?.let { "\"0x${it.toString(16).padStart(64, '0')}\"" }
                }
                else -> error("Unexpected ${call["method"]}")
            }
        }

        fun system(body: String): String {
            systemRequests += body
            return Json
                .parseToJsonElement(body)
                .jsonArray
                .mapIndexed { index, call ->
                    val block =
                        call.jsonObject["params"]!!
                            .jsonArray[0]
                            .jsonPrimitive.content
                            .removePrefix("0x")
                            .toLong(16)
                    val txs =
                        when (block) {
                            6_000_001L -> """[{"from":"${HyperEvm.HYPE_SYSTEM}","to":"$me","value":"${hex(
                                hype * BigInteger.valueOf(5),
                            )}","input":"0x"}]"""
                            6_000_002L ->
                                """[{"from":"$tokenSystem","to":"$token","value":"0x0","input":"0xa9059cbb${me.drop(
                                    2,
                                ).padStart(64, '0')}""" +
                                    """${BigInteger.valueOf(100_000_000).toString(16).padStart(64, '0')}"}]"""
                            else -> "[]"
                        }
                    """{"jsonrpc":"2.0","id":$index,"result":$txs}"""
                }.joinToString(",", "[", "]")
        }

        private fun entry(
            n: Int,
            block: Long,
            from: String,
            to: String,
            value: BigInteger,
            trace: String,
            error: String,
        ) = """{"blockNumber":"$block","timeStamp":"${1_760_000_000L + block}","hash":"${h(n)}","from":"$from","to":"$to",""" +
            """"value":"$value","contractAddress":"","input":"","type":"call","gas":"0","gasUsed":"0","traceId":"$trace",""" +
            """"isError":"$error","errCode":""}"""

        fun etherscan(query: String): String {
            assertTrue(Etherscan.allowed(query))
            val from = Regex("startblock=(\\d+)").find(query)!!.groupValues[1].toLong()
            val to = Regex("endblock=(\\d+)").find(query)!!.groupValues[1].toLong()
            etherscanWindows += from to to
            etherscanAnswer?.let { return it }
            saturatedBlock?.takeIf { it in from..to }?.let { block ->
                val many =
                    (0 until Etherscan.MAX_RESULTS).joinToString(",") { entry(5000 + it, block, router, me, BigInteger.ONE, "0_$it", "0") }
                return """{"status":"1","message":"OK","result":[$many]}"""
            }
            val entries =
                listOfNotNull(
                    if (paymentExists) payment to entry(7, payment, router, me, hype * BigInteger.TWO, "0_1", "0") else null,
                    // A reverted call moved nothing, and a top-level call duplicates the transfer Alchemy lists.
                    payment to entry(8, payment, router, me, BigInteger.valueOf(9), "0_1", "1"),
                    7_000_000L to entry(3, 7_000_000, me, other, hype, "0", "0"),
                ).filter { it.first in from..to }.map { it.second }
            return if (entries.isEmpty()) {
                """{"status":"0","message":"No transactions found","result":[]}"""
            } else {
                """{"status":"1","message":"OK","result":[${entries.joinToString(",")}]}"""
            }
        }
    }

    private fun setUp(db: BundledSqliteDatabase): PortfolioApplication {
        val app = PortfolioApplication(db) { 1_800_000_000_000L }
        app.snapshot()
        app.accounts.saveOwner(Owner(OwnerId("owner"), "Owner"))
        app.accounts.saveAccountAndTarget(
            Account(AccountId("evm"), OwnerId("owner"), "EVM", AccountKind.WALLET),
            TrackingTarget(TrackingTargetId("evm"), AccountId("evm"), TargetIdentity(EVM_FAMILY, "address", me), TargetRole.LEAF, "EVM"),
        )
        app.evm.setConsent(true)
        app.evm.addChains(me, listOf(HyperEvm.CHAIN))
        app.evm.recordDiscovery(me)
        return app
    }

    /** What the portfolio holds of [asset]: the balance read from the chain where one was recorded. */
    private fun held(
        app: PortfolioApplication,
        asset: String,
    ): ExactInteger =
        app
            .snapshot()
            .balances.quantities
            .filterKeys { it.asset == AssetId(asset) }
            .values
            .fold(ExactInteger.ZERO) { a, b -> a + b }

    private fun confirmed(app: PortfolioApplication) =
        app
            .snapshot(ActivityFilter(account = AccountId("evm"), limit = 500))
            .activities
            .map { it.activity }
            .filter { it.status == io.valroot.core.ledger.ActivityStatus.CONFIRMED }

    /** What the history adds up to in HYPE, without the balances read from the chain. */
    private fun history(app: PortfolioApplication): ExactInteger =
        confirmed(app)
            .flatMap { it.movements }
            .filter { it.amount.assetId == AssetId("eip155:999/native") }
            .fold(ExactInteger.ZERO) { a, b -> a + b.amount.atomicUnits }

    private fun activityIds(app: PortfolioApplication) = confirmed(app).map { it.id.value }

    private fun state(app: PortfolioApplication) = app.evm.chainStates(me).single { it.chainId == HyperEvm.CHAIN }

    @Test
    fun alchemyAloneReportsMissingContractPaymentsAndEtherscanImportsThemOnce() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val fake = Fake()
            val alchemyOnly = EvmConnector(fake::post, HyperEvmSources(fake::system))
            assertEquals(listOf(JobState.COMPLETED), alchemyOnly.refresh(app, SourceRefreshOptions()).jobs)
            // Credits and sends, the failed approval's fee from its receipt (found by nonce), each fee counted once.
            assertEquals(units(hype * BigInteger.valueOf(5) - BigInteger.valueOf(300)), history(app))
            assertTrue(activityIds(app).any { it.startsWith("eip155:999:${h(6)}") })
            val coverage = state(app).coverage.orEmpty()
            assertTrue(HyperEvmSync.CONTRACT_NOTE in coverage, coverage)
            assertTrue("1 transfer from HyperCore was not found" in coverage, coverage)
            // The difference is reported, never filled; the portfolio shows what the chain holds, tokens included.
            assertTrue(state(app).balanceDifference.orEmpty().contains("eip155:999/native"))
            assertFalse(activityIds(app).any { it.startsWith("eip155:999:${h(7)}") })
            assertEquals(units(fake.nativeBalance), held(app, "eip155:999/native"))
            assertEquals(units(hype * BigInteger.valueOf(3)), held(app, "eip155:999/erc20:$airdrop"))
            // HyperEVM's RPC is asked for block numbers only.
            assertTrue(fake.systemRequests.isNotEmpty() && fake.systemRequests.none { me.drop(2) in it })

            val withEtherscan = EvmConnector(fake::post, HyperEvmSources(fake::system, fake::etherscan))
            withEtherscan.refresh(app, SourceRefreshOptions())
            withEtherscan.refresh(app, SourceRefreshOptions())
            assertEquals(1, activityIds(app).count { it.startsWith("eip155:999:${h(7)}") })
            assertFalse(activityIds(app).any { it.startsWith("eip155:999:${h(8)}") })
            assertEquals(units(fake.nativeBalance), history(app))
            assertNull(state(app).balanceDifference)
            assertFalse(HyperEvmSync.CONTRACT_NOTE in state(app).coverage.orEmpty(), state(app).coverage)
        }
    }

    @Test
    fun unavailableTokenDecimalsAreRetriedAndATokenStatingNoneIsLeftOutOfHistory() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val fake = Fake().apply { listedDecimals = null }
            val connector = EvmConnector(fake::post, HyperEvmSources(fake::system))
            connector.refresh(app, SourceRefreshOptions())
            assertTrue(state(app).error?.contains("Token decimals not available") == true)
            assertFalse(activityIds(app).any { it.startsWith("eip155:999:${h(2)}") })
            // A reverting decimals() never resolves: the token is left out and the rest of the history is applied.
            fake.revertDecimals = true
            connector.refresh(app, SourceRefreshOptions())
            assertNull(state(app).error)
            assertTrue("1 token without stated precision is left out of history" in state(app).coverage.orEmpty())
            assertFalse(activityIds(app).any { it.startsWith("eip155:999:${h(2)}") })
            assertTrue(activityIds(app).any { it.startsWith("eip155:999:${h(3)}") })
            val asset = AssetId("eip155:999/erc20:$token")
            val market = MarketRepository(db)
            assertNull(market.metadataAt(asset, Long.MAX_VALUE))
            // An existing zero-precision registration is corrected without changing atomic token amounts.
            market.registerAsset(
                AssetDefinition(asset, AssetIdentity(AssetKind.TOKEN, evmNetwork(999), token)),
                AssetMetadata("USDT0", "USDT0", 0, 0),
            )

            fake.contractDecimals = BigInteger.valueOf(6)
            connector.refresh(app, SourceRefreshOptions())
            assertNull(state(app).error)
            assertFalse("precision" in state(app).coverage.orEmpty())
            assertEquals(6, market.metadataAt(asset, Long.MAX_VALUE)?.decimals)
            assertTrue(activityIds(app).any { it.startsWith("eip155:999:${h(2)}") })
        }
    }

    @Test
    fun tokenDecimalsAlchemyLeavesOutAreReadFromTheContract() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val fake = Fake()
            fake.listedDecimals = null
            fake.contractDecimals = BigInteger.valueOf(6)
            val connector = EvmConnector(fake::post, HyperEvmSources(fake::system))
            assertEquals(listOf(JobState.COMPLETED), connector.refresh(app, SourceRefreshOptions()).jobs)
            assertNull(state(app).error)
            // The traded token's transfers were listed without decimals; its asset has the contract's.
            assertEquals(
                6,
                io.valroot.core.market
                    .MarketRepository(db)
                    .metadataAt(
                        io.valroot.core.model
                            .AssetId("eip155:999/erc20:$token"),
                        Long.MAX_VALUE,
                    )?.decimals,
            )
            assertTrue(activityIds(app).any { it.startsWith("eip155:999:${h(2)}") })
        }
    }

    @Test
    fun reportedHoldingsAgreeAcrossCurrentViewsWithoutTurningMissingHistoryIntoGains() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val fake = Fake()
            val alchemyOnly = EvmConnector(fake::post, HyperEvmSources(fake::system))
            alchemyOnly.refresh(app, SourceRefreshOptions())

            val account = AccountId("evm")
            val asset = EvmAssets.native(HyperEvm.CHAIN)
            val key = BalanceKey(account, asset)
            val current = app.analytics.evaluationTimeMillis()
            val past = current - 86_400_000L
            val observed = units(fake.nativeBalance)
            val recorded = history(app)
            val currency = app.snapshot().currency
            listOf(past, current).forEach { at ->
                app.prices.recordManual(PriceObservation("hype-$at", Price(asset, currency, ExactDecimal.parse("20")), null, at, at, true))
            }

            fun quantity(values: List<AssetValuation>) = values.single { it.asset == asset }.amount.atomicUnits

            assertEquals(observed, app.snapshot().balances.quantities[key])
            assertTrue(key in app.snapshot().balances.reportedBalanceDifferences)
            assertEquals(observed, quantity(app.analytics.history(current)))
            assertEquals(recorded, quantity(app.analytics.history(past)))
            val (earlier, present) = app.analytics.historySeries(listOf(past, current))
            assertEquals(recorded, quantity(earlier.valuations))
            assertTrue(earlier.reportedBalanceDifferences.isEmpty() && earlier.recordedValuations.isEmpty())
            assertEquals(observed to recorded, quantity(present.valuations) to quantity(present.recordedValuations))
            assertEquals(setOf(key), present.reportedBalanceDifferences)
            val report = app.analytics.report(current)
            assertEquals(setOf(key), report.reportedBalanceDifferences)
            assertEquals(observed, quantity(report.allocation))
            assertEquals(observed, quantity(report.accounts.single { it.account == account }.valuations))
            assertEquals(
                observed,
                quantity(
                    app.analytics
                        .accountOverview()
                        .single { it.account.id == account }
                        .holdings,
                ),
            )

            val measurement = app.analytics.moneyWeightedReturn(null, past, current)
            assertEquals(1, measurement.incompleteHistoryAssets)
            assertEquals(0, measurement.flowCount)
            assertNull(measurement.periodReturn)
            assertNull(measurement.gain)
            assertNull(measurement.endValue)
            assertEquals(recorded, history(app))

            EvmConnector(fake::post, HyperEvmSources(fake::system, fake::etherscan)).refresh(app, SourceRefreshOptions())
            assertTrue(
                app.analytics
                    .report(current)
                    .reportedBalanceDifferences
                    .isEmpty(),
            )
            val restored = app.analytics.moneyWeightedReturn(null, past, current)
            assertEquals(0, restored.incompleteHistoryAssets)
            assertEquals(0, restored.gain?.compareTo(ExactDecimal.parse("0")))
        }
    }

    @Test
    fun aReorganisationDropsOrphanedPaymentsAndNonceResults() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val fake = Fake()
            val connector = EvmConnector(fake::post, HyperEvmSources(fake::system, fake::etherscan))
            connector.refresh(app, SourceRefreshOptions())
            assertTrue(activityIds(app).any { it.startsWith("eip155:999:${h(7)}") })
            assertTrue(activityIds(app).any { it.startsWith("eip155:999:${h(6)}") })
            // The chain is reorganised: the contract payment and the failed approval are no longer on it.
            fake.chainVersion = "e"
            fake.paymentExists = false
            fake.sent.removeAt(2)
            fake.nativeBalance = hype * BigInteger.valueOf(5) - BigInteger.valueOf(200)
            fake.etherscanWindows.clear()
            connector.refresh(app, SourceRefreshOptions())
            assertFalse(activityIds(app).any { it.startsWith("eip155:999:${h(7)}") })
            assertFalse(activityIds(app).any { it.startsWith("eip155:999:${h(6)}") })
            // Etherscan is read again from the start, so a replacement payment cannot be skipped.
            assertEquals(0L, fake.etherscanWindows.first().first)
            assertEquals(units(fake.nativeBalance), history(app))
            assertNull(state(app).balanceDifference)
        }
    }

    @Test
    fun pagesAreSavedWithProgressSoABudgetStopResumesWithoutRepeatingThem() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val fake = Fake().apply { pageSize = 1 }
            val connector = EvmConnector(fake::post, HyperEvmSources(fake::system))
            HyperEvmSync(connector, fake::post, fake::system, maxRequests = 9).refresh(app, AccountId("evm"), me, force = false)
            val saved =
                app.evm
                    .recovered()
                    .items(me, HyperEvm.CHAIN, HyperEvmSync.TRANSFER)
                    .size
            assertTrue(saved in 1..4, "$saved")
            assertTrue(
                app.evm
                    .recovered()
                    .items(me, HyperEvm.CHAIN, HyperEvmSync.PROGRESS)
                    .isNotEmpty(),
            )
            assertTrue(HyperEvmSync.STILL_READING in state(app).coverage.orEmpty())
            connector.refresh(app, SourceRefreshOptions())
            assertEquals(
                5,
                app.evm
                    .recovered()
                    .items(me, HyperEvm.CHAIN, HyperEvmSync.TRANSFER)
                    .size,
            )
            assertEquals(units(hype * BigInteger.valueOf(5) - BigInteger.valueOf(300)), history(app))
        }
    }

    @Test
    fun theBlockAPageStoppedInIsSavedOnlyOnceCompleteSoItsReorganisationLeavesNoOrphan() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val fake = Fake().apply { pageSize = 1 }
            val connector = EvmConnector(fake::post, HyperEvmSources(fake::system))
            // The read stops after the first page of the range holding block 6,000,001: that block is not complete.
            HyperEvmSync(connector, fake::post, fake::system, maxRequests = 6).refresh(app, AccountId("evm"), me, force = false)
            assertFalse(h(1) + ":external" in app.evm.recovered().items(me, HyperEvm.CHAIN, HyperEvmSync.TRANSFER))
            // Block 6,000,001 is reorganised: its credit is replaced; the blocks before it are unchanged.
            fake.transfers[0] = Transfer(9, 6_000_001, HyperEvm.HYPE_SYSTEM, me, hype * BigInteger.valueOf(5))
            connector.refresh(app, SourceRefreshOptions())
            val saved = app.evm.recovered().items(me, HyperEvm.CHAIN, HyperEvmSync.TRANSFER)
            assertFalse(h(1) + ":external" in saved)
            assertTrue(h(9) + ":external" in saved)
            assertFalse(activityIds(app).any { it.startsWith("eip155:999:${h(1)}") })
        }
    }

    @Test
    fun currentBalancesDoNotWaitForHistoryAndKeepTokensTheyCannotRead() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val fake = Fake()
            val connector = EvmConnector(fake::post, HyperEvmSources(fake::system))
            // Too few requests to reach any history: balances are still read and shown, and the check is pending.
            HyperEvmSync(connector, fake::post, fake::system, maxRequests = 2).refresh(app, AccountId("evm"), me, force = false)
            assertEquals(units(fake.nativeBalance), held(app, "eip155:999/native"))
            assertTrue(state(app).balancePending)
            // A token Alchemy knows no decimals for is read from its contract.
            assertEquals(units(BigInteger.valueOf(123_456_789)), held(app, "eip155:999/erc20:$bare"))
            connector.refresh(app, SourceRefreshOptions())
            assertEquals(units(hype * BigInteger.valueOf(3)), held(app, "eip155:999/erc20:$airdrop"))
            // A balance that cannot be read keeps the last amount and leaves the check pending, never a match.
            fake.failToken = airdrop
            connector.refresh(app, SourceRefreshOptions())
            assertEquals(units(hype * BigInteger.valueOf(3)), held(app, "eip155:999/erc20:$airdrop"))
            assertTrue(state(app).balancePending)
        }
    }

    @Test
    fun transfersAnEarlierVersionSavedBeyondTheCheckpointAreDropped() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val fake = Fake().apply { pageSize = 1 }
            val connector = EvmConnector(fake::post, HyperEvmSources(fake::system))
            HyperEvmSync(connector, fake::post, fake::system, maxRequests = 9).refresh(app, AccountId("evm"), me, force = false)
            val checkpoint =
                app.evm
                    .recovered()
                    .items(me, HyperEvm.CHAIN, HyperEvmSync.PROGRESS)
                    .getValue(HyperEvmSync.IN)
            assertTrue(checkpoint.startsWith("6000001|"), checkpoint)
            // An earlier version saved a transfer of the unfinished next block, which a reorganisation then removed.
            val orphan = h(42) + ":external"
            app.evm.recovered().saveItems(
                me,
                HyperEvm.CHAIN,
                HyperEvmSync.TRANSFER,
                mapOf(
                    orphan to
                        """{"blockNum":"${hex(6_000_002L)}","uniqueId":"$orphan","hash":"${h(42)}","from":"${HyperEvm.HYPE_SYSTEM}",""" +
                        """"to":"$me","value":1.0,"asset":"ETH","category":"external","rawContract":{"value":"${hex(hype)}",""" +
                        """"address":null,"decimal":"0x12"},"metadata":null}""",
                ),
            )
            connector.refresh(app, SourceRefreshOptions())
            assertFalse(orphan in app.evm.recovered().items(me, HyperEvm.CHAIN, HyperEvmSync.TRANSFER))
            assertFalse(activityIds(app).any { it.startsWith("eip155:999:${h(42)}") })
            assertEquals(units(hype * BigInteger.valueOf(5) - BigInteger.valueOf(300)), history(app))
        }
    }

    @Test
    fun aTokenLeavesTheHoldingsOnlyOnABalanceReadAsZero() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val fake = Fake()
            val connector = EvmConnector(fake::post, HyperEvmSources(fake::system))
            connector.refresh(app, SourceRefreshOptions())
            assertEquals(units(hype * BigInteger.valueOf(3)), held(app, "eip155:999/erc20:$airdrop"))
            // Alchemy no longer lists the token and its balance call answers nothing: the amount stays, pending.
            fake.hideAirdrop = true
            fake.emptyAirdrop = true
            connector.refresh(app, SourceRefreshOptions())
            assertEquals(units(hype * BigInteger.valueOf(3)), held(app, "eip155:999/erc20:$airdrop"))
            assertTrue(state(app).balancePending)
            // It is read again because it was recorded before, and a zero read removes it.
            fake.emptyAirdrop = false
            fake.airdropBalance = BigInteger.ZERO
            connector.refresh(app, SourceRefreshOptions())
            assertEquals(ExactInteger.ZERO, held(app, "eip155:999/erc20:$airdrop"))
        }
    }

    @Test
    fun aHistoryOrListingFailureStillReadsCurrentBalances() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val fake = Fake()
            val connector = EvmConnector(fake::post, HyperEvmSources(fake::system))
            connector.refresh(app, SourceRefreshOptions())
            // History fails (its receipts cannot be read): current balances are read all the same.
            fake.failReceipts = true
            fake.nativeBalance = hype * BigInteger.valueOf(9)
            assertEquals(listOf(JobState.FAILED), connector.refresh(app, SourceRefreshOptions()).jobs)
            assertEquals(units(fake.nativeBalance), held(app, "eip155:999/native"))
            fake.failReceipts = false
            fake.failListing = true
            fake.nativeBalance = hype * BigInteger.valueOf(11)
            assertEquals(listOf(JobState.COMPLETED), connector.refresh(app, SourceRefreshOptions()).jobs)
            assertEquals(units(fake.nativeBalance), held(app, "eip155:999/native"))
            assertTrue(state(app).balancePending)
            assertEquals(units(hype * BigInteger.valueOf(3)), held(app, "eip155:999/erc20:$airdrop"))
        }
    }

    @Test
    fun aReorganisationDuringARefreshSavesNothingFromTheOldFork() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            // The second transfer request is answered from the old fork, and the chain changes right after it.
            val fake = Fake().apply { reorgAfter = 2 }
            val connector = EvmConnector(fake::post, HyperEvmSources(fake::system))
            assertEquals(listOf(JobState.FAILED), connector.refresh(app, SourceRefreshOptions()).jobs)
            assertFalse(h(1) + ":external" in app.evm.recovered().items(me, HyperEvm.CHAIN, HyperEvmSync.TRANSFER))
            assertEquals(listOf(JobState.COMPLETED), connector.refresh(app, SourceRefreshOptions()).jobs)
            val saved = app.evm.recovered().items(me, HyperEvm.CHAIN, HyperEvmSync.TRANSFER)
            assertFalse(h(1) + ":external" in saved)
            assertTrue(h(9) + ":external" in saved)
            assertFalse(activityIds(app).any { it.startsWith("eip155:999:${h(1)}") })
        }
    }

    @Test
    fun anEmptyHypeBalanceLeavesTheCheckPending() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val fake = Fake().apply { emptyNative = true }
            val connector = EvmConnector(fake::post, HyperEvmSources(fake::system))
            assertEquals(listOf(JobState.COMPLETED), connector.refresh(app, SourceRefreshOptions()).jobs)
            assertTrue(state(app).balancePending)
        }
    }

    @Test
    fun aPendingBalanceCheckIsNeitherAMatchNorTheOldDifference() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val fake = Fake()
            val connector = EvmConnector(fake::post, HyperEvmSources(fake::system))
            connector.refresh(app, SourceRefreshOptions())
            assertTrue(state(app).balanceDifference != null && !state(app).balancePending)
            fake.failBalances = true
            assertEquals(listOf(JobState.COMPLETED), connector.refresh(app, SourceRefreshOptions()).jobs)
            assertTrue(state(app).balancePending)
        }
    }

    @Test
    fun aBlockEtherscanCannotListInFullStaysAGap() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val fake = Fake().apply { saturatedBlock = 11_000_000L }
            val connector = EvmConnector(fake::post, HyperEvmSources(fake::system, fake::etherscan))
            connector.refresh(app, SourceRefreshOptions())
            connector.refresh(app, SourceRefreshOptions())
            val coverage = state(app).coverage.orEmpty()
            assertTrue("in 1 block could not all be read from Etherscan" in coverage, coverage)
            assertEquals(
                latest.toString(),
                app.evm.recovered().items(me, HyperEvm.CHAIN, HyperEvmSync.INTERNAL_PROGRESS)[HyperEvmSync.INTERNAL_STREAM],
            )
        }
    }

    @Test
    fun aRefusedEtherscanPlanLeavesAlchemyHistoryAndPartialCoverage() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val fake = Fake()
            fake.etherscanAnswer =
                """{"status":"0","message":"NOTOK","result":"Free API access is not supported for this chain. Please upgrade your api plan"}"""
            val connector = EvmConnector(fake::post, HyperEvmSources(fake::system, fake::etherscan))
            assertEquals(listOf(JobState.COMPLETED), connector.refresh(app, SourceRefreshOptions()).jobs)
            assertTrue(activityIds(app).any { it.startsWith("eip155:999:${h(3)}") })
            assertTrue("The Etherscan plan does not include HyperEVM" in state(app).coverage.orEmpty(), state(app).coverage)
        }
    }

    @Test
    fun systemAddressesAndCreditsAreRecognised() {
        assertTrue(HyperEvm.isSystem(HyperEvm.HYPE_SYSTEM))
        assertTrue(HyperEvm.isSystem(tokenSystem))
        assertFalse(HyperEvm.isSystem(me))
        assertFalse(HyperEvm.isSystem("0x21000000000000000000000000000000000000c8"))
        assertTrue(Etherscan.allowed(Etherscan.internalQuery(me, 0, 10)))
        assertFalse(Etherscan.allowed(Etherscan.internalQuery(me, 0, 10).replace("txlistinternal", "txlist")))
    }
}
