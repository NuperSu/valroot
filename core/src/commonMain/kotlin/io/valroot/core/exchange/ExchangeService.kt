package io.valroot.core.exchange

import io.valroot.core.application.AppContext
import io.valroot.core.application.AppService
import io.valroot.core.ledger.ActivityStatus
import io.valroot.core.market.AssetMetadata
import io.valroot.core.market.CoingeckoCatalog
import io.valroot.core.model.AccountId
import io.valroot.core.model.ActivityId
import io.valroot.core.model.AssetId
import io.valroot.core.storage.sha256
import kotlin.time.Instant

/** An exchange coin symbol. */
private val EXCHANGE_SYMBOL = Regex("[A-Z0-9]{1,20}")

/** Exchange API keys and secrets: letters and digits. */
private val EXCHANGE_KEY = Regex("[A-Za-z0-9]{10,128}")

/** Currencies exchanges hold; each is an exchange currency asset worth one of the portfolio currency. */
private val EXCHANGE_CURRENCIES = io.valroot.core.exchange.ExchangeAssets.CURRENCIES

/** Saved in place of a coin ID when the user says an exchange symbol is no CoinGecko coin; not a valid ID. */
private const val UNLISTED_COIN = ":unlisted"

/** A CoinGecko coin ID. */
private val COIN_ID = Regex("[a-z0-9][a-z0-9-]{0,99}")

