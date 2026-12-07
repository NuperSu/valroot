package io.valroot.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.application.PortfolioSnapshot
import io.valroot.core.futures.FuturesCash
import io.valroot.core.futures.FuturesCashKind
import io.valroot.core.futures.FuturesClosedPosition
import io.valroot.core.futures.FuturesFill
import io.valroot.core.futures.FuturesOrder
import io.valroot.core.futures.FuturesPnl
import io.valroot.core.futures.FuturesPosition
import io.valroot.core.futures.FuturesRecord
import io.valroot.core.futures.FuturesRecordKind
import io.valroot.core.model.AccountId
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** What the detail dialog shows: a position, or a record of an account. */
private sealed interface FuturesDetail {
    data class Position(
        val account: FuturesScopeAccount,
        val position: FuturesPosition,
    ) : FuturesDetail

    data class Record(
        val account: AccountId,
        val record: FuturesRecord,
    ) : FuturesDetail
}

/**
 * Futures positions, orders and history of [accounts]. Every figure Valroot has is shown, each account with what its
 * figures are as of and what its history covers; a failed read or a gap is shown next to the data still available.
 * [data] lets the view open the import workflow; without it, it says where imports are. [changed] tells the view that
 * opened it when an import or a re-read changed saved data.
 */
@Composable
internal fun FuturesDialog(
    app: PortfolioApplication,
    host: PlatformActions,
    title: String,
    accounts: List<FuturesScopeAccount>,
    data: PortfolioSnapshot?,
    changed: () -> Unit,
    close: () -> Unit,
) {
    var tab by rememberSaveable { mutableStateOf(FuturesTab.POSITIONS) }
    var range by rememberSaveable { mutableStateOf(FuturesRange.ALL) }
    var historyKind by rememberSaveable { mutableStateOf(FuturesHistoryKind.CASH) }
    var limit by rememberSaveable { mutableIntStateOf(PAGE) }
    var query by rememberSaveable { mutableStateOf("") }
    var oldestFirst by rememberSaveable { mutableStateOf(false) }
    var importing by rememberSaveable { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var loaded by remember { mutableStateOf<FuturesData?>(null) }
    var failed by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf<List<Pair<AccountId, FuturesRecord>>?>(null) }
    var historyFailed by remember { mutableStateOf(false) }
    var detail by remember { mutableStateOf<FuturesDetail?>(null) }
    val revision by host.dataRevision.collectAsState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(app, accounts, range, revision, reload) {
        val now =
            kotlin.time.Clock.System
                .now()
                .toEpochMilliseconds()
        loaded = null
        val result = host.loadOrNull { loadFutures(app, accounts, range, now) }
        failed = result == null
        if (result != null) loaded = result
    }
    LaunchedEffect(app, accounts, range, tab, historyKind, query, oldestFirst, limit, revision, reload) {
        history = null
        historyFailed = false
        if (tab == FuturesTab.POSITIONS) return@LaunchedEffect
        if (query.isNotBlank()) kotlinx.coroutines.delay(150)
        val ids = accounts.map { it.id }
        val kind = if (tab == FuturesTab.ORDERS) FuturesRecordKind.ORDER else historyKind.kind
        val from =
            range.startAt(
                kotlin.time.Clock.System
                    .now()
                    .toEpochMilliseconds(),
            )
        val context = coroutineContext
        history =
            host.loadOrNull {
                futuresRecordPage(query, limit) { offset, count ->
                    context.ensureActive()
                    app.futures.records(ids, kind, from, limit = count, offset = offset, oldestFirst = oldestFirst)
                }
            }
        historyFailed = history == null
    }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        // On a phone the view takes the whole screen, so it never shows as a card over the screen that opened it.
        BoxWithConstraints {
            val phone = maxWidth < 700.dp
            Surface(
                if (phone) {
                    Modifier.fillMaxSize().testTag("futures-dialog")
                } else {
                    Modifier
                        .widthIn(max = 1000.dp)
                        .fillMaxWidth()
                        .padding(12.dp)
                        .height(maxHeight.coerceAtMost(920.dp) - 24.dp)
                        .testTag("futures-dialog")
                },
                shape =
                    if (phone) {
                        androidx.compose.foundation.shape
                            .RoundedCornerShape(0.dp)
                    } else {
                        MaterialTheme.shapes.large
                    },
                color = MaterialTheme.colorScheme.surface,
            ) {
                BoxWithConstraints {
                    val wide = maxWidth >= 700.dp
                    // Navigation and period remain visible while records scroll.
                    Column {
                        Row(
                            Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 20.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                title,
                                fontSize = 23.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f).semantics { heading() },
                            )
                            TextButton(onClick = close) { Text("Close") }
                        }
                        Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Choices(FuturesRange.entries, range, { it.label }, "futures-range") {
                                range = it
                                limit = PAGE
                            }
                            Choices(FuturesTab.entries, tab, { it.label }, "futures-tab", Role.Tab) {
                                tab = it
                                limit = PAGE
                            }
                            if (tab == FuturesTab.HISTORY) {
                                Choices(FuturesHistoryKind.entries, historyKind, { it.label }, "futures-history") {
                                    historyKind = it
                                    limit =
                                        PAGE
                                }
                            }
                            if (tab != FuturesTab.POSITIONS) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(query, {
                                        query = it
                                        limit = PAGE
                                    }, label = {
                                        Text(
                                            "Filter instrument, venue or status",
                                        )
                                    }, singleLine = true, modifier = Modifier.weight(1f).testTag("futures-filter"))
                                    TextButton(
                                        onClick = {
                                            oldestFirst = !oldestFirst
                                            limit = PAGE
                                        },
                                        modifier =
                                            Modifier.testTag(
                                                "futures-sort",
                                            ),
                                    ) { Text(if (oldestFirst) "Oldest first" else "Newest first") }
                                }
                            }
                        }
                        Column(
                            Modifier
                                .weight(1f)
                                .padding(start = 20.dp, end = 20.dp, bottom = 20.dp, top = 12.dp)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            if (accounts.isEmpty()) {
                                Text(
                                    "No exchange accounts are in this view. Connect or import an exchange account first.",
                                    color = Muted,
                                )
                            }
                            if (failed) {
                                Text("Futures could not be loaded.", color = MaterialTheme.colorScheme.error)
                                TextButton(onClick = { reload++ }) { Text("Try again") }
                            }
                            val current = loaded
                            if (current == null && !failed) Text("Loading futures…", color = Muted)
                            if (current != null) {
                                val openRecord: (AccountId, FuturesRecord) -> Unit = { account, record ->
                                    detail = FuturesDetail.Record(account, record)
                                }
                                when (tab) {
                                    FuturesTab.POSITIONS ->
                                        Positions(current, wide) { account, position ->
                                            detail =
                                                FuturesDetail.Position(account, position)
                                        }
                                    FuturesTab.ORDERS -> {
                                        Orders(current, wide, query, oldestFirst, openRecord)
                                        Text("Order history", fontWeight = FontWeight.SemiBold)
                                    }
                                    FuturesTab.HISTORY -> Unit
                                }
                                if (tab != FuturesTab.POSITIONS) {
                                    val page = history
                                    when {
                                        page != null -> Records(page, limit, { limit += PAGE }, openRecord)
                                        historyFailed -> {
                                            Text("History could not be loaded.", color = MaterialTheme.colorScheme.error)
                                            TextButton(onClick = { reload++ }) { Text("Retry history") }
                                        }
                                        else -> Text("Loading history…", color = Muted)
                                    }
                                }
                                PnlCard(current.pnl, range)
                                CoverageCard(current, data != null, onImport = { importing = true }) {
                                    scope.launch {
                                        host.loadOrNull { app.exchangeImports.rereadFutures() }
                                        reload++
                                        changed()
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        detail?.let { FuturesDetailDialog(app, host, it, accounts) { detail = null } }
        if (importing && data != null) {
            ExchangeImportDialog(app, host, data, {
                importing = false
                reload++
            }) {
                reload++
                changed()
            }
        }
    }
}

private const val PAGE = 50

@Composable
private fun <T> Choices(
    options: List<T>,
    selected: T,
    label: (T) -> String,
    tag: String,
    role: Role = Role.RadioButton,
    onSelect: (T) -> Unit,
) {
    val c = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { option ->
            val on = option == selected
            Box(
                Modifier
                    .clip(CircleShape)
                    .background(if (on) c.surfaceVariant else Color.Transparent)
                    .border(1.dp, c.surfaceVariant, CircleShape)
                    .selectable(selected = on, role = role) { onSelect(option) }
                    .testTag("$tag-${label(option)}")
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) { Text(label(option), fontSize = 13.sp) }
        }
    }
}

@Composable
private fun Card(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) { content() }
}

