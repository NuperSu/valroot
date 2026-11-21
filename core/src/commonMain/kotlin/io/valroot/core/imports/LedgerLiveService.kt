package io.valroot.core.imports

import io.valroot.core.application.AppContext
import io.valroot.core.application.AppService
import io.valroot.core.application.CsvImportReceipt
import io.valroot.core.application.CsvReceiptRow
import io.valroot.core.application.CsvRowStatus
import io.valroot.core.evm.EVM_FAMILY
import io.valroot.core.exchange.ExchangeAssets
import io.valroot.core.ledger.Activity
import io.valroot.core.ledger.ActivityKind
import io.valroot.core.ledger.ActivityStatus
import io.valroot.core.ledger.Movement
import io.valroot.core.ledger.MovementRole
import io.valroot.core.market.AssetDefinition
import io.valroot.core.market.AssetIdentity
import io.valroot.core.market.AssetKind
import io.valroot.core.market.AssetMetadata
import io.valroot.core.model.AccountId
import io.valroot.core.model.ActivityId
import io.valroot.core.model.AssetId
import io.valroot.core.model.AtomicAmount
import io.valroot.core.model.EventId
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.OwnerId
import io.valroot.core.model.TransactionChains
import io.valroot.core.ownership.Account
import io.valroot.core.ownership.AccountKind
import io.valroot.core.ownership.Owner
import io.valroot.core.solana.SolanaIds
import io.valroot.core.storage.SqliteDatabase
import io.valroot.core.storage.sha256

/** What an import does with one Ledger operation. */
enum class LedgerLiveStatus {
    /** Saved as a new entry. */
    NEW,

    /** Undone before; saved again. */
    RESTORE,

    /** Saved by an earlier import of this or another export. */
    ALREADY_IMPORTED,

    /** The account's live sync already has this transaction. */
    ALREADY_SYNCED,

    /** A coin this operation moves has not been chosen yet. */
    NEEDS_COIN,

    /** The row cannot be read; [LedgerLiveOperation.message] says why. */
    INVALID,

    /** Nothing in the operation changes the account's balance (a zero-amount row). */
    NO_CHANGE,
}

/** One operation of a Ledger account: the rows it came from, its balance changes and what the import does with it. */
data class LedgerLiveOperation(
    val lines: List<Int>,
    val id: ActivityId,
    val atMillis: Long,
    val status: LedgerLiveStatus,
    val message: String?,
    val legs: List<LedgerLiveLeg>,
    /** The on-chain transaction, as [TransactionChains.identity] names it, when the chain is known. */
    val transaction: String?,
)

/** One Ledger account in an export and the Valroot account its operations go to. */
data class LedgerLiveAccount(
    val name: String,
    val family: LedgerFamily?,
    val key: String,
    /** The account rows go to: one that tracks the same address, or one an earlier import created; null creates one. */
    val target: AccountId?,
    val targetLabel: String?,
    /** True when [target] syncs the address live, so its transactions there are skipped. */
    val synced: Boolean,
    val operations: List<LedgerLiveOperation>,
) {
    fun count(status: LedgerLiveStatus) = operations.count { it.status == status }

    /**
     * Tickers whose balance, added up from this export's operations in time order, falls below zero: the export misses
     * amounts that arrived (staking rewards and returned stake on some chains, payments made by contracts). Only for a
     * local account; an account synced live has its own history.
     */
    val fallsBelowZero: List<String>
        get() {
            if (synced) return emptyList()
            val balances = mutableMapOf<String, ExactDecimal>()
            val short = linkedSetOf<String>()
            operations
                .filter { it.status != LedgerLiveStatus.INVALID && it.status != LedgerLiveStatus.NO_CHANGE }
                .sortedBy { it.atMillis }
                .forEach { operation ->
                    operation.legs.forEach { leg ->
                        val next = (balances[leg.ticker] ?: ExactDecimal.parse("0")) + leg.amount
                        balances[leg.ticker] = next
                        if (next.coefficient.sign < 0) short += leg.ticker
                    }
                }
            return short.toList()
        }

    val newLabel: String get() = "Ledger · $name"
}

