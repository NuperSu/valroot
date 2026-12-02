package io.valroot.core.application

import io.valroot.core.accounting.TreatmentRepository
import io.valroot.core.alerts.NotificationRepository
import io.valroot.core.bitcoin.BITCOIN_ASSET
import io.valroot.core.bitcoin.BitcoinGraphRepository
import io.valroot.core.bitcoin.BitcoinScanStage
import io.valroot.core.connectors.HistoryFetcher
import io.valroot.core.connectors.HistoryPage
import io.valroot.core.connectors.HistoryRequest
import io.valroot.core.evm.EvmChainRepository
import io.valroot.core.evm.EvmRecoveredRepository
import io.valroot.core.exchange.ExchangeCoinRepository
import io.valroot.core.exchange.ExchangeSyncRepository
import io.valroot.core.holdings.HoldingsRepository
import io.valroot.core.ledger.ActivityRepository
import io.valroot.core.market.AssetLinkRepository
import io.valroot.core.market.MarketFeedRepository
import io.valroot.core.market.MarketRepository
import io.valroot.core.model.AssetId
import io.valroot.core.model.ExactDecimal
import io.valroot.core.reconcile.AmountScale
import io.valroot.core.reconcile.EffectiveLedger
import io.valroot.core.reconcile.OverlayRepository
import io.valroot.core.storage.OwnershipRepository
import io.valroot.core.storage.SqliteDatabase
import io.valroot.core.storage.Store

/**
 * State shared by the services of one [PortfolioApplication]: the database, the clock, the repositories, the
 * replayed ledger with its holdings projection, and the application settings table.
 *
 * Reports can reuse a ledger replay at the current [LedgerRevision]. Snapshot and holdings reads use bounded pages.
 * A database stamp keeps the materialized holdings in step with the ledger revision and evaluation time on every
 * connection. Reads that combine several queries run in one read transaction through [consistentRead].
 */