private val RESULT_KINDS =
    listOf(
        FuturesCashKind.REALIZED to "Realized",
        FuturesCashKind.FUNDING to "Funding",
        FuturesCashKind.FEE to "Fees",
        FuturesCashKind.REBATE to "Rebates",
        FuturesCashKind.LIQUIDATION to "Liquidation",
        FuturesCashKind.DELIVERY to "Delivery",
    )

@Composable
private fun PnlCard(
    pnl: List<FuturesPnl>,
    range: FuturesRange,
) {
    val hidden = LocalAmountsHidden.current
    Card {
        Text("Results · ${range.label.lowercase()}", fontWeight = FontWeight.SemiBold)
        if (pnl.isEmpty()) Text("No futures results recorded in this period.", color = Muted, fontSize = 13.sp)
        pnl.forEach { result ->
            Column(Modifier.testTag("futures-pnl-${result.asset}"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    "Net result: ${"${futuresAmount(result.net, signed = true)} ${result.asset}".hiddenIf(hidden)}",
                    fontWeight = FontWeight.Medium,
                )
                RESULT_KINDS.filter { it.first in result.components }.forEach { (kind, label) ->
                    Text(
                        "$label: ${"${futuresAmount(result.components[kind], signed = true)} ${result.asset}".hiddenIf(hidden)}",
                        fontSize = 12.sp,
                    )
                }
                result.components[FuturesCashKind.TRANSFER]?.let {
                    Text("Transfers, not results: ${futuresAmount(it, signed = true).hiddenIf(hidden)}", fontSize = 12.sp, color = Muted)
                }
                result.components[FuturesCashKind.OTHER]?.let {
                    Text(
                        "Other changes, not counted: ${futuresAmount(it, signed = true).hiddenIf(hidden)}",
                        fontSize = 12.sp,
                        color = Muted,
                    )
                }
                Text(
                    buildString {
                        val venues = result.venues.joinToString { it.label }.ifEmpty { "no ledger records" }
                        append("Coverage: $venues records, ${date(result.firstAtMillis)} to ${date(result.lastAtMillis)}")
                        if (result.estimated > 0) append(" · provisional total due to overlapping reports")
                        if (result.possibleCopies > 0) {
                            val copies = if (result.possibleCopies == 1) "copy" else "copies"
                            append(" · ${result.possibleCopies} possible $copies counted once")
                        }
                    },
                    fontSize = 12.sp,
                    color = Muted,
                )
            }
        }
    }
}

