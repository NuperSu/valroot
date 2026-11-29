package io.valroot.core.exchange

import io.valroot.core.application.SourceConnector
import io.valroot.core.connectors.IntegrationManifest
import io.valroot.core.exchange.binance.BinanceProvider
import io.valroot.core.exchange.bybit.BybitProvider
import io.valroot.core.exchange.hyperliquid.HyperliquidProvider
import io.valroot.core.exchange.mexc.MexcProvider
import io.valroot.core.model.AccountId
import io.valroot.core.model.AssetId
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.SourceRecordId

/**
 * One exchange Valroot reads: its identity and manifest, the connector that reads an account through a transport
 * sending requests of type [R], the key check used when connecting, and how its saved records become activities.
 *
 * Adding an exchange means one provider (with its client, connector and [ExchangeHistory]), one [ExchangeKind] entry,
 * a host transport and the help text on the connect screen.
 */
interface ExchangeProvider<R> {
    val kind: ExchangeKind
    val manifest: IntegrationManifest
    val history: ExchangeHistory

    fun connector(transport: ExchangeTransport<R>): SourceConnector

    /** Whose account the key behind [send] reads, and whether it can only read. */
    fun checkKey(send: (R) -> String): ExchangeKeyInfo

    /**
     * For exchanges read by address ([ExchangeCredentials.ADDRESS]): checks that [address] names an account that can be
     * tracked and returns its identity.
     */
    fun checkAddress(
        address: String,
        send: (R) -> String,
    ): ExchangeKeyInfo = throw UnsupportedOperationException("${kind.label} accounts are connected with an API key")

    /** This exchange's export files, which extend its accounts beyond what the API still returns; null when none are read. */
    val exports: io.valroot.core.exchange.imports.ExchangeExportAdapter? get() = null
}

/** The exchanges Valroot supports. */
object ExchangeProviders {
    val all: List<ExchangeProvider<*>> = listOf(BybitProvider, BinanceProvider, MexcProvider, HyperliquidProvider)

    fun of(kind: ExchangeKind): ExchangeProvider<*> = all.single { it.kind == kind }
}

/** The account used for requests made while checking a key, before any account is tracked. */
val KEY_CHECK_ACCOUNT = AccountId("key-check")

/** One coin's balance in one of an account's wallets, as the exchange reports it. */
data class ExchangeBalance(
    /** The exchange's wallet or account type; empty when it reports one total per coin. */
    val wallet: String,
    val coin: String,
    val amount: ExactDecimal,
)

/** A period when HyperCore collateral belonged to spot. An inferred start uses the rows through [fromMillis]. */
data class ExchangePooledPeriod(
    val fromMillis: Long,
    val untilMillis: Long? = null,
    val inferStart: Boolean = false,
)

/** What a refresh read besides the saved records: balances and what the decoder needs to name coins. */
data class ExchangeSnapshot(
    val atMillis: Long,
    val balances: List<ExchangeBalance>,
    /** Trading symbols with their base and quote coin. */
    val pairs: Map<String, Pair<String, String>> = emptyMap(),
    /** The exchange's token contracts for symbols not matched to a coin yet. */
    val contracts: Map<String, List<ExchangeContract>> = emptyMap(),
    /** Earliest moment each wallet's balance log covers, for exchanges that keep one. */
    val coveredFrom: Map<String, Long> = emptyMap(),
    val keyExpiresAtMillis: Long? = null,
    /** False for an account known only from export files: its current balances are unknown, so nothing is filled to them. */
    val balancesKnown: Boolean = true,
    /**
     * False when the balances include amounts the records cannot explain (Hyperliquid collateral pooled with
     * perpetuals, or an unknown account mode): gaps are still filled, but nothing is adjusted to the balances.
     */
    val reconcilable: Boolean = true,
    /** HyperCore mode history. Null means there is no recorded mode history. */
    val pooledPeriods: List<ExchangePooledPeriod>? = null,
) {
    /** Balances that are not zero. */
    val held: List<ExchangeBalance> get() = balances.filter { it.amount.coefficient.sign != 0 }

    /** Each held coin's total over every wallet. */
    val totals: Map<String, ExactDecimal>
        get() = held.groupBy { it.coin }.mapValues { (_, list) -> list.map { it.amount }.reduce { a, b -> a + b } }
}

/** One proven transfer between an account's spot and futures balances: its coin, direction and amount (positive). */
data class FuturesMove(
    val coin: String,
    val toFutures: Boolean,
    val amount: ExactDecimal,
)

/** How one exchange's saved records and balances become activities. */
interface ExchangeHistory {
    /** Decoder version; records saved by another version are decoded again. */
    val version: String

    /** Coins the saved [rows] move; trades name theirs through [pairs]. */
    fun coins(
        rows: List<ExchangeRow>,
        pairs: Map<String, Pair<String, String>>,
    ): Set<String>

    /** The balances observation saved with each decode; unchanged balances give the same text. */
    fun balanceRecord(snapshot: ExchangeSnapshot): String

    /** Where the account's records begin, from the streams read so far; null when unknown. */
    fun recordsFrom(
        streams: Map<String, ExchangeStreamState>,
        snapshot: ExchangeSnapshot,
    ): Long?

    /**
     * Coins the saved [rows] move across the account's own spot↔futures boundary, as each record proves it; empty for
     * exchanges whose API records are not read into the futures report.
     */
    fun futuresFlows(
        uid: String,
        rows: List<ExchangeRow>,
    ): List<FuturesMove> = emptyList()

    fun decode(
        account: AccountId,
        uid: String,
        rows: List<ExchangeRow>,
        assets: Map<String, AssetId>,
        snapshot: ExchangeSnapshot,
        source: SourceRecordId,
        recordsFrom: Long?,
        decimals: (AssetId) -> Int,
    ): ExchangeDecoded
}

/** Balance observation of exchanges that report one total per coin: `<id>-balances-1`, then `coin|amount` lines. */
internal fun totalsRecord(
    kind: ExchangeKind,
    snapshot: ExchangeSnapshot,
): String =
    "${kind.id}-balances-1\n" +
        snapshot.totals.entries
            .sortedBy { it.key }
            .joinToString("\n") { "${it.key}|${it.value}" }

/** The earliest start of the deposit and withdrawal streams. */
internal fun transfersFrom(
    streams: Map<String, ExchangeStreamState>,
    deposits: String,
    withdrawals: String,
): Long? = streams.values.filter { it.stream == deposits || it.stream == withdrawals }.minOfOrNull { it.fromMillis }