internal class AppContext(
    val db: SqliteDatabase,
    val now: () -> Long,
    verify: io.valroot.core.storage.StorageCheck,
) {
    internal lateinit var app: PortfolioApplication
    val store = Store(db, verify)
    val ownership = OwnershipRepository(db)
    val activities = ActivityRepository(db)
    val overlays = OverlayRepository(db)
    val boundedLedger = BoundedActivityLedger(db, activities, overlays)
    val marketFeeds = MarketFeedRepository(db)
    val secrets = SecretSettings(marketFeeds)
    val holdings = HoldingsRepository(db)
    val market = MarketRepository(db)
    val treatments = TreatmentRepository(db)
    val notifications = NotificationRepository(db)
    val csvImports = CsvImportRepository(db)
    val ledgerLiveTransactions =
        io.valroot.core.imports
            .LedgerLiveTransactions(db)
    private var cachedLedgerLiveTransactions: Map<io.valroot.core.model.ActivityId, String>? = null
    val evmChains = EvmChainRepository(db)
    val evmRecovered = EvmRecoveredRepository(db)
    val solanaRepository =
        io.valroot.core.solana
            .SolanaRepository(db)
    val solanaCoverage =
        io.valroot.core.solana
            .SolanaValuationCoverage(db)
    val solanaCheckpoints =
        io.valroot.core.solana
            .SolanaReplayCheckpoints(db)
    val assetLinks = AssetLinkRepository(db)
    val exchangeCoins = ExchangeCoinRepository(db)
    val exchangeSync = ExchangeSyncRepository(db)
    val futures =
        io.valroot.core.futures
            .FuturesRepository(db)
    val bitcoinStage = BitcoinScanStage(db, store, activities)
    val bitcoinGraph = BitcoinGraphRepository(db)
    private var cachedLedger: EffectiveLedger? = null
    private var ledgerRevision = Long.MIN_VALUE

    init {
        LedgerRevision.install(db)
    }

    /**
     * Current balances: history's quantities, with balances read directly in place of them where a source reports
     * current balances independently of history ([REPORTED_BALANCE_PROVIDERS]).
     */
    fun currentHoldings(
        coverage: io.valroot.core.holdings.BalanceCoverage,
        at: Long,
    ): io.valroot.core.holdings.BalanceView = withReportedHoldings(holdings.current(coverage, at))

    fun withReportedHoldings(view: io.valroot.core.holdings.BalanceView): io.valroot.core.holdings.BalanceView =
        holdings.withReported(view, REPORTED_BALANCE_PROVIDERS)

    /**
     * Rebuild when a write from any connection or the clock changes which confirmed activities have happened. The
     * rebuild holds the write lock, so the projection it writes matches the ledger revision it records.
     */
    fun ensureCurrentHoldings(at: Long) {
        if (holdingsCurrent(at)) return
        db.transaction {
            if (holdingsCurrent(at)) return@transaction
            val revision = LedgerRevision.current(db)
            var next: Long? = null
            boundedLedger.withActivities { pages, _, _ ->
                holdings.refreshStream(
                    pages.flatten().map { it.activity }.filter { activity ->
                        val occurred = activity.occurredAtEpochMillis
                        if (occurred > at) next = minOf(next ?: occurred, occurred)
                        occurred <= at
                    },
                )
            }
            db.execute(
                "INSERT INTO holdings_projection_state VALUES (1, ?, ?, ?)",
                listOf(revision.toString(), at.toString(), next?.toString()),
            )
        }
    }

    private fun holdingsCurrent(at: Long): Boolean =
        db
            .query(
                "SELECT 1 FROM holdings_projection_state p JOIN ledger_revision r ON p.revision=r.value " +
                    "WHERE p.as_of<=? AND (p.next_at IS NULL OR p.next_at>?)",
                listOf(at.toString(), at.toString()),
            ).isNotEmpty()

    /** The replayed ledger at the current [LedgerRevision], replayed in one read transaction when that changed. */
    fun ledger(): EffectiveLedger {
        cachedLedger?.let { cached -> if (LedgerRevision.current(db) == ledgerRevision) return cached }
        return db.readTransaction {
            val revision = LedgerRevision.current(db)
            cachedLedger?.takeIf { revision == ledgerRevision } ?: run {
                cachedLedgerLiveTransactions = null
                val exchange = exchangeSync.transfers()
                overlays.replayForLedger(activities.current(), amountScale()) { transactionOf(it, exchange) }.also {
                    cachedLedger = it
                    ledgerRevision = revision
                }
            }
        }
    }

    /**
     * Runs [read] in one read transaction, so the queries it combines see one state of the database even while another
     * connection commits. The holdings projection is brought up to date first, so the read normally writes nothing.
     */
    fun <T> consistentRead(read: () -> T): T = consistentRead(now(), read)

    fun <T> consistentRead(
        at: Long,
        read: () -> T,
    ): T {
        ensureCurrentHoldings(at)
        // A connection can commit between the refresh and this read. Check the same database state the callback sees.
        db.readTransaction { if (holdingsCurrent(at)) Result.success(read()) else null }?.let { return it.getOrThrow() }
        return db.transaction {
            ensureCurrentHoldings(at)
            read()
        }
    }

    /**
     * The on-chain transaction behind an activity: its own for Bitcoin, EVM and Solana, the exchange's record for
     * exchanges. IDs include a resolved chain and are normalized by [io.valroot.core.model.TransactionIds], so hex compares in any case and Solana's
     * Base58 signatures keep theirs.
     */
    fun transactionOf(
        activity: io.valroot.core.ledger.Activity,
        exchange: Map<io.valroot.core.model.ActivityId, io.valroot.core.exchange.ExchangeTransfer>,
    ): String? {
        val id = activity.id.value
        val transfer = exchange[activity.id]
        if (transfer != null) {
            return io.valroot.core.model.TransactionChains
                .identity(transfer.chain, transfer.txId)
        }
        return when {
            id.startsWith("bitcoin:") ->
                io.valroot.core.model.TransactionChains
                    .identity("bitcoin:mainnet", id.removePrefix("bitcoin:"))
            id.startsWith("eip155:") -> {
                val parts = id.split(':')
                parts.getOrNull(2)?.takeIf { it.startsWith("0x") }?.let {
                    io.valroot.core.model.TransactionChains
                        .identity(parts.take(2).joinToString(":"), it)
                }
            }
            id.startsWith(io.valroot.core.imports.LedgerLive.ID_PREFIX) ->
                (cachedLedgerLiveTransactions ?: ledgerLiveTransactions.all().also { cachedLedgerLiveTransactions = it })[activity.id]
            id.startsWith(io.valroot.core.solana.SolanaIds.TRANSACTION_PREFIX) ->
                io.valroot.core.solana.SolanaIds
                    .signatureOf(
                        id,
                    )?.let {
                        io.valroot.core.model.TransactionChains
                            .identity("solana:mainnet", it)
                    }
            else -> null
        }
    }

    /**
     * Amounts of one CoinGecko coin in any asset compare as decimals, so an exchange withdrawal can be linked to its
     * arrival as a token. Assets without a coin or without known decimals compare only with themselves.
     */
    fun amountScale(): AmountScale {
        val links = assetLinks.links()
        val decimals = mutableMapOf<AssetId, Int?>()
        return AmountScale { amount ->
            val asset = amount.assetId
            val coin = links[asset] ?: if (asset == BITCOIN_ASSET) "bitcoin" else null
            val places = decimals.getOrPut(asset) { market.metadataAt(asset, Long.MAX_VALUE)?.decimals }
            if (coin == null || places == null) {
                asset.value to ExactDecimal(amount.atomicUnits, 0)
            } else {
                "coin:$coin" to ExactDecimal(amount.atomicUnits, places)
            }
        }
    }

    /** Forgets cached report inputs, as after a restore replaced what they were built from. */
    fun invalidate() {
        cachedLedger = null
        cachedLedgerLiveTransactions = null
        ledgerRevision = Long.MIN_VALUE
    }

    fun setting(key: String): String? = db.query("SELECT value FROM application_settings WHERE key=?", listOf(key)).singleOrNull()?.single()

    fun putSetting(
        key: String,
        value: String,
    ) = db.execute(
        "INSERT OR REPLACE INTO application_settings VALUES (?, ?)",
        listOf(key, value),
    )

    fun fetcher(block: (HistoryRequest) -> HistoryPage): HistoryFetcher =
        object : HistoryFetcher {
            override fun fetch(request: HistoryRequest): HistoryPage = block(request)
        }
}