@Composable
private fun Positions(
    data: FuturesData,
    wide: Boolean,
    onPosition: (FuturesScopeAccount, FuturesPosition) -> Unit,
) {
    val hidden = LocalAmountsHidden.current
    data.accounts.forEach { state ->
        Card {
            Text(accountTitle(state.account.label, state.account.venue.label), fontWeight = FontWeight.SemiBold)
            Text(
                state.status,
                fontSize = 12.sp,
                color = if (state.failed) MaterialTheme.colorScheme.error else Muted,
                modifier = Modifier.testTag("futures-status-${state.account.id.value}"),
            )
            state.snapshot?.let { snapshot ->
                snapshot.equity.forEach { (asset, value) -> Text("Equity: ${"${futuresAmount(value)} $asset".hiddenIf(hidden)}") }
                snapshot.positions
                    .groupBy { it.asset }
                    .forEach { (asset, positions) ->
                        val known = positions.mapNotNull { it.unrealized }
                        if (known.isNotEmpty()) {
                            val total = known.reduce { a, b -> a + b }
                            Text(
                                "Unrealized: ${"${futuresAmount(total, signed = true)} ${asset.orEmpty()}".trim().hiddenIf(hidden)}" +
                                    if (known.size < positions.size) " · ${positions.size - known.size} positions without a value" else "",
                            )
                        }
                    }
                if (snapshot.positions.isEmpty()) Text("No open positions.", color = Muted, fontSize = 13.sp)
                if (wide &&
                    snapshot.positions.isNotEmpty()
                ) {
                    FuturesColumns(listOf("Instrument / side", "Size", "Entry", "Value", "Unrealized"), heading = true)
                }
                snapshot.positions.forEach { position -> PositionRow(position, wide) { onPosition(state.account, position) } }
            }
        }
    }
}