/** Exchange accounts: API keys, stored records and sync state, coin matching, trading pairs, and decoded history. */
class ExchangeService internal constructor(
    ctx: AppContext,
) : AppService(ctx) {
    internal val hyperliquidPerpPrices get() =
        io.valroot.core.exchange.hyperliquid
            .HyperliquidPerpPrices(db)

    /**
     * The coin each of an exchange's [symbols] is, as its shared exchange asset. Symbols matched before keep their coin;
     * new ones are matched by [io.valroot.core.exchange.ExchangeAssets.resolve] and saved. A symbol that cannot be matched
     * is saved without a coin and left out of the result until the user chooses one with [chooseCoin].
     *
     * An exchange that names tokens by identity (Hyperliquid, see [ExchangeKind.matchesBySymbol]) is matched only through
     * [contracts]; a token they do not match is counted without a price.
     */
    fun assets(
        exchange: String,
        symbols: Set<String>,
        contracts: Map<String, List<io.valroot.core.exchange.ExchangeContract>> = emptyMap(),
    ): Map<String, AssetId> {
        val saved = exchangeCoins.coins(exchange)
        val catalog = marketFeeds.catalog()?.second
        val ranked =
            marketFeeds
                .markets(
                    app.assets
                        .currency()
                        .value
                        .lowercase(),
                )?.items
                .orEmpty()
                .sortedBy { it.rank ?: Int.MAX_VALUE }
                .map { it.coinId }
        val bySymbol =
            io.valroot.core.exchange.ExchangeKind.entries
                .firstOrNull { it.id == exchange }
                ?.matchesBySymbol ?: true
        val result = mutableMapOf<String, AssetId>()
        db.transaction {
            symbols.forEach { symbol ->
                if (bySymbol && symbol.uppercase() in EXCHANGE_CURRENCIES) {
                    val definition =
                        io.valroot.core.exchange.ExchangeAssets
                            .currencyDefinition(symbol)
                    if (market.metadataAt(definition.id, Long.MAX_VALUE) == null) {
                        market.registerAssetInTransaction(
                            definition,
                            io.valroot.core.market.AssetMetadata(
                                symbol.uppercase(),
                                symbol.uppercase(),
                                io.valroot.core.exchange.ExchangeAssets.DECIMALS,
                                0,
                            ),
                        )
                    }
                    result[symbol] = definition.id
                    return@forEach
                }
                if (saved[symbol]?.first == UNLISTED_COIN) {
                    result[symbol] = registerUnlistedAsset(exchange, symbol)
                    return@forEach
                }
                val known = saved[symbol]?.first?.takeIf { it.isNotEmpty() }
                val coin =
                    known ?: io.valroot.core.exchange.ExchangeAssets
                        .resolve(symbol, catalog, ranked, contracts[symbol].orEmpty(), bySymbol)
                if (!bySymbol && coin == null) {
                    result[symbol] = registerUnlistedAsset(exchange, symbol)
                    return@forEach
                }
                if (known == null && (coin != null || symbol !in saved)) {
                    exchangeCoins.save(exchange, symbol, coin.orEmpty(), io.valroot.core.exchange.CoinChoice.AUTOMATIC)
                }
                if (coin != null) {
                    result[symbol] = registerAsset(symbol, coin, catalog)
                } else if (catalog != null && catalog.hasSymbols && catalog.coinsWithSymbol(symbol).isEmpty()) {
                    // CoinGecko lists no coin with this symbol: it is counted without a price rather than left out.
                    result[symbol] = registerUnlistedAsset(exchange, symbol)
                }
            }
        }
        return result
    }

    /**
     * The assets [symbols] would have, without saving anything: currencies, coins matched before, symbols saved as
     * unlisted, and the coin matching would choose now. Previews use it, so looking at an import changes nothing.
     */
    internal fun knownAssets(
        exchange: String,
        symbols: Set<String>,
    ): Map<String, AssetId> {
        val saved = exchangeCoins.coins(exchange)
        val catalog = marketFeeds.catalog()?.second
        val ranked =
            marketFeeds
                .markets(
                    app.assets
                        .currency()
                        .value
                        .lowercase(),
                )?.items
                .orEmpty()
                .sortedBy { it.rank ?: Int.MAX_VALUE }
                .map { it.coinId }
        return symbols
            .mapNotNull { symbol ->
                val asset =
                    when {
                        symbol.uppercase() in EXCHANGE_CURRENCIES ->
                            io.valroot.core.exchange.ExchangeAssets
                                .currencyDefinition(symbol)
                                .id
                        saved[symbol]?.first == UNLISTED_COIN ->
                            io.valroot.core.exchange.ExchangeAssets
                                .unlisted(exchange, symbol)
                        else ->
                            (
                                saved[symbol]?.first?.takeIf { it.isNotEmpty() }
                                    ?: io.valroot.core.exchange.ExchangeAssets
                                        .resolve(symbol, catalog, ranked)
                            )?.let {
                                io.valroot.core.exchange.ExchangeAssets
                                    .definition(it)
                                    .id
                            }
                    }
                asset?.let { symbol to it }
            }.toMap()
    }

    /** Which of [symbols] have no coin yet for [exchange] and are not well known, so their contracts may decide. */
    fun unmatchedSymbols(
        exchange: String,
        symbols: Set<String>,
    ): Set<String> {
        val saved = exchangeCoins.coins(exchange)
        return symbols
            .filter {
                saved[it]?.first.isNullOrEmpty() &&
                    it.uppercase() !in io.valroot.core.exchange.ExchangeAssets.WELL_KNOWN &&
                    it.uppercase() !in EXCHANGE_CURRENCIES
            }.toSet()
    }

    /** The coin symbols in an exchange account's saved records. */
    fun rowSymbols(
        kind: io.valroot.core.exchange.ExchangeKind,
        account: AccountId,
    ): Set<String> {
        val rows = exchangeSync.rows(account)
        return ExchangeProviders.of(kind).history.coins(rows.filterNot(io.valroot.core.exchange.ImportedEvents::owns), pairs(account)) +
            io.valroot.core.exchange.ImportedEvents
                .coins(rows)
    }

    /** The symbols an exchange account's trades are read for (Binance, MEXC), with their base and quote coins. */
    fun pairs(account: AccountId): Map<String, Pair<String, String>> =
        exchangeSync
            .cursors(account)
            .filterKeys {
                it.startsWith(TradeSymbols.PAIR) ||
                    it.startsWith(TradeSymbols.USER_PAIR)
            }.mapNotNull { (key, value) ->
                val coins = value.split('/')
                if (coins.size != 2) {
                    null
                } else {
                    key.substringAfter(':') to (coins[0] to coins[1])
                }
            }.toMap()

    /** Adds a symbol to read an exchange account's trades for, as its base and quote coins; read on the next refresh. */
    fun addPair(
        account: AccountId,
        base: String,
        quote: String,
    ) {
        val b = base.trim().uppercase()
        val q = quote.trim().uppercase()
        require(b.matches(EXCHANGE_SYMBOL) && q.matches(EXCHANGE_SYMBOL) && b != q) { "Enter two coin symbols, such as BTC and USDT" }
        exchangeSync.saveCursor(account, TradeSymbols.USER_PAIR + b + q, "$b/$q")
    }

    /**
     * An exchange's symbols that have no coin yet, with the catalog coins that carry each symbol. Symbols no CoinGecko
     * coin carries are left out once the catalog has symbols, since they are counted without a price.
     */
    fun unresolvedCoins(exchange: String): Map<String, List<Pair<String, String>>> {
        val catalog = marketFeeds.catalog()?.second
        return exchangeCoins
            .coins(exchange)
            .filterValues { it.first.isEmpty() }
            .keys
            .filter { it.uppercase() !in EXCHANGE_CURRENCIES }
            .sorted()
            .associateWith { catalog?.coinsWithSymbol(it).orEmpty() }
            .filterValues { it.isNotEmpty() || catalog?.hasSymbols != true }
    }

    /** The user's coin for an exchange symbol; it replaces any automatic match and takes effect on the next refresh. */
    fun chooseCoin(
        exchange: String,
        symbol: String,
        coinId: String,
    ) {
        require(COIN_ID.matches(coinId)) { "Unknown coin" }
        exchangeCoins.save(exchange, symbol, coinId, io.valroot.core.exchange.CoinChoice.USER)
    }

    /** The user's answer that an exchange symbol is no CoinGecko coin: it is counted without a price. */
    fun markCoinUnlisted(
        exchange: String,
        symbol: String,
    ) = exchangeCoins.save(exchange, symbol, UNLISTED_COIN, io.valroot.core.exchange.CoinChoice.USER)

    private fun registerUnlistedAsset(
        exchange: String,
        symbol: String,
    ): AssetId {
        val definition =
            io.valroot.core.exchange.ExchangeAssets
                .unlistedDefinition(exchange, symbol)
        if (market.metadataAt(definition.id, Long.MAX_VALUE) == null) {
            market.registerAssetInTransaction(
                definition,
                io.valroot.core.market.AssetMetadata(
                    symbol.uppercase(),
                    symbol.uppercase(),
                    io.valroot.core.exchange.ExchangeAssets.DECIMALS,
                    0,
                ),
            )
        }
        return definition.id
    }

    /** The shared asset of CoinGecko coin [coinId] (symbol [symbol]), registered and linked for prices if new. */
    internal fun coinAsset(
        symbol: String,
        coinId: String,
    ): AssetId = db.transaction { registerAsset(symbol, coinId, marketFeeds.catalog()?.second) }

    private fun registerAsset(
        symbol: String,
        coinId: String,
        catalog: CoingeckoCatalog?,
    ): AssetId {
        val definition =
            io.valroot.core.exchange.ExchangeAssets
                .definition(coinId)
        if (market.metadataAt(definition.id, Long.MAX_VALUE) == null) {
            val name = catalog?.coinsWithSymbol(symbol)?.firstOrNull { it.first == coinId }?.second ?: symbol.uppercase()
            market.registerAssetInTransaction(
                definition,
                io.valroot.core.market.AssetMetadata(
                    symbol.uppercase(),
                    name,
                    io.valroot.core.exchange.ExchangeAssets.DECIMALS,
                    0,
                ),
            )
        }
        if (assetLinks.coinOf(definition.id) != coinId) assetLinks.link(definition.id, coinId)
        return definition.id
    }

    /** Enabled accounts of an exchange with their user IDs there. */
    fun targets(kind: io.valroot.core.exchange.ExchangeKind): List<Pair<AccountId, String>> =
        ownership
            .load()
            .targets
            .filter { it.enabled && it.identity.networkId == kind.network && it.identity.kind == "uid" }
            .map { it.accountId to it.identity.canonicalKey }

    /** Whether the account can be read: it has its API key, or its exchange needs none. */
    fun hasKey(
        kind: io.valroot.core.exchange.ExchangeKind,
        account: AccountId,
    ): Boolean = kind.credentials == io.valroot.core.exchange.ExchangeCredentials.ADDRESS || key(kind, account) != null

    /** An exchange account's API key and secret; sealed device settings, not part of backups. */
    fun key(
        kind: io.valroot.core.exchange.ExchangeKind,
        account: AccountId,
    ): Pair<String, String>? {
        val key = secrets.get("${kind.id}_key:${account.value}") ?: return null
        val secret = secrets.get("${kind.id}_secret:${account.value}") ?: return null
        return key to secret
    }

    /** Saves or (with null) removes an exchange account's API key and secret on this device. */
    fun setKey(
        kind: io.valroot.core.exchange.ExchangeKind,
        account: AccountId,
        key: String?,
        secret: String?,
    ) {
        val k = key?.trim()?.takeIf { it.isNotEmpty() }
        val s = secret?.trim()?.takeIf { it.isNotEmpty() }
        require((k == null) == (s == null)) { "Enter both the API key and its secret" }
        require(k == null || k.matches(EXCHANGE_KEY)) { "That does not look like a ${kind.label} API key" }
        require(s == null || s.matches(EXCHANGE_KEY)) { "That does not look like a ${kind.label} API secret" }
        db.transaction {
            secrets.put("${kind.id}_key:${account.value}", k)
            secrets.put("${kind.id}_secret:${account.value}", s)
        }
    }

    fun streams(account: AccountId): Map<String, io.valroot.core.exchange.ExchangeStreamState> = exchangeSync.streams(account)

    fun saveStream(
        account: AccountId,
        state: io.valroot.core.exchange.ExchangeStreamState,
    ) = exchangeSync.saveStream(account, state)

    fun streamEnds(account: AccountId): Map<String, io.valroot.core.exchange.StreamEnd> = exchangeSync.streamEnds(account)

    fun saveStreamEnd(
        account: AccountId,
        end: io.valroot.core.exchange.StreamEnd,
    ) = exchangeSync.saveStreamEnd(account, end)

    /** Saves [end] (when not null) and [cursors] in one transaction. */
    fun saveStreamEndAndCursors(
        account: AccountId,
        end: io.valroot.core.exchange.StreamEnd?,
        cursors: Map<String, String>,
    ) = db.transaction {
        end?.let { exchangeSync.saveStreamEnd(account, it) }
        cursors.forEach { (key, value) -> exchangeSync.saveCursor(account, key, value) }
    }

    fun clearStreamEnd(
        account: AccountId,
        stream: String,
    ) = exchangeSync.clearStreamEnd(account, stream)

    fun forgetStream(
        account: AccountId,
        stream: String,
    ) = exchangeSync.forgetStream(account, stream)

    fun rowKeys(
        account: AccountId,
        stream: String,
    ): Set<String> =
        exchangeSync
            .rows(account)
            .filter { it.stream == stream }
            .map { it.key }
            .toSet()

    /** Saves exchange records as received, each also as a raw provider record for provenance, in one transaction. */
    fun saveRows(
        kind: io.valroot.core.exchange.ExchangeKind,
        account: AccountId,
        uid: String,
        rows: List<io.valroot.core.exchange.ExchangeRow>,
        version: String,
    ) {
        if (rows.isEmpty()) return
        db.transaction {
            rows.forEach { row ->
                val source = ingestRecord(kind, account, uid, "${row.stream}:${row.key}", row.payload, version)
                exchangeSync.saveRow(account, row.copy(source = source.value))
            }
        }
    }

    /**
     * Saves one page of records (as in [saveRows]) together with the stream progress and cursors that say it was read,
     * in one transaction, so an interrupted refresh never keeps progress without its records or the reverse.
     */
    fun savePage(
        kind: io.valroot.core.exchange.ExchangeKind,
        account: AccountId,
        uid: String,
        rows: List<io.valroot.core.exchange.ExchangeRow>,
        version: String,
        stream: io.valroot.core.exchange.ExchangeStreamState,
        cursors: Map<String, String>,
    ) = db.transaction {
        rows.forEach { row ->
            val source = ingestRecord(kind, account, uid, "${row.stream}:${row.key}", row.payload, version)
            exchangeSync.saveRow(account, row.copy(source = source.value))
        }
        exchangeSync.saveStream(account, stream)
        cursors.forEach { (key, value) -> exchangeSync.saveCursor(account, key, value) }
    }

    /**
     * One exchange record as a raw provider record, namespaced by exchange and user ID. [origin] says how Valroot got it:
     * `api` from the exchange's API, `file` from an export the user imported.
     */
    internal fun ingestRecord(
        kind: io.valroot.core.exchange.ExchangeKind,
        account: AccountId,
        uid: String,
        externalId: String,
        payload: String,
        version: String,
        origin: String = "api",
    ): io.valroot.core.model.SourceRecordId =
        store.ingestInTransaction(
            io.valroot.core.storage.RawObservation(
                "${kind.id}:$uid:$externalId",
                "${kind.id}:$uid",
                externalId,
                kind.network.value,
                "${kind.id}-$origin",
                Instant.fromEpochMilliseconds(now()).toString(),
                payload,
                version,
                sha256(payload),
                "account=${account.value}",
            ),
        )

    /** Small per-account progress values of an exchange sync. */
    fun cursors(account: AccountId): Map<String, String> = exchangeSync.cursors(account)

    fun saveCursor(
        account: AccountId,
        key: String,
        value: String,
    ) = exchangeSync.saveCursor(account, key, value)

    internal fun clearCursor(
        account: AccountId,
        key: String,
    ) = exchangeSync.clearCursor(account, key)

    /** Forgets an exchange account's API records, futures included, so the next refresh reads its history again. */
    fun forgetHistory(account: AccountId) =
        db.transaction {
            exchangeSync.forget(account)
            futuresRepository.forgetApi(account)
        }

    fun status(account: AccountId): io.valroot.core.exchange.ExchangeAccountStatus = exchangeSync.status(account)

    /** The balances the account's last refresh read, by wallet; empty before its first refresh. */
    fun latestBalances(account: AccountId): List<io.valroot.core.exchange.ExchangeBalance> = latestSnapshot(account)?.balances.orEmpty()

    internal fun latestSnapshot(account: AccountId): ExchangeSnapshot? = exchangeSync.snapshot(account)?.first

    /**
     * Where the account's history begins and whether it is complete; READING until the first refresh reads it and while
     * a refresh leaves records unread.
     */
    fun coverage(account: AccountId): io.valroot.core.exchange.ExchangeCoverage {
        val streams = exchangeSync.streams(account).values
        val unread = exchangeSync.cursors(account)[io.valroot.core.exchange.ExchangeConnector.UNREAD_CURSOR] == "1"
        val refused =
            exchangeSync.streamEnds(account).values.filter {
                it.reason == io.valroot.core.exchange.StreamEndReason.REFUSED || it.reason == io.valroot.core.exchange.StreamEndReason.GAP
            }
        val coverage =
            when {
                refused.isNotEmpty() -> io.valroot.core.exchange.HistoryCoverage.INCOMPLETE
                unread || streams.isEmpty() || streams.any { !it.complete } -> io.valroot.core.exchange.HistoryCoverage.READING
                else -> io.valroot.core.exchange.HistoryCoverage.COMPLETE
            }
        return io.valroot.core.exchange.ExchangeCoverage(
            exchangeSync.status(account).historyFromMillis,
            coverage,
            refused.filter { it.reason == io.valroot.core.exchange.StreamEndReason.REFUSED }.minOfOrNull { it.retryAtMillis },
        )
    }

    fun recordError(
        account: AccountId,
        message: String,
    ) = exchangeSync.saveStatus(account, exchangeSync.status(account).copy(checkedAtMillis = now(), error = message))

    /** On-chain transactions behind exchange deposits and withdrawals, by activity. */
    fun transfers(): Map<ActivityId, io.valroot.core.exchange.ExchangeTransfer> = exchangeSync.transfers()

    /**
     * Derives an exchange account's activities again from every saved record and the balances of [snapshot], read at
     * its time, and saves them with the balances observation in one transaction. The records are read in that
     * transaction too: activities no longer derived are superseded, so a decode of records read earlier would supersede
     * those a file import saved meanwhile from another connection.
     */
    fun applyHistory(
        kind: io.valroot.core.exchange.ExchangeKind,
        account: AccountId,
        uid: String,
        snapshot: ExchangeSnapshot,
    ): ExchangeDecoded {
        require(targets(kind).any { it.first == account && it.second == uid }) { "Unknown ${kind.label} account" }
        val history = ExchangeProviders.of(kind).history

        fun coins(rows: List<io.valroot.core.exchange.ExchangeRow>) =
            history.coins(rows.filterNot(io.valroot.core.exchange.ImportedEvents::owns), snapshot.pairs) +
                io.valroot.core.exchange.ImportedEvents
                    .coins(rows) + snapshot.held.map { it.coin }
        // Coins are matched before the write lock is taken; only a coin the records gained meanwhile is matched in it.
        val seen = coins(exchangeSync.rows(account))
        val matched = assets(kind.id, seen, snapshot.contracts)
        val decoded =
            db.transaction {
                val rows = exchangeSync.rows(account)
                val coins = coins(rows)
                val assets = if (seen.containsAll(coins)) matched else assets(kind.id, coins, snapshot.contracts)
                val source = ingestRecord(kind, account, uid, "balances", history.balanceRecord(snapshot), history.version)
                exchangeSync.saveSnapshot(account, snapshot, source.value)
                val recordsFrom = history.recordsFrom(exchangeSync.streams(account), snapshot)
                val decoded =
                    history.decode(account, uid, rows, assets, snapshot, source, recordsFrom) { asset ->
                        market.metadataAt(asset, Long.MAX_VALUE)?.decimals ?: ExchangeAssets.DECIMALS
                    }
                saveDecode(kind, account, uid, decoded, recordsFrom, snapshot.keyExpiresAtMillis)
                decoded
            }
        invalidate()
        return decoded
    }

    /**
     * Records [balances] (coin and amount as the exchange reports them, at [atMillis]) as [account]'s current holdings,
     * independently of its history. Amounts finer than an asset's atomic unit are cut toward zero. A coin recorded
     * in history or a prior observation and absent from the report is recorded as zero. Nothing is added to the history.
     */
    fun recordReportedBalances(
        kind: io.valroot.core.exchange.ExchangeKind,
        account: AccountId,
        atMillis: Long,
        balances: Map<String, io.valroot.core.model.ExactDecimal>,
        provider: io.valroot.core.model.ProviderId,
    ) {
        require(targets(kind).any { it.first == account }) { "Unknown ${kind.label} account" }
        val assets = historyAssets(kind, account, balances.keys)
        db.transaction {
            val current = mutableMapOf<AssetId, io.valroot.core.model.ExactInteger>()
            balances.forEach { (coin, amount) ->
                val asset = assets[coin] ?: return@forEach
                val decimals = market.metadataAt(asset, Long.MAX_VALUE)?.decimals ?: ExchangeAssets.DECIMALS
                val units = amount.rescale(decimals, io.valroot.core.model.Rounding.DOWN).coefficient
                current[asset] = (current[asset] ?: io.valroot.core.model.ExactInteger.ZERO) + units
            }
            val previous =
                holdings
                    .latestReported(provider)
                    .keys
                    .filter { it.account == account }
                    .map { it.asset }
            (assets.values + previous + current.keys).distinct().forEach { asset ->
                holdings.observe(
                    io.valroot.core.holdings.ReportedBalance(
                        account,
                        asset,
                        current[asset] ?: io.valroot.core.model.ExactInteger.ZERO,
                        atMillis,
                        provider,
                    ),
                )
            }
        }
        invalidate()
    }

    /**
     * The assets an exchange account's history needs: the coins of its saved records and [extraCoins] (an import's).
     * Registers new coins in its own transaction, so call it before the transaction that derives the history.
     */
    internal fun historyAssets(
        kind: io.valroot.core.exchange.ExchangeKind,
        account: AccountId,
        extraCoins: Set<String> = emptySet(),
    ): Map<String, AssetId> {
        val history = ExchangeProviders.of(kind).history
        val rows = exchangeSync.rows(account)
        val snapshot = exchangeSync.snapshot(account)?.first
        val apiRows = rows.filterNot(io.valroot.core.exchange.ImportedEvents::owns)
        val coins =
            history.coins(apiRows, snapshot?.pairs.orEmpty()) +
                io.valroot.core.exchange.ImportedEvents
                    .coins(rows) +
                snapshot?.held.orEmpty().map { it.coin } + extraCoins
        return assets(kind.id, coins, snapshot?.contracts.orEmpty())
    }

    /**
     * Decodes an exchange account's saved records together with [extraRows] without saving anything; previews use it to
     * show what an import would do. [account] is null for an account an import would create.
     */
    internal fun decodeWith(
        kind: io.valroot.core.exchange.ExchangeKind,
        account: AccountId?,
        uid: String,
        extraRows: List<io.valroot.core.exchange.ExchangeRow>,
        assets: Map<String, AssetId>,
        syncActivities: Set<ActivityId>? = null,
    ): ExchangeDecoded {
        val history = ExchangeProviders.of(kind).history
        val saved = account?.let { exchangeSync.rows(it) }.orEmpty()
        val replaced = extraRows.map { it.stream to it.key }.toSet()
        val rows =
            (
                saved.filterNot {
                    (it.stream to it.key) in replaced
                } + extraRows
            ).sortedWith(compareBy({ it.atMillis }, { it.stream }, { it.key }))
        val (snapshot, source) =
            account?.let { exchangeSync.snapshot(it) }
                ?: (ExchangeSnapshot(now(), emptyList(), balancesKnown = false) to "${kind.id}:$uid:no-balances")
        val recordsFrom = account?.let { history.recordsFrom(exchangeSync.streams(it), snapshot) }
        return history.decode(
            account ?: AccountId("${kind.id}:$uid"),
            uid,
            rows,
            assets,
            snapshot,
            io.valroot.core.model
                .SourceRecordId(source),
            recordsFrom,
        ) { asset -> market.metadataAt(asset, Long.MAX_VALUE)?.decimals ?: ExchangeAssets.DECIMALS }
    }

    /** The saved records of an exchange account. */
    internal fun savedRows(account: AccountId): List<io.valroot.core.exchange.ExchangeRow> = exchangeSync.rows(account)

    internal fun savedRowsContaining(
        account: AccountId,
        stream: String,
        text: String,
    ): List<io.valroot.core.exchange.ExchangeRow> = exchangeSync.rowsContaining(account, stream, text)

    /** Saves one record in the caller's transaction. */
    internal fun saveRowInTransaction(
        account: AccountId,
        row: io.valroot.core.exchange.ExchangeRow,
    ) = exchangeSync.saveRow(account, row)

    /** Removes one record in the caller's transaction. */
    internal fun deleteRowInTransaction(
        account: AccountId,
        stream: String,
        key: String,
    ) = exchangeSync.deleteRow(account, stream, key)

    /**
     * Derives an exchange account's activities again from its saved records and its latest balances snapshot, in the
     * caller's transaction, with [assets] from [historyAssets]; used after imports change the records. An account known
     * only from export files has no snapshot, so its balances are not filled.
     */
    internal fun rederiveInTransaction(
        kind: io.valroot.core.exchange.ExchangeKind,
        account: AccountId,
        uid: String,
        assets: Map<String, AssetId>,
        syncActivities: Set<ActivityId>? = null,
    ): ExchangeDecoded {
        val history = ExchangeProviders.of(kind).history
        val rows = exchangeSync.rows(account)
        val (snapshot, source) =
            exchangeSync.snapshot(account)
                ?: (ExchangeSnapshot(now(), emptyList(), balancesKnown = false) to "${kind.id}:$uid:no-balances")
        val recordsFrom = history.recordsFrom(exchangeSync.streams(account), snapshot)
        val decoded =
            history.decode(
                account,
                uid,
                rows,
                assets,
                snapshot,
                io.valroot.core.model
                    .SourceRecordId(source),
                recordsFrom,
            ) { asset ->
                market.metadataAt(asset, Long.MAX_VALUE)?.decimals ?: ExchangeAssets.DECIMALS
            }
        if (syncActivities == null) {
            saveDecode(kind, account, uid, decoded, recordsFrom, snapshot.keyExpiresAtMillis)
        } else {
            decoded.activities.filter { it.id in syncActivities }.forEach { activity ->
                if (activities.currentById(activity.id) != activity) activities.saveInTransaction(activity)
            }
        }
        return decoded
    }

    /** Rebuilds disputed provider records and accounts with changed evidence. */
    internal fun rebuildDeviceSyncHistory(
        ids: Set<ActivityId>,
        sourcesByAccount: Map<String, Set<String>>,
    ): Set<ActivityId> =
        buildSet {
            ownership.load().targets.filter { it.identity.kind == "uid" }.forEach { target ->
                val kind =
                    io.valroot.core.exchange.ExchangeKind
                        .ofNetwork(target.identity.networkId) ?: return@forEach
                val prefix = "${kind.id}:${target.identity.canonicalKey}:"
                val wanted = ids.filterTo(mutableSetOf()) { it.value.startsWith(prefix) }
                val sources = sourcesByAccount[target.accountId.value].orEmpty()
                if (wanted.isEmpty() && sources.isEmpty()) return@forEach
                val assets = historyAssets(kind, target.accountId)
                val decoded =
                    db.transaction {
                        rederiveInTransaction(kind, target.accountId, target.identity.canonicalKey, assets, syncActivities = emptySet())
                    }
                if (sources.isNotEmpty()) {
                    val removed = removeUndecodedSyncRows(db, activities, prefix, sources, decoded)
                    addAll(removed.filter { it in wanted })
                }
                decoded.activities.filter { sources.isNotEmpty() || it.id in wanted }.forEach { activity ->
                    if (activities.currentById(activity.id) != activity) activities.saveInTransaction(activity)
                }
                decoded.transfers.forEach { (id, transfer) ->
                    if (sources.isNotEmpty() || id in wanted) {
                        db.execute(
                            "INSERT OR REPLACE INTO exchange_transfers VALUES (?,?,?,?)",
                            listOf(id.value, target.accountId.value, transfer.chain, transfer.txId),
                        )
                    }
                }
                addAll(decoded.activities.map { it.id }.filter { it in wanted })
            }
        }

    /**
     * Saves an exchange account's derived activities in the caller's transaction: changed ones get a revision,
     * activities no longer derived are superseded, and the account's transfers and status are replaced.
     */
    private fun saveDecode(
        kind: io.valroot.core.exchange.ExchangeKind,
        account: AccountId,
        uid: String,
        decoded: io.valroot.core.exchange.ExchangeDecoded,
        historyFrom: Long?,
        keyExpiresAtMillis: Long?,
    ) {
        val wanted = decoded.activities.map { it.id }.toSet()
        val prefix = "${kind.id}:$uid"
        // Bound the index scan to the exchange account's ID prefix; ';' follows the delimiter ':' in SQLite's order.
        activities
            .confirmedIdsInRange("$prefix:", "$prefix;")
            .filterNot { it in wanted }
            .forEach { id ->
                activities.currentById(id)?.let { activities.saveInTransaction(it.copy(status = ActivityStatus.SUPERSEDED)) }
            }
        decoded.activities.forEach { activity ->
            if (activities.currentById(activity.id) != activity) activities.saveInTransaction(activity)
        }
        exchangeSync.replaceTransfers(account, decoded.transfers)
        exchangeSync.saveStatus(
            account,
            io.valroot.core.exchange
                .ExchangeAccountStatus(now(), decoded.failures.firstOrNull(), historyFrom, keyExpiresAtMillis),
        )
    }
}
