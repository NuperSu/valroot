package io.valroot.core.imports

import io.valroot.core.application.CsvImport
import io.valroot.core.bitcoin.BITCOIN_ASSET
import io.valroot.core.evm.EvmAssets
import io.valroot.core.ledger.ActivityKind
import io.valroot.core.ledger.MovementRole
import io.valroot.core.model.AssetId
import io.valroot.core.model.ExactDecimal
import io.valroot.core.solana.SolanaIds
import io.valroot.core.storage.sha256
import kotlin.time.Instant

/** A chain family Ledger Live names its accounts after ("Ethereum 1"): its native ticker, asset and network. */
data class LedgerFamily(
    val name: String,
    val ticker: String,
    /** The network a transaction hash belongs to, as [io.valroot.core.model.TransactionChains] names it; null when unknown. */
    val network: String?,
    /** The native coin's asset when Valroot tracks the chain itself; otherwise the shared coin asset of [coinId]. */
    val nativeAsset: AssetId?,
    val coinId: String?,
    val decimals: Int?,
)

/** One row of a Ledger Live operations export. */
data class LedgerLiveRow(
    val line: Int,
    val atMillis: Long,
    val failed: Boolean,
    val ticker: String,
    val type: String,
    val amount: ExactDecimal,
    val fee: ExactDecimal?,
    val hash: String,
    val accountName: String,
    val accountKey: String,
)

/** A signed amount of one ticker with its role, before the ticker is resolved to an asset. */
data class LedgerLiveLeg(
    val ticker: String,
    val amount: ExactDecimal,
    val role: MovementRole,
)

/**
 * Ledger Live's operations export ("Export operations" in Ledger Live's settings). See docs/ledger-live-import.md.
 *
 * Ledger reports each operation's value as the account sees it: a native send's value includes its fee, a token send
 * is one row and its fee another (`FEES`) with the same hash, and a receipt's fee is the sender's.
 */
object LedgerLive {
    val HEADER =
        listOf(
            "Operation Date",
            "Status",
            "Currency Ticker",
            "Operation Type",
            "Operation Amount",
            "Operation Fees",
            "Operation Hash",
            "Account Name",
            "Account xpub",
            "Countervalue Ticker",
            "Countervalue at Operation Date",
            "Countervalue at CSV Export",
        )

    /** Operations that only lock, unlock or manage funds the account keeps: only their fee changes its balance. */
    val FEE_ONLY =
        setOf(
            "DELEGATE",
            "UNDELEGATE",
            "REDELEGATE",
            "STAKE",
            "UNSTAKE",
            "FREEZE",
            "UNFREEZE",
            "UNDELEGATE_RESOURCE",
            "WITHDRAW_UNBONDED",
            "WITHDRAW_UNSTAKED",
            "WITHDRAW_EXPIRE_UNFREEZE",
            "OPT_IN",
            "OPT_OUT",
            "UNKNOWN",
        )

    private fun evm(
        name: String,
        ticker: String,
        chainId: Long,
    ) = LedgerFamily(name, ticker, "eip155:$chainId", EvmAssets.native(chainId), null, 18)

    private fun coin(
        name: String,
        ticker: String,
        network: String?,
        coinId: String,
    ) = LedgerFamily(name, ticker, network, null, coinId, null)

    val FAMILIES: Map<String, LedgerFamily> =
        listOf(
            LedgerFamily("Bitcoin", "BTC", "bitcoin:mainnet", BITCOIN_ASSET, null, 8),
            evm("Ethereum", "ETH", 1),
            evm("Arbitrum", "ETH", 42161),
            evm("Base", "ETH", 8453),
            evm("OP Mainnet", "ETH", 10),
            evm("Optimism", "ETH", 10),
            evm("ZKsync", "ETH", 324),
            evm("Polygon", "POL", 137),
            evm("BNB Chain", "BNB", 56),
            evm("Avalanche C-Chain", "AVAX", 43114),
            LedgerFamily("Solana", "SOL", "solana:mainnet", SolanaIds.NATIVE, null, SolanaIds.NATIVE_DECIMALS),
            coin("Litecoin", "LTC", "litecoin:mainnet", "litecoin"),
            coin("Tron", "TRX", "tron:mainnet", "tron"),
            coin("Gram", "GRAM", "ton:mainnet", "the-open-network"),
            coin("TON", "TON", "ton:mainnet", "the-open-network"),
            coin("Cardano", "ADA", null, "cardano"),
            coin("XRP", "XRP", "xrp:mainnet", "ripple"),
            coin("NEAR", "NEAR", "near:mainnet", "near"),
            coin("Cosmos", "ATOM", null, "cosmos"),
            coin("Aptos", "APT", "aptos:mainnet", "aptos"),
            coin("Internet Computer", "ICP", null, "internet-computer"),
        ).associateBy { it.name }

    /** True when [text] starts with the export's header, whatever the order of rows. */
    fun detect(text: String): Boolean =
        text
            .removePrefix("")
            .substringBefore('\n')
            .trim()
            .split(',')
            .map { it.trim().removeSurrounding("\"") } == HEADER

    /** The family of an account named by Ledger ("Polygon 2"); null for a renamed account or an unsupported chain. */
    fun family(accountName: String): LedgerFamily? = FAMILIES[accountName.trim().replace(Regex("\\s+\\d+$"), "")]

    /** Ledger marks a second listing of a symbol with a trailing underscore (`USDT_`); the coin is the same. */
    fun cleanTicker(ticker: String): String = ticker.trim().trimEnd('_')