@Composable
private fun PositionRow(
    position: FuturesPosition,
    wide: Boolean,
    onClick: () -> Unit,
) {
    val hidden = LocalAmountsHidden.current
    val side =
        position.side.name
            .lowercase()
            .replaceFirstChar { it.uppercase() }
    val figures =
        listOf(
            "size ${futuresAmount(position.size).hiddenIf(hidden)}",
            "entry ${futuresAmount(position.entry).hiddenIf(hidden)}",
            "value ${futuresAmount(position.notional).hiddenIf(hidden)}",
            "unrealized ${"${futuresAmount(position.unrealized, signed = true)} ${position.asset.orEmpty()}".trim().hiddenIf(hidden)}",
        ) + listOfNotNull(position.leverage, position.liquidation?.let { "liquidation ${futuresAmount(it).hiddenIf(hidden)}" })
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(
                role = Role.Button,
                onClick = onClick,
            ).padding(vertical = 6.dp)
            .testTag("futures-position-${position.instrument}"),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        if (wide) {
            val unit = position.asset.orEmpty()

            fun value(
                amount: io.valroot.core.model.ExactDecimal?,
                signed: Boolean = false,
            ) = "${futuresAmount(amount, signed)} $unit".trim().hiddenIf(hidden)
            FuturesColumns(
                listOf(
                    "${position.instrument} · $side",
                    futuresAmount(position.size).hiddenIf(hidden),
                    futuresAmount(position.entry).hiddenIf(hidden),
                    futuresAmount(position.notional).hiddenIf(hidden),
                    value(position.unrealized, true),
                ),
            )
            Text(
                listOfNotNull(
                    position.leverage?.let {
                        "Leverage: $it"
                    },
                    position.liquidation?.let {
                        "Liquidation price: ${futuresAmount(it).hiddenIf(hidden)}"
                    },
                ).joinToString(" · "),
                fontSize = 12.sp,
                color = Muted,
            )
        } else {
            Text("${position.instrument} · $side", fontWeight = FontWeight.Medium)
            figures.chunked(2).forEach { Text(it.joinToString(" · "), fontSize = 12.sp) }
        }
    }
}

@Composable
private fun Orders(
    data: FuturesData,
    wide: Boolean,
    query: String,
    oldestFirst: Boolean,
    onRecord: (AccountId, FuturesRecord) -> Unit,
) {
    Text("Working orders", fontWeight = FontWeight.SemiBold)
    val working =
        data.accounts.flatMap { state ->
            state.snapshot
                ?.orders
                .orEmpty()
                .map { state.account.id to it }
        }
    if (working.isEmpty()) {
        Text(
            if (data.accounts.any { it.snapshot != null }) "No working orders." else "No current read of working orders.",
            color = Muted,
            fontSize = 13.sp,
        )
    }
    if (wide && working.isNotEmpty()) FuturesColumns(listOf("Instrument / side", "Size", "Price", "Filled", "Status"), heading = true)
    futuresVisibleRecords(working, query, oldestFirst).forEach { (account, order) ->
        if (wide) OrderRow(account, order as FuturesOrder, onRecord) else RecordRow(account, order, onRecord)
    }
}

