package io.valroot.core.exchange

import io.valroot.core.exchange.imports.EventMatcher
import io.valroot.core.exchange.imports.EventShape
import io.valroot.core.exchange.imports.EvidenceRole
import io.valroot.core.exchange.imports.GroupDecision
import io.valroot.core.exchange.imports.ImportedRecord
import io.valroot.core.exchange.imports.MatchKind
import io.valroot.core.exchange.imports.MatchOutcome
import io.valroot.core.exchange.imports.ProductFamily
import io.valroot.core.exchange.imports.RecordKind
import io.valroot.core.exchange.imports.RecordLeg
import io.valroot.core.exchange.imports.RecordStatus
import io.valroot.core.exchange.imports.StatementIdentity
import io.valroot.core.ledger.Activity
import io.valroot.core.ledger.ActivityKind
import io.valroot.core.ledger.MovementRole
import io.valroot.core.model.ActivityId
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.ExactInteger
import io.valroot.core.model.SourceRecordId
import io.valroot.core.model.parseBounded
import io.valroot.core.sortedByKeys
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Imported export records in an account's saved rows ([STREAM]), and how decoders settle them with API records.
 *
 * Every decode matches the imported events against the activities the API records gave ([EventMatcher]): a match
 * adds the file as a further source of that activity, an unmatched event becomes an activity of its own, and an
 * ambiguous or excluded group adds nothing until the user decides. Because every refresh decodes all rows again,
 * importing before or after the API reads the same events gives the same history.
 */
object ImportedEvents {
    const val STREAM = "file"

    /** The decimal places a statement format prints its amounts to, by report; others are compared exactly. */
    private val STATEMENT_PLACES = mapOf("binance.statement" to 8, "mexc.statement" to 8)

    /** Rows holding the user's decisions for ambiguous groups: key the group, payload the [GroupDecision] name. */
    const val DECISIONS = "file-decision"

    /** Whether [row] belongs to imports (an imported event or a decision) rather than to the exchange's API records. */
    fun owns(row: ExchangeRow): Boolean = row.stream == STREAM || row.stream == DECISIONS

    /** Coins the account's imported events move, so they get assets like the API records' coins. */
    fun coins(rows: List<ExchangeRow>): Set<String> =
        rows.filter { it.stream == STREAM }.flatMap { row -> parse(row.payload).legs.map { it.coin } }.toSet()

    /** The user's decisions for ambiguous groups, by group key. */
    fun decisions(rows: List<ExchangeRow>): Map<String, GroupDecision> =
        rows
            .filter { it.stream == DECISIONS }
            .mapNotNull { row -> runCatching { GroupDecision.valueOf(row.payload) }.getOrNull()?.let { row.key to it } }
            .toMap()

    /** Time windows within which equal events of a kind may be the same: file times have seconds; transfers settle later. */
    fun tolerance(kind: MatchKind): Long =
        when (kind) {
            MatchKind.IN, MatchKind.OUT, MatchKind.REWARD -> 86_400_000L
            else -> 1_999L
        }

    /**
     * How far apart equal events without a shared identifier may be and still be taken as one without asking. A report's
     * credit time can trail the transfer's by minutes; farther apart, they may be two transfers or two daily rewards of
     * the same amount, so the user decides.
     */
    fun automatic(kind: MatchKind): Long =
        when (kind) {
            MatchKind.IN, MatchKind.OUT, MatchKind.REWARD -> 3_600_000L
            else -> tolerance(kind)
        }