/**
 * Base of the application's feature services. It exposes the shared [AppContext] under the names the services use and
 * reaches other services through [app].
 */
abstract class AppService internal constructor(
    private val ctx: AppContext,
) {
    protected val app: PortfolioApplication get() = ctx.app
    protected val db get() = ctx.db
    protected val now get() = ctx.now
    protected val store get() = ctx.store
    protected val ownership get() = ctx.ownership
    protected val activities get() = ctx.activities
    protected val overlays get() = ctx.overlays
    protected val marketFeeds get() = ctx.marketFeeds
    internal val secrets get() = ctx.secrets
    protected val holdings get() = ctx.holdings

    /** Current balances with independently reported ones in place; see [AppContext.currentHoldings]. */
    protected fun currentHoldings(
        coverage: io.valroot.core.holdings.BalanceCoverage,
        at: Long,
    ) = ctx.currentHoldings(coverage, at)

    protected val market get() = ctx.market
    protected val treatments get() = ctx.treatments
    protected val notifications get() = ctx.notifications
    internal val csvImports get() = ctx.csvImports
    internal val ledgerLiveTransactions get() = ctx.ledgerLiveTransactions
    protected val evmChains get() = ctx.evmChains
    protected val evmRecovered get() = ctx.evmRecovered
    protected val solanaRepository get() = ctx.solanaRepository
    internal val solanaCoverage get() = ctx.solanaCoverage
    internal val solanaCheckpoints get() = ctx.solanaCheckpoints
    protected val assetLinks get() = ctx.assetLinks
    protected val exchangeCoins get() = ctx.exchangeCoins
    protected val exchangeSync get() = ctx.exchangeSync
    internal val futuresRepository get() = ctx.futures
    protected val bitcoinStage get() = ctx.bitcoinStage
    protected val bitcoinGraph get() = ctx.bitcoinGraph

    protected fun ensureCurrentHoldings(at: Long) = ctx.ensureCurrentHoldings(at)

    protected fun ledger() = ctx.ledger()

    protected fun transactionOf(
        activity: io.valroot.core.ledger.Activity,
        exchange: Map<io.valroot.core.model.ActivityId, io.valroot.core.exchange.ExchangeTransfer>,
    ) = ctx.transactionOf(activity, exchange)

    protected fun amountScale() = ctx.amountScale()

    protected fun invalidate() = ctx.invalidate()

    /** See [AppContext.consistentRead]. */
    protected fun <T> consistentRead(read: () -> T): T = ctx.consistentRead(read)

    protected fun setting(key: String) = ctx.setting(key)

    protected fun putSetting(
        key: String,
        value: String,
    ) = ctx.putSetting(key, value)

    protected fun fetcher(block: (HistoryRequest) -> HistoryPage) = ctx.fetcher(block)
}

/** Sources whose latest reported balances stand for current holdings: HyperEVM chain reads and HyperCore accounts. */
internal val REPORTED_BALANCE_PROVIDERS =
    listOf(
        io.valroot.core.evm.HyperEvm.BALANCE_PROVIDER,
        io.valroot.core.exchange.hyperliquid.Hyperliquid.BALANCE_PROVIDER,
    )