@Composable
private fun Records(
    records: List<Pair<AccountId, FuturesRecord>>,
    limit: Int,
    more: () -> Unit,
    onRecord: (AccountId, FuturesRecord) -> Unit,
) {
    if (records.isEmpty()) Text("No matching records.", color = Muted, fontSize = 13.sp)
    records.take(limit).forEach { (account, record) -> RecordRow(account, record, onRecord) }
    if (records.size > limit) TextButton(onClick = more, modifier = Modifier.testTag("futures-more")) { Text("Show more") }
}

@Composable
private fun RecordRow(
    account: AccountId,
    record: FuturesRecord,
    onRecord: (AccountId, FuturesRecord) -> Unit,
) {
    val (title, line) = recordLines(record, LocalAmountsHidden.current)
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button) {
                onRecord(account, record)
            }.padding(vertical = 6.dp)
            .testTag("futures-row-${record.key}"),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(title, fontWeight = FontWeight.Medium, fontSize = 14.sp)
        Text("${date(record.atMillis)} · ${record.venue.label} · $line", fontSize = 12.sp, color = Muted)
    }
}

/** A record's title and its figures, with amounts, sizes and prices hidden when [hidden]. */
private fun recordLines(
    record: FuturesRecord,
    hidden: Boolean,
): Pair<String, String> {
    fun amount(
        value: io.valroot.core.model.ExactDecimal?,
        signed: Boolean = false,
    ) = futuresAmount(value, signed).hiddenIf(hidden)
    val instrument = record.instrument.ifBlank { record.venue.label }
    return when (record) {
        is FuturesCash ->
            "${record.label.ifBlank { record.cashKind.name.lowercase() }} · $instrument" to
                "${amount(record.amount, true)} ${record.asset}"
        is FuturesFill ->
            "$instrument · ${record.direction}" to
                "${amount(record.size)} at ${amount(record.price)}" +
                record.realized
                    ?.takeIf { it.coefficient.sign != 0 }
                    ?.let { " · result ${amount(it, true)}" }
                    .orEmpty() +
                record.fee?.let { " · fee ${amount(it)} ${record.feeAsset.orEmpty()}" }.orEmpty()
        is FuturesClosedPosition ->
            "$instrument · ${record.side?.name?.lowercase() ?: "position"} closed" +
                record.origin
                    .takeIf { it.isNotBlank() }
                    ?.let { " · $it" }
                    .orEmpty() to
                "${amount(record.size)} · ${amount(record.entry)} to ${amount(record.exit)} · result ${amount(record.realized, true)}"
        is FuturesOrder ->
            "$instrument · ${record.direction} ${record.type}".trim() to
                "${amount(
                    record.size,
                )} at ${amount(record.price)} · filled ${amount(record.filled)} · ${orderStatus(record.status)}"
    }
}

@Composable
private fun CoverageCard(
    data: FuturesData,
    canImport: Boolean,
    onImport: () -> Unit,
    onReread: () -> Unit,
) {
    Card {
        Text("What this covers", fontWeight = FontWeight.SemiBold, modifier = Modifier.testTag("futures-coverage"))
        data.accounts.forEach { state ->
            Text(state.account.label, fontWeight = FontWeight.Medium, fontSize = 13.sp)
            if (state.notes.isEmpty()) {
                Text(
                    if (state.hasHistory) "Coverage details are unavailable for the saved history." else "No futures history yet.",
                    fontSize = 12.sp,
                    color = Muted,
                )
            }
            state.notes.forEach { Text(it, fontSize = 12.sp, modifier = Modifier.testTag("futures-note")) }
        }
        if (data.deferred.read > 0) {
            Text("${data.deferred.read} futures rows from earlier imports can be added.", fontSize = 13.sp)
            OutlinedButton(onClick = onReread, modifier = Modifier.testTag("futures-reread")) { Text("Add them") }
        }
        if (data.deferred.waiting > 0) {
            Text(
                "${data.deferred.waiting} futures rows from earlier imports need their time zone: import those files again and choose it.",
                fontSize = 13.sp,
            )
        }
        if (canImport) {
            OutlinedButton(onClick = onImport, modifier = Modifier.testTag("futures-import")) { Text("Import futures files") }
        } else {
            Text("Import futures files in Settings, under Import exchange exports.", fontSize = 12.sp, color = Muted)
        }
    }
}