    /** The saved payload of [record]: everything decoding needs, without its cells (kept with the import's source rows). */
    fun payload(record: ImportedRecord): String =
        JsonObject(
            mapOf(
                "report" to JsonPrimitive(record.report),
                "family" to JsonPrimitive(record.family.name),
                "role" to JsonPrimitive(record.role.name),
                "kind" to JsonPrimitive(record.kind.name),
                "status" to JsonPrimitive(record.status.name),
                "at" to JsonPrimitive(record.atMillis),
                "legs" to
                    JsonArray(
                        record.legs.map {
                            JsonArray(listOf(JsonPrimitive(it.coin), JsonPrimitive(it.amount.toString()), JsonPrimitive(it.role.name)))
                        },
                    ),
                "wallet" to JsonPrimitive(record.wallet),
                "namespace" to JsonPrimitive(record.namespace),
                "id" to JsonPrimitive(record.nativeId),
                "details" to JsonObject(record.details.mapValues { JsonPrimitive(it.value) }),
            ),
        ).toString()

    /** A saved imported record, as decoding reads it back. */
    data class Stored(
        val report: String,
        val family: ProductFamily,
        val role: EvidenceRole,
        val kind: RecordKind,
        val status: RecordStatus,
        val atMillis: Long,
        val legs: List<RecordLeg>,
        val wallet: String?,
        val namespace: String?,
        val nativeId: String?,
        val details: Map<String, String>,
    ) {
        val moves: Boolean
            get() =
                role == EvidenceRole.PRIMARY &&
                    status == RecordStatus.COMPLETED &&
                    legs.isNotEmpty() &&
                    kind !in
                    setOf(
                        RecordKind.ORDER,
                        RecordKind.SNAPSHOT,
                        RecordKind.DERIVATIVE,
                        RecordKind.UNKNOWN,
                        RecordKind.INTERNAL_TRANSFER,
                    )
    }