/** An export read and checked against what Valroot holds; nothing is saved. */
data class LedgerLivePreview(
    val fileName: String,
    val fileHash: String,
    val accounts: List<LedgerLiveAccount>,
    /** Tickers with no coin yet, each with the CoinGecko coins that carry the symbol (ID and name). */
    val unresolved: Map<String, List<Pair<String, String>>>,
) {
    val importable: Int get() = accounts.sumOf { it.count(LedgerLiveStatus.NEW) + it.count(LedgerLiveStatus.RESTORE) }
}

/**
 * Imports Ledger Live operation exports (see [LedgerLive] and docs/ledger-live-import.md). Every Ledger account is
 * imported: into the Valroot account that tracks the same address, skipping transactions its live sync already has, or
 * into a local account named after it, which later imports reuse. Entries are manual activities with a receipt in the
 * CSV import history, so they can be undone like a CSV import.
 */
class LedgerLiveService internal constructor(
    ctx: AppContext,
) : AppService(ctx) {
    private val ledgerTransactions get() = ledgerLiveTransactions

    /** Reads [text] and checks every operation; saves nothing. */
    fun preview(
        fileName: String,
        text: String,
    ): LedgerLivePreview {
        val rows = LedgerLive.parse(text)
        val catalog = ownership.load()
        val tickers =
            rows
                .mapNotNull { row ->
                    LedgerLive.family(row.accountName)?.let { family ->
                        LedgerLive.cleanTicker(row.ticker).takeIf { it != family.ticker }
                    }
                }.toSet()
        val tokens = app.exchanges.knownAssets(EXCHANGE, tickers)
        val catalogCoins = marketFeeds.catalog()?.second
        val unresolved =
            (tickers - tokens.keys).sorted().associateWith { ticker ->
                catalogCoins?.coinsWithSymbol(ticker).orEmpty()
            }
        val exchangeTransfers = exchangeSync.transfers()
        val synced = mutableMapOf<AccountId, Set<String>>()

        fun syncedIn(account: AccountId): Set<String> =
            synced.getOrPut(account) {
                ledger()
                    .activities
                    .map { it.activity }
                    .filter { activity ->
                        !activity.id.value.startsWith(LedgerLive.ID_PREFIX) &&
                            activity.movements.any { it.accountId == account }
                    }.mapNotNull { transactionOf(it, exchangeTransfers) }
                    .toSet()
            }
        val accounts =
            rows
                .groupBy { it.accountName to it.accountKey }
                .map { (account, accountRows) ->
                    val (name, key) = account
                    val family = LedgerLive.family(name)
                    val tag = TAG_PREFIX + LedgerLive.accountKey(family?.name ?: name, key)
                    val tracked = family?.let { trackedAccount(catalog, it, key) }
                    val created = catalog.accounts.firstOrNull { tag in it.tags }
                    val target = tracked ?: created?.id
                    val skip = tracked?.let(::syncedIn).orEmpty()
                    val operations =
                        accountRows
                            .groupBy(LedgerLive::groupKey)
                            .map { (group, groupRows) ->
                                operation(family, name, key, group, groupRows, tokens, skip)
                            }.sortedBy { it.atMillis }
                    LedgerLiveAccount(
                        name,
                        family,
                        key,
                        target,
                        target?.let { id -> catalog.accounts.firstOrNull { it.id == id }?.label },
                        tracked != null,
                        operations,
                    )
                }.sortedBy { it.name }
        return LedgerLivePreview(fileName, sha256(text), accounts, unresolved)
    }

    private fun operation(
        family: LedgerFamily?,
        name: String,
        key: String,
        group: String,
        rows: List<LedgerLiveRow>,
        tokens: Map<String, AssetId>,
        synced: Set<String>,
    ): LedgerLiveOperation {
        val id = ActivityId(LedgerLive.activityId(family?.name ?: name, key, group))
        val at = rows.minOf { it.atMillis }
        val lines = rows.map { it.line }
        val transaction =
            family?.network?.let { network ->
                rows
                    .first()
                    .hash
                    .takeIf { it.isNotEmpty() }
                    ?.let { TransactionChains.identity(network, it) }
            }

        fun result(
            status: LedgerLiveStatus,
            message: String? = null,
            legs: List<LedgerLiveLeg> = emptyList(),
        ) = LedgerLiveOperation(lines, id, at, status, message, legs, transaction)
        if (family == null) return result(LedgerLiveStatus.INVALID, "Valroot does not read Ledger accounts named like “${name.take(40)}”")
        val legs =
            rows.map { LedgerLive.legs(it, family) }.let { results ->
                results.firstNotNullOfOrNull { it.exceptionOrNull() }?.let {
                    return result(LedgerLiveStatus.INVALID, it.message ?: "Unreadable row")
                }
                results.flatMap { it.getOrThrow() }
            }
        if (legs.isEmpty()) return result(LedgerLiveStatus.NO_CHANGE)
        val missing = legs.map { it.ticker }.filter { it != family.ticker && it !in tokens }
        if (missing.isNotEmpty()) {
            return result(
                LedgerLiveStatus.NEEDS_COIN,
                "Choose the coin for ${missing.distinct().joinToString()}",
                legs,
            )
        }
        if (transaction != null && transaction in synced) return result(LedgerLiveStatus.ALREADY_SYNCED, null, legs)
        amountProblem(family, legs, tokens)?.let { return result(LedgerLiveStatus.INVALID, it, legs) }
        val previous = activities.history(id).lastOrNull()
        val status =
            when {
                previous == null -> LedgerLiveStatus.NEW
                previous.status == ActivityStatus.REVERSED -> LedgerLiveStatus.RESTORE
                else -> LedgerLiveStatus.ALREADY_IMPORTED
            }
        return result(status, null, legs)
    }

    /** A leg finer than its asset's smallest unit; such rows are refused rather than rounded. */
    private fun amountProblem(
        family: LedgerFamily,
        legs: List<LedgerLiveLeg>,
        tokens: Map<String, AssetId>,
    ): String? =
        legs.firstNotNullOfOrNull { leg ->
            val (asset, decimals) = assetOf(family, leg.ticker, tokens)
            runCatching { AtomicAmount.fromDecimal(asset, leg.amount, decimals) }.exceptionOrNull()?.let {
                "${leg.ticker} amount ${leg.amount} has more than $decimals decimal places"
            }
        }

    private fun assetOf(
        family: LedgerFamily,
        ticker: String,
        tokens: Map<String, AssetId>,
    ): Pair<AssetId, Int> =
        if (ticker == family.ticker) {
            family.nativeAsset?.let { it to (family.decimals ?: ExchangeAssets.DECIMALS) }
                ?: (ExchangeAssets.definition(family.coinId!!).id to ExchangeAssets.DECIMALS)
        } else {
            tokens.getValue(ticker) to ExchangeAssets.DECIMALS
        }

    /** The Valroot account that syncs the same address live: EVM and Solana addresses, Bitcoin by extended public key. */
    private fun trackedAccount(
        catalog: io.valroot.core.storage.OwnershipSnapshot,
        family: LedgerFamily,
        key: String,
    ): AccountId? {
        val targets = catalog.targets.filter { it.enabled && it.identity.kind != "uid" }
        return when {
            family.network?.startsWith("eip155:") == true ->
                targets.firstOrNull { it.identity.networkId == EVM_FAMILY && it.identity.canonicalKey.equals(key, ignoreCase = true) }
            family.network == "solana:mainnet" ->
                targets.firstOrNull { it.identity.networkId == SolanaIds.NETWORK_ID && it.identity.canonicalKey == key }
            family.name == "Bitcoin" && key.length > 100 ->
                targets.firstOrNull { it.identity.networkId == io.valroot.core.bitcoin.BITCOIN_MAINNET && key in it.identity.canonicalKey }
            else -> null
        }?.accountId
    }

    /**
     * Saves every NEW and RESTORE operation of [preview] in one transaction, with a receipt in the CSV import history,
     * creating a local account for each Ledger account no Valroot account holds yet. Coins are registered first.
     */
    fun commit(preview: LedgerLivePreview): CsvImportReceipt {
        require(preview.importable > 0) { "There are no new operations to import" }
        val wanted = setOf(LedgerLiveStatus.NEW, LedgerLiveStatus.RESTORE)
        val tickers =
            preview.accounts
                .flatMap { account ->
                    account.operations
                        .filter { it.status in wanted }
                        .flatMap { operation -> operation.legs.map { it.ticker }.filter { it != account.family?.ticker } }
                }.toSet()
        val tokens = if (tickers.isEmpty()) emptyMap() else app.exchanges.assets(EXCHANGE, tickers)
        preview.accounts
            .filter { account -> account.operations.any { it.status in wanted } }
            .mapNotNull { it.family }
            .distinct()
            .forEach(::registerNative)
        val receipt =
            db.transaction {
                var catalog = ownership.loadInTransaction()
                val owner = catalog.owners.firstOrNull()?.id ?: OwnerId("owner-ledger-live")
                if (catalog.owners.none { it.id == owner }) catalog = catalog.copy(owners = catalog.owners + Owner(owner, "Personal"))
                val syncedTransactions by lazy {
                    val exchangeTransfers = exchangeSync.transfers()
                    activities
                        .current()
                        .filter { it.status == ActivityStatus.CONFIRMED && !it.id.value.startsWith(LedgerLive.ID_PREFIX) }
                        .flatMap { activity ->
                            val transaction = transactionOf(activity, exchangeTransfers) ?: return@flatMap emptyList()
                            activity.movements.map { it.accountId to transaction }
                        }.toSet()
                }
                val outcomes = mutableListOf<CsvReceiptRow>()
                var first: AccountId? = null
                preview.accounts.forEach { account ->
                    val saving = account.operations.filter { it.status in wanted }
                    val target =
                        account.target ?: if (saving.isEmpty()) {
                            null
                        } else {
                            val tag = TAG_PREFIX + LedgerLive.accountKey(account.family?.name ?: account.name, account.key)
                            catalog.accounts.firstOrNull { tag in it.tags }?.id ?: run {
                                val created =
                                    Account(
                                        AccountId("ledger-live-" + tag.removePrefix(TAG_PREFIX)),
                                        owner,
                                        account.newLabel.take(80),
                                        AccountKind.WALLET,
                                        tags = setOf(tag),
                                    )
                                catalog = catalog.copy(accounts = catalog.accounts + created)
                                ownership.replaceInTransaction(catalog)
                                created.id
                            }
                        }
                    if (target != null && saving.isNotEmpty()) first = first ?: target
                    account.operations.forEach { operation ->
                        val line = operation.lines.min()
                        val outcome =
                            when (operation.status) {
                                LedgerLiveStatus.NEW, LedgerLiveStatus.RESTORE -> {
                                    val previous = activities.history(operation.id).lastOrNull()
                                    val tx = operation.transaction
                                    val onChain = account.synced && tx != null && (target to tx) in syncedTransactions
                                    if (onChain) {
                                        CsvReceiptRow(line, CsvRowStatus.ALREADY_IMPORTED, operation.id, "Already synced from the chain")
                                    } else if (previous != null && previous.status != ActivityStatus.REVERSED) {
                                        CsvReceiptRow(line, CsvRowStatus.ALREADY_IMPORTED, operation.id, "Imported before")
                                    } else {
                                        val activity = activity(account.family!!, target!!, operation, tokens)
                                        activities.saveInTransaction(activity)
                                        operation.transaction?.let { ledgerTransactions.save(operation.id, it) }
                                        CsvReceiptRow(
                                            line,
                                            if (previous == null) CsvRowStatus.NEW else CsvRowStatus.RESTORE,
                                            operation.id,
                                            null,
                                        )
                                    }
                                }
                                LedgerLiveStatus.ALREADY_IMPORTED ->
                                    CsvReceiptRow(line, CsvRowStatus.ALREADY_IMPORTED, operation.id, "Imported before")
                                LedgerLiveStatus.ALREADY_SYNCED ->
                                    CsvReceiptRow(line, CsvRowStatus.ALREADY_IMPORTED, operation.id, "Already synced from the chain")
                                LedgerLiveStatus.NEEDS_COIN, LedgerLiveStatus.INVALID ->
                                    CsvReceiptRow(line, CsvRowStatus.INVALID, null, operation.message)
                                LedgerLiveStatus.NO_CHANGE -> null
                            }
                        outcome?.let(outcomes::add)
                    }
                }
                val saved =
                    CsvImportReceipt(
                        "import-${now()}-${kotlin.random.Random.nextLong().toULong().toString(16)}",
                        preview.fileName.take(200),
                        preview.fileHash,
                        now(),
                        requireNotNull(first) { "There are no new operations to import" },
                        outcomes.size,
                        outcomes.count { it.status == CsvRowStatus.NEW || it.status == CsvRowStatus.RESTORE },
                        outcomes.count { it.status == CsvRowStatus.ALREADY_IMPORTED },
                        outcomes.count { it.status == CsvRowStatus.INVALID },
                        null,
                    )
                csvImports.save(saved, outcomes)
                saved
            }
        invalidate()
        return receipt
    }

    private fun activity(
        family: LedgerFamily,
        account: AccountId,
        operation: LedgerLiveOperation,
        tokens: Map<String, AssetId>,
    ): Activity {
        val kind = LedgerLive.kind(operation.legs)
        val movements =
            operation.legs.mapIndexed { index, leg ->
                val (asset, decimals) = assetOf(family, leg.ticker, tokens)
                val role = if (kind == ActivityKind.TRADE && leg.role == MovementRole.TRANSFER) MovementRole.TRADE_LEG else leg.role
                Movement(EventId("${operation.id.value}:$index"), account, AtomicAmount.fromDecimal(asset, leg.amount, decimals), role)
            }
        return Activity(
            operation.id,
            operation.atMillis,
            operation.id.value,
            kind,
            ActivityStatus.CONFIRMED,
            movements,
            emptySet(),
            null,
            manual = true,
        )
    }

    /** Registers a family's native coin when Valroot has not seen it yet, linked to its CoinGecko coin for prices. */
    private fun registerNative(family: LedgerFamily) {
        val asset = family.nativeAsset
        if (asset == null) {
            app.exchanges.coinAsset(family.ticker, family.coinId!!)
            return
        }
        if (asset == io.valroot.core.bitcoin.BITCOIN_ASSET) return
        val coin = NATIVE_COINS[asset.value]
        db.transaction {
            if (market.metadataAt(asset, Long.MAX_VALUE) == null) {
                val network =
                    if (asset == SolanaIds.NATIVE) {
                        SolanaIds.NETWORK_ID
                    } else {
                        io.valroot.core.evm
                            .evmNetwork(family.network!!.substringAfter(':').toLong())
                    }
                market.registerAssetInTransaction(
                    AssetDefinition(asset, AssetIdentity(AssetKind.NATIVE, network, "native")),
                    AssetMetadata(family.ticker, family.name, family.decimals ?: 18, 0),
                )
            }
            if (coin != null && assetLinks.coinOf(asset) == null) assetLinks.link(asset, coin)
        }
    }

    companion object {
        /** The key Ledger tickers are matched to coins under, so a choice made once applies to later imports. */
        const val EXCHANGE = "ledger-live"

        /** Tag of a local account an import created, followed by [LedgerLive.accountKey]. */
        const val TAG_PREFIX = "ledger-live:"

        /** The CoinGecko coin of each native coin the import can register. */
        private val NATIVE_COINS =
            mapOf(
                "eip155:1/native" to "ethereum",
                "eip155:42161/native" to "ethereum",
                "eip155:8453/native" to "ethereum",
                "eip155:10/native" to "ethereum",
                "eip155:324/native" to "ethereum",
                "eip155:137/native" to "polygon-ecosystem-token",
                "eip155:56/native" to "binancecoin",
                "eip155:43114/native" to "avalanche-2",
                SolanaIds.NATIVE.value to "solana",
            )
    }
}

/** The on-chain transaction of each imported Ledger operation, so it can be linked like a synced one. Part of backups. */
class LedgerLiveTransactions(
    private val db: SqliteDatabase,
) {
    init {
        db.execute("CREATE TABLE IF NOT EXISTS ledger_live_transactions (activity_id TEXT PRIMARY KEY, transaction_identity TEXT NOT NULL)")
    }

    fun save(
        activity: ActivityId,
        identity: String,
    ) = db.execute("INSERT OR REPLACE INTO ledger_live_transactions VALUES (?, ?)", listOf(activity.value, identity))

    fun all(): Map<ActivityId, String> =
        db.query("SELECT activity_id, transaction_identity FROM ledger_live_transactions").associate { ActivityId(it[0]!!) to it[1]!! }
}