@Composable
private fun FuturesDetailDialog(
    app: PortfolioApplication,
    host: PlatformActions,
    detail: FuturesDetail,
    accounts: List<FuturesScopeAccount>,
    close: () -> Unit,
) {
    val hidden = LocalAmountsHidden.current
    var sources by remember(detail) { mutableStateOf<List<String>>(emptyList()) }
    var fills by remember(detail) { mutableStateOf<List<FuturesFill>>(emptyList()) }
    LaunchedEffect(detail) {
        val record = (detail as? FuturesDetail.Record) ?: return@LaunchedEffect
        sources = host.loadOrNull { app.futures.sources(record.account, record.record.kind, record.record.key) }.orEmpty()
        val order = record.record as? FuturesOrder ?: return@LaunchedEffect
        fills =
            host
                .loadOrNull {
                    app.futures
                        .records(listOf(record.account), FuturesRecordKind.FILL)
                        .map { it.second }
                        .filterIsInstance<FuturesFill>()
                        .filter { it.orderId == order.orderId && order.orderId.isNotBlank() }
                }.orEmpty()
    }
    when (detail) {
        is FuturesDetail.Position ->
            FormDialog("${detail.position.instrument} · ${detail.account.label}", close) {
                val p = detail.position
                listOf(
                    "Side" to p.side.name.lowercase(),
                    "Size" to futuresAmount(p.size).hiddenIf(hidden),
                    "Entry price" to futuresAmount(p.entry).hiddenIf(hidden),
                    "Mark price" to futuresAmount(p.mark).hiddenIf(hidden),
                    "Value" to futuresAmount(p.notional).hiddenIf(hidden),
                    "Unrealized" to "${futuresAmount(p.unrealized, signed = true)} ${p.asset.orEmpty()}".trim().hiddenIf(hidden),
                    "Margin" to "${futuresAmount(p.margin)} ${p.asset.orEmpty()}".trim().hiddenIf(hidden),
                    "Leverage" to (p.leverage ?: "not given"),
                    "Liquidation price" to futuresAmount(p.liquidation).hiddenIf(hidden),
                    "Settles in" to (p.asset ?: "not given"),
                ).forEach { (label, value) -> Text("$label: $value") }
            }
        is FuturesDetail.Record -> {
            val record = detail.record
            val account = accounts.find { it.id == detail.account }?.label ?: detail.account.value
            val (title, line) = recordLines(record, hidden)
            FormDialog(title, close) {
                Text("${accountTitle(account, record.venue.label)} · ${evmSyncTime(record.atMillis)}")
                Text(line)
                if (fills.isNotEmpty()) {
                    Text("Fills of this order", fontWeight = FontWeight.SemiBold)
                    fills.forEach { Text(recordLines(it, hidden).second, fontSize = 13.sp) }
                }
                Text(
                    "Sources: " +
                        sources
                            .joinToString {
                                if (it ==
                                    "api"
                                ) {
                                    "read from ${record.venue.label}"
                                } else {
                                    "imported file"
                                }
                            }.ifEmpty { "loading" },
                    fontSize = 12.sp,
                    color = Muted,
                )
                if (!hidden) {
                    Text("Evidence", fontWeight = FontWeight.SemiBold)
                    SelectionContainer { Text(record.raw, fontSize = 11.sp) }
                }
            }
        }
    }
}

/** An account and its venue, named once when the account carries the venue's name ("Bybit", not "Bybit · Bybit"). */
internal fun accountTitle(
    account: String,
    venue: String,
): String = if (account.equals(venue, ignoreCase = true)) account else "$account · $venue"