    fun parse(payload: String): Stored {
        val o = Json.parseBounded(payload).jsonObject

        fun text(key: String) = (o[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
        return Stored(
            report = text("report")!!,
            family = ProductFamily.valueOf(text("family")!!),
            role = EvidenceRole.valueOf(text("role")!!),
            kind = RecordKind.valueOf(text("kind")!!),
            status = RecordStatus.valueOf(text("status")!!),
            atMillis =
                o
                    .getValue("at")
                    .jsonPrimitive.content
                    .toLong(),
            legs =
                o.getValue("legs").jsonArray.map { leg ->
                    val cells = leg.jsonArray.map { it.jsonPrimitive.content }
                    RecordLeg(cells[0], ExactDecimal.parse(cells[1]), MovementRole.valueOf(cells[2]))
                },
            wallet = text("wallet"),
            namespace = text("namespace"),
            nativeId = text("id"),
            details = (o["details"] as? JsonObject).orEmpty().mapValues { it.value.jsonPrimitive.content },
        )
    }

    /** The match kind of an imported record. */
    fun matchKind(record: Stored): MatchKind =
        when (record.kind) {
            RecordKind.TRADE, RecordKind.CONVERT -> MatchKind.TRADE
            RecordKind.DEPOSIT, RecordKind.CARD_REFUND -> MatchKind.IN
            RecordKind.WITHDRAWAL, RecordKind.CARD_PAYMENT, RecordKind.PAYMENT -> MatchKind.OUT
            RecordKind.FUTURES_IN -> MatchKind.FUTURES_IN
            RecordKind.FUTURES_OUT -> MatchKind.FUTURES_OUT
            RecordKind.REWARD -> MatchKind.REWARD
            RecordKind.FEE -> MatchKind.FEE
            else -> MatchKind.OTHER
        }

    /** The match kind of an activity an API record gave. */
    private fun matchKind(
        activity: Activity,
        principal: Map<String, ExactDecimal>,
    ): MatchKind =
        when {
            ":futures:" in activity.id.value && principal.values.all { it.coefficient.sign < 0 } -> MatchKind.FUTURES_IN
            ":futures:" in activity.id.value && principal.values.all { it.coefficient.sign > 0 } -> MatchKind.FUTURES_OUT
            activity.kind == ActivityKind.TRADE -> MatchKind.TRADE
            activity.kind == ActivityKind.REWARD -> MatchKind.REWARD
            principal.isEmpty() -> MatchKind.FEE
            principal.values.all { it.coefficient.sign > 0 } -> MatchKind.IN
            principal.values.all { it.coefficient.sign < 0 } -> MatchKind.OUT
            else -> MatchKind.OTHER
        }

    /**
     * Adds the account's imported events to [ledger], which already holds the activities of its API records. Call before
     * the decoder fills balances, so openings follow the imported history.
     *
     * Detailed records (fills, deposit and withdrawal histories) settle first, each against the API activities. Statement
     * rows then settle against everything detailed: a second's trade and convert rows together against the trades of
     * that second, net of fees, and every other statement row on its own by its net change.
     */
    internal fun apply(
        ledger: ExchangeLedgerBuilder,
        rows: List<ExchangeRow>,
    ) {
        val parsed = rows.filter { it.stream == STREAM }.map { it to parse(it.payload) }
        val all = parsed.filter { it.second.moves }
        earnIncome(ledger, parsed.filter { isEarn(it.second.report, it.second.details) })
        if (all.isEmpty()) return
        val decisions = decisions(rows)
        val (imported, copies) = withoutCopies(all)
        val (statement, detailed) = imported.partition { it.second.details["statement"] == "1" }
        // One report at a time, so a report's records also settle against those of reports settled before it.
        detailed
            .groupBy { it.second.report }
            .sortedByKeys()
            .values
            .forEach { settle(ledger, it, decisions, net = false) }
        val (trades, others) = statement.partition { it.second.kind == RecordKind.TRADE || it.second.kind == RecordKind.CONVERT }
        settleTradeSeconds(ledger, trades)
        settle(ledger, others, decisions, net = true)
        // A copy is further evidence for whatever its original became.
        copies.forEach { (copy, original) ->
            val outcome = ledger.imports[original.key]
            val activity =
                when (outcome) {
                    is ImportOutcome.New -> outcome.activity
                    is ImportOutcome.Same -> outcome.activity
                    else -> null
                }
            activity?.let { ledger.addSource(it, SourceRecordId(copy.source)) }
            ledger.imports[copy.key] = activity?.let { ImportOutcome.Same(it) } ?: outcome ?: ImportOutcome.CoinPending
        }
    }

    /** A Binance Simple Earn subscription or redemption: saved, though it moves nothing, so its income can be derived. */
    internal fun isEarn(
        report: String,
        details: Map<String, String>,
    ): Boolean = report == "binance.statement" && details["operation"] in io.valroot.core.exchange.binance.BinanceExports.EARN_OPERATIONS

    /**
     * Simple Earn income that only shows as redemptions exceeding subscriptions: income credited to the product comes back
     * to Spot or Funding with the principal. Over every Earn row the account has saved, whatever file or import it came
     * from, per coin (Flexible and Locked together, since a locked subscription that matures moves into Flexible without
     * passing through Spot) and in time order with a moment's subscriptions first, a redemption beyond what is still
     * subscribed is a reward. Each reward is named after its redemption's row, so deriving again replaces it. A statement
     * history that starts after a subscription shows that subscription's redemption as income.
     */
    private fun earnIncome(
        ledger: ExchangeLedgerBuilder,
        rows: List<Pair<ExchangeRow, Stored>>,
    ) {
        rows
            .flatMap { (row, record) -> record.legs.map { leg -> Triple(row, record, leg) } }
            .groupBy { it.third.coin }
            .forEach { (coin, entries) ->
                var held = ExactDecimal(ExactInteger.ZERO, 0)
                entries
                    .sortedWith(compareBy({ it.second.atMillis }, { it.third.amount.coefficient.sign }, { it.first.key }))
                    .forEach { (row, record, leg) ->
                        if (leg.amount.coefficient.sign < 0) {
                            held -= leg.amount
                            return@forEach
                        }
                        val principal = if (leg.amount < held) leg.amount else held
                        held -= principal
                        val income = leg.amount - principal
                        if (income.coefficient.sign > 0) {
                            ledger.build("$STREAM:${row.key}:income", record.atMillis, setOf(SourceRecordId(row.source))) {
                                add(coin, income, MovementRole.REWARD)
                                ActivityKind.REWARD
                            }
                        }
                    }
            }
    }

    /** Keeps one ledger record for each statement occurrence, with copies attached as further evidence. */
    private fun withoutCopies(
        records: List<Pair<ExchangeRow, Stored>>,
    ): Pair<List<Pair<ExchangeRow, Stored>>, List<Pair<ExchangeRow, ExchangeRow>>> {
        val kept = mutableListOf<Pair<ExchangeRow, Stored>>()
        val copies = mutableListOf<Pair<ExchangeRow, ExchangeRow>>()
        val byKey = records.associate { (row, _) -> row.key to row }
        records.forEach { pair ->
            val original = pair.second.details[StatementIdentity.CANONICAL_KEY]?.let(byKey::get)
            if (original == null) {
                kept += pair
            } else {
                copies += pair.first to original
            }
        }
        return kept to copies
    }

    /** One movement total per asset, in atomic units; fees count when [net]. */
    private fun totals(
        activity: Activity,
        net: Boolean,
    ): Map<String, ExactDecimal> =
        activity.movements
            .filter { net || it.role != MovementRole.FEE }
            .groupBy { it.amount.assetId.value }
            .mapValues { (_, list) -> ExactDecimal(list.fold(ExactInteger.ZERO) { sum, m -> sum + m.amount.atomicUnits }, 0) }
            .filterValues { it.coefficient.sign != 0 }

    /** A record's legs per asset in atomic units; null while a coin has no asset or an amount is finer than its decimals. */
    private fun totals(
        ledger: ExchangeLedgerBuilder,
        record: Stored,
        net: Boolean,
    ): Map<String, ExactDecimal>? {
        val sums = mutableMapOf<String, ExactInteger>()
        record.legs.filter { net || it.role != MovementRole.FEE }.forEach { leg ->
            val asset = ledger.assetOf(leg.coin) ?: return null
            val atomic = ledger.atomicOf(leg.coin, leg.amount) ?: return null
            sums[asset.value] = (sums[asset.value] ?: ExactInteger.ZERO) + atomic
        }
        return sums.mapValues { ExactDecimal(it.value, 0) }.filterValues { it.coefficient.sign != 0 }
    }

    /** Matches [records] against the ledger's activities and builds the new ones. */
    private fun settle(
        ledger: ExchangeLedgerBuilder,
        records: List<Pair<ExchangeRow, Stored>>,
        decisions: Map<String, GroupDecision>,
        net: Boolean,
    ) {
        if (records.isEmpty()) return
        val existing =
            ledger.activities.map { activity ->
                val ids =
                    setOfNotNull(ledger.transfers[activity.id]?.txId?.let { "txid:${io.valroot.core.model.TransactionIds.normalize(it)}" })
                EventShape(
                    activity.id.value,
                    ledger.importedKinds[activity.id] ?: matchKind(activity, totals(activity, net = false)),
                    activity.occurredAtEpochMillis,
                    totals(activity, net),
                    ids,
                    ledger.transfers[activity.id]?.chain?.let(io.valroot.core.model.TransactionChains::matchingBoundary),
                )
            }
        val shapes =
            records.mapNotNull { (row, record) ->
                val principal =
                    totals(ledger, record, net) ?: run {
                        ledger.imports[row.key] = ImportOutcome.CoinPending
                        return@mapNotNull null
                    }
                val ids =
                    setOfNotNull(
                        record.details["txid"]?.takeIf { it.isNotBlank() }?.let {
                            "txid:${io.valroot.core.model.TransactionIds.normalize(
                                it,
                            )}"
                        },
                    )
                EventShape(
                    row.key,
                    matchKind(record),
                    record.atMillis,
                    principal,
                    ids,
                    record.details["network"]?.let(io.valroot.core.model.TransactionChains::matchingBoundary),
                )
            }
        val outcomes = EventMatcher.match(shapes, existing, ::tolerance, decisions, ::automatic)
        records.forEach { (row, record) ->
            when (val outcome = outcomes[row.key]) {
                is MatchOutcome.Same -> {
                    val activity = ActivityId(outcome.existing)
                    ledger.addSource(activity, SourceRecordId(row.source))
                    addTransferEvidence(ledger, activity, record)
                    ledger.imports[row.key] = ImportOutcome.Same(activity)
                }
                MatchOutcome.New -> build(ledger, row, record)
                is MatchOutcome.Ambiguous ->
                    ledger.imports[row.key] =
                        ImportOutcome.Ambiguous(outcome.group, outcome.records, outcome.candidates)
                is MatchOutcome.Excluded -> ledger.imports[row.key] = ImportOutcome.Excluded(outcome.group)
                null -> Unit
            }
        }
    }