    /** Every row, with the line it came from; a row that cannot be read throws with its line. */
    fun parse(text: String): List<LedgerLiveRow> {
        val table = CsvImport.read(text)
        require(table.firstOrNull()?.map { it.trim() } == HEADER) { "This is not a Ledger Live operations export" }
        return table.drop(1).mapIndexed { index, cells ->
            val line = index + 2
            require(cells.size >= HEADER.size) { "Line $line has ${cells.size} columns instead of ${HEADER.size}" }

            fun cell(column: Int) = cells[column].trim()

            fun decimal(
                column: Int,
                name: String,
            ): ExactDecimal? =
                cell(column).takeIf { it.isNotEmpty() }?.let {
                    requireNotNull(runCatching { ExactDecimal.parse(it) }.getOrNull()) { "Line $line has an unreadable $name" }
                }
            LedgerLiveRow(
                line,
                requireNotNull(runCatching { Instant.parse(cell(0)).toEpochMilliseconds() }.getOrNull()) {
                    "Line $line has an unreadable date"
                },
                cell(1).equals("Failed", ignoreCase = true),
                cell(2),
                cell(3).uppercase(),
                decimal(4, "amount") ?: ExactDecimal.parse("0"),
                decimal(5, "fee")?.takeIf { it.coefficient.sign > 0 },
                cell(6),
                cell(7),
                cell(8),
            )
        }
    }

    /**
     * The balance changes one row makes in its account, or a reason it cannot be read. A failed operation and an
     * operation that only manages funds ([FEE_ONLY]) change the balance by their fee alone.
     */
    fun legs(
        row: LedgerLiveRow,
        family: LedgerFamily,
    ): Result<List<LedgerLiveLeg>> =
        runCatching {
            val ticker = cleanTicker(row.ticker)
            val native = ticker == family.ticker
            val fee = row.fee
            val zero = ExactDecimal.parse("0")

            fun feeLeg(value: ExactDecimal?) =
                listOfNotNull(value?.takeIf { it.coefficient.sign > 0 }?.let { LedgerLiveLeg(family.ticker, zero - it, MovementRole.FEE) })
            when {
                row.failed -> feeLeg(fee ?: row.amount.takeIf { row.type == "FEES" })
                row.type == "IN" ->
                    listOfNotNull(
                        row.amount.takeIf { it.coefficient.sign > 0 }?.let { LedgerLiveLeg(ticker, it, MovementRole.TRANSFER) },
                    )
                row.type == "OUT" -> {
                    require(row.amount.coefficient.sign >= 0) { "Line ${row.line} has a negative amount" }
                    if (native) {
                        val paid = fee ?: zero
                        require(row.amount >= paid) { "Line ${row.line} sends less than its fee" }
                        val sent = row.amount - paid
                        listOfNotNull(
                            sent.takeIf { it.coefficient.sign > 0 }?.let { LedgerLiveLeg(ticker, zero - it, MovementRole.TRANSFER) },
                        ) +
                            feeLeg(fee)
                    } else {
                        listOfNotNull(
                            row.amount.takeIf { it.coefficient.sign > 0 }?.let { LedgerLiveLeg(ticker, zero - it, MovementRole.TRANSFER) },
                        ) +
                            feeLeg(fee)
                    }
                }
                row.type == "FEES" -> feeLeg(row.amount)
                row.type == "REWARD" ->
                    listOfNotNull(row.amount.takeIf { it.coefficient.sign > 0 }?.let { LedgerLiveLeg(ticker, it, MovementRole.REWARD) }) +
                        feeLeg(fee)
                row.type in FEE_ONLY -> feeLeg(fee ?: row.amount.takeIf { it.coefficient.sign > 0 })
                else -> throw IllegalArgumentException(
                    "Line ${row.line} has an operation type Valroot does not read (${row.type.take(40)})",
                )
            }
        }

    /**
     * The kind of an activity with [legs]: a swap when value leaves in one asset and arrives in another, otherwise a
     * deposit, a reward or a payment (sends and fees).
     */
    fun kind(legs: List<LedgerLiveLeg>): ActivityKind {
        val moved = legs.filter { it.role != MovementRole.FEE }
        return when {
            moved.any { it.amount.coefficient.sign < 0 } &&
                moved.any { it.amount.coefficient.sign > 0 } &&
                moved.map { it.ticker }.distinct().size > 1 -> ActivityKind.TRADE
            moved.isNotEmpty() && moved.all { it.role == MovementRole.REWARD } -> ActivityKind.REWARD
            moved.isNotEmpty() && moved.all { it.amount.coefficient.sign > 0 } -> ActivityKind.DEPOSIT
            else -> ActivityKind.PAYMENT
        }
    }

    /** The stable key of a Ledger account: its family and the address or public key Ledger lists for it. */
    fun accountKey(
        family: String,
        key: String,
    ): String = sha256("ledger-live|$family|$key").take(16)

    /** The ID of an operation's activity in an account; the same operation always gets the same ID. */
    fun activityId(
        family: String,
        key: String,
        group: String,
    ): String = ID_PREFIX + sha256("ledger-live|$family|$key|$group").take(32)

    /** Prefix of every imported operation's activity ID. */
    const val ID_PREFIX = "ledger-live-"

    /** What groups an account's rows into one activity: the operation hash, or the row itself when it has none. */
    fun groupKey(row: LedgerLiveRow): String = row.hash.ifEmpty { "row|${row.atMillis}|${row.type}|${row.ticker}|${row.amount}|${row.fee}" }
}