    /**
     * Statement trade, convert and dust rows of each second, together, against the trades they record: equal net changes
     * make the statement further evidence; no trades make the rows the trade; anything else is reported and left out, so
     * a trade is never counted twice. A statement can record a fill in the second after the fill's own time, so the
     * trades of that second, of the second before, or of both are tried, in that order, among trades no earlier second
     * of the statement has already matched. Only fills and API trades are candidates, never a trade built from other
     * statement rows. Amounts agree within the rounding of the places the statement's format prints ([STATEMENT_PLACES]);
     * a report without a known precision must agree exactly.
     */
    private fun settleTradeSeconds(
        ledger: ExchangeLedgerBuilder,
        records: List<Pair<ExchangeRow, Stored>>,
    ) {
        val claimed = mutableSetOf<ActivityId>()
        // Taken before any statement row is built, so a trade made from statement rows is never evidence for others.
        val candidates = ledger.activities.filter { it.kind == ActivityKind.TRADE }

        fun tradesIn(
            from: Long,
            until: Long,
        ) = candidates.filter { it.id !in claimed && it.occurredAtEpochMillis >= from && it.occurredAtEpochMillis < until }
        records.groupBy { it.second.atMillis }.sortedByKeys().forEach { (second, group) ->
            val nearby = tradesIn(second - 1_000, second + 1_000)
            if (nearby.isEmpty()) {
                group.forEach { (row, record) -> build(ledger, row, record) }
                return@forEach
            }
            if (group.any { (_, record) -> totals(ledger, record, net = true) == null }) {
                group.forEach { (row, _) -> ledger.imports[row.key] = ImportOutcome.CoinPending }
                return@forEach
            }
            val statementTotals = mutableMapOf<String, ExactInteger>()
            group.forEach { (_, record) ->
                val totals = totals(ledger, record, net = true) ?: return@forEach
                totals.forEach { (asset, amount) ->
                    statementTotals[asset] =
                        (statementTotals[asset] ?: ExactInteger.ZERO) + amount.coefficient
                }
            }

            fun sums(trades: List<Activity>): Map<String, ExactInteger> {
                val tradeTotals = mutableMapOf<String, ExactInteger>()
                trades.forEach { trade ->
                    totals(trade, net = true).forEach { (asset, amount) ->
                        tradeTotals[asset] =
                            (tradeTotals[asset] ?: ExactInteger.ZERO) + amount.coefficient
                    }
                }
                return tradeTotals.filterValues { it.sign != 0 }
            }
            val wanted = statementTotals.filterValues { it.sign != 0 }
            // A statement prints each amount rounded to the places its format has, while fills can be finer; each of its
            // rows may differ from the fills by one unit of the last place.
            val slack = mutableMapOf<String, ExactInteger>()
            group.forEach { (_, record) ->
                val places = STATEMENT_PLACES[record.report] ?: return@forEach
                record.legs.groupBy { it.coin }.forEach { (coin, legs) ->
                    val asset = ledger.assetOf(coin)?.value ?: return@forEach
                    val unit = ledger.atomicOf(coin, ExactDecimal(ExactInteger.parse("1"), places)) ?: ExactInteger.ZERO
                    slack[asset] = (slack[asset] ?: ExactInteger.ZERO) + unit * ExactInteger.parse(legs.size.toString())
                }
            }

            fun agrees(totals: Map<String, ExactInteger>) =
                (wanted.keys + totals.keys).all { asset ->
                    val difference = (wanted[asset] ?: ExactInteger.ZERO) - (totals[asset] ?: ExactInteger.ZERO)
                    val magnitude = if (difference.sign < 0) -difference else difference
                    magnitude <= (slack[asset] ?: ExactInteger.ZERO)
                }
            val sameSecond = tradesIn(second, second + 1_000)
            val trades =
                listOf(sameSecond, tradesIn(second - 1_000, second), nearby)
                    .firstOrNull { it.isNotEmpty() && agrees(sums(it)) }
            if (trades == null && sameSecond.isEmpty()) {
                // Only earlier trades, none of them this statement's: the rows are a trade of their own (a dust conversion).
                group.forEach { (row, record) -> build(ledger, row, record) }
                return@forEach
            }
            if (trades != null) {
                claimed += trades.map { it.id }
                group.forEach { (row, _) ->
                    trades.forEach { ledger.addSource(it.id, SourceRecordId(row.source)) }
                    ledger.imports[row.key] = ImportOutcome.Same(trades.first().id)
                }
            } else {
                group.forEach { (row, _) -> ledger.imports[row.key] = ImportOutcome.Conflict }
                ledger.failures +=
                    "A statement differs from the trades at ${kotlin.time.Instant.fromEpochMilliseconds(
                        second,
                    )}; those statement rows were left out"
            }
        }
    }

    private fun build(
        ledger: ExchangeLedgerBuilder,
        row: ExchangeRow,
        record: Stored,
    ) {
        val id =
            ledger.build("$STREAM:${row.key}", record.atMillis, setOf(SourceRecordId(row.source))) {
                record.legs.forEach { leg ->
                    if (leg.role ==
                        MovementRole.FEE
                    ) {
                        fee(leg.coin, ExactDecimal(-leg.amount.coefficient, leg.amount.scale))
                    } else {
                        add(leg.coin, leg.amount, leg.role)
                    }
                }
                activityKind(record.kind)
            }
        if (id != null) {
            ledger.importedKinds[id] = matchKind(record)
            addTransferEvidence(ledger, id, record)
        }
        ledger.imports[row.key] = id?.let { ImportOutcome.New(it) } ?: ImportOutcome.CoinPending
    }

    /** Transfer identifiers supplied by supporting records also belong to the matched activity. */
    private fun addTransferEvidence(
        ledger: ExchangeLedgerBuilder,
        activity: ActivityId,
        record: Stored,
    ) {
        if (record.kind !in setOf(RecordKind.DEPOSIT, RecordKind.WITHDRAWAL)) return
        val txid = record.details["txid"]?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val existing = ledger.transfers[activity]
        if (existing == null || existing.txId.isBlank()) {
            ledger.transfers[activity] = ExchangeTransfer(record.details["network"].orEmpty(), txid)
        } else if (io.valroot.core.model.TransactionIds
                .normalize(existing.txId) ==
            io.valroot.core.model.TransactionIds
                .normalize(txid) &&
            existing.chain.isBlank()
        ) {
            ledger.transfers[activity] = existing.copy(chain = record.details["network"].orEmpty())
        }
    }

    private fun activityKind(kind: RecordKind): ActivityKind =
        when (kind) {
            RecordKind.TRADE, RecordKind.CONVERT -> ActivityKind.TRADE
            RecordKind.DEPOSIT, RecordKind.CARD_REFUND -> ActivityKind.DEPOSIT
            RecordKind.WITHDRAWAL, RecordKind.FUTURES_IN, RecordKind.FUTURES_OUT -> ActivityKind.TRANSFER
            RecordKind.CARD_PAYMENT, RecordKind.PAYMENT -> ActivityKind.PAYMENT
            RecordKind.REWARD -> ActivityKind.REWARD
            else -> ActivityKind.OTHER
        }
}
