package io.valroot.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.valroot.core.application.PortfolioSnapshot
import io.valroot.core.ledger.ActivityKind
import io.valroot.core.ledger.ActivityStatus
import io.valroot.core.model.AtomicAmount
import io.valroot.core.model.EventId
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.ExactInteger
import io.valroot.core.reconcile.ActivityOverlay
import io.valroot.core.reconcile.EffectiveActivity

@Composable
internal fun ActivityDialog(
    item: EffectiveActivity,
    data: PortfolioSnapshot,
    evidence: @Composable () -> Unit,
    close: () -> Unit,
    edit: (() -> Unit)? = null,
    reverse: (() -> Unit)? = null,
    /** Symbol and decimals of the assets the activity moves, for amounts in whole units; held assets are known anyway. */
    metadata: Map<io.valroot.core.model.AssetId, io.valroot.core.market.AssetMetadata> = emptyMap(),
    save: (ActivityOverlay) -> Unit,
) {
    var label by remember { mutableStateOf(item.label.orEmpty()) }
    var note by remember { mutableStateOf(item.note.orEmpty()) }
    var kind by remember { mutableStateOf(item.activity.kind) }
    val corrections = remember(item.activity.id) { mutableStateMapOf<EventId, String>() }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmReverse by remember { mutableStateOf(false) }
    val amountsHidden = LocalAmountsHidden.current
    WorkflowScreen("Activity details", close) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) details@{
            // What happened, in plain words: the kind, when, and each amount in whole units with its account.
            val known =
                (data.valuations + data.hiddenAssets).mapNotNull { v -> v.metadata?.let { v.asset to it } }.toMap() +
                    data.marketCoins.mapNotNull { c -> c.metadata?.let { c.asset to it } } + metadata
            Text(
                "${activityKindLabel(item.activity.kind)} · ${dateTime(item.activity.occurredAtEpochMillis)}" +
                    if (item.activity.status == ActivityStatus.CONFIRMED) "" else " · ${item.activity.status.name.lowercase()}",
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.testTag("activity-summary"),
            )
            item.label?.let { Text(it) }
            item.activity.movements.forEach { movement ->
                val amount = movement.amount
                val text =
                    known[amount.assetId]?.let {
                        "${if (amount.atomicUnits.sign > 0) "+" else ""}${quantity(
                            amount.atomicUnits,
                            it.decimals,
                        )} ${it.symbol}"
                    }
                        ?: "${amount.atomicUnits} units of ${amount.assetId.value.substringAfterLast(':').takeLast(12)}"
                val account =
                    data.ownership.accounts
                        .find { it.id == movement.accountId }
                        ?.label ?: movement.accountId.value
                val role = if (movement.role == io.valroot.core.ledger.MovementRole.FEE) " · fee" else ""
                Text("${text.hiddenIf(amountsHidden)} · $account$role", modifier = Modifier.testTag("activity-movement"))
            }
            if (item.original.manual && item.activity.status == ActivityStatus.CONFIRMED) {
                edit?.takeUnless { amountsHidden }?.let { action ->
                    TextButton(onClick = action, modifier = Modifier.testTag("edit-manual-transaction")) { Text("Edit manual transaction") }
                }
                reverse?.let { action ->
                    if (confirmReverse) {
                        Text("Reverse this entry? Its movements stop affecting balances; its history is retained.")
                        TextButton(onClick = action) { Text("Confirm reversal", color = MaterialTheme.colorScheme.error) }
                        TextButton(onClick = { confirmReverse = false }) { Text("Keep entry") }
                    } else {
                        TextButton(
                            onClick = { confirmReverse = true },
                        ) { Text("Reverse manual transaction", color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
            // Identifiers, classification origin and raw source quantities are for checking an import, not for reading.
            var technical by remember { mutableStateOf(false) }
            TextButton(onClick = { technical = !technical }, modifier = Modifier.testTag("activity-technical")) {
                Text(if (technical) "Hide technical details" else "Technical details")
            }
            if (technical) {
                Text(item.activity.id.value, fontSize = 11.sp)
                Text(
                    "Classification: ${item.classificationOrigin.name.lowercase()}${item.ruleId?.let { " · rule $it" }.orEmpty()}",
                    fontSize = 12.sp,
                )
                item.activity.movements.forEach { movement ->
                    Text(
                        "${movement.amount.atomicUnits.toString().hiddenIf(
                            amountsHidden,
                        )} atomic ${movement.amount.assetId.value} · ${movement.role.name}",
                        fontSize = 11.sp,
                    )
                }
            }
            if (technical) {
                HorizontalDivider()
                Text("Source evidence", fontWeight = FontWeight.SemiBold)
                Text(
                    if (item.original.manual) {
                        "Manual entry"
                    } else {
                        "Decoder ${item.original.decoderVersion}\n${item.original.sources.joinToString(
                            "\n",
                        ) { it.value }}"
                    },
                    fontSize = 11.sp,
                )
                Text(
                    "Original quantities: ${item.original.movements.joinToString {
                        it.amount.atomicUnits.toString().hiddenIf(
                            amountsHidden,
                        )
                    }} atomic units",
                    fontSize = 11.sp,
                )
                evidence()
            }
            if (item.unresolvedMovementIds.isNotEmpty()) {
                Text(
                    "Correction conflict: some original movement IDs could not be matched.",
                    color = MaterialTheme.colorScheme.error,
                )
            }
            // A label, a note or a correction is occasional work; its form opens on request.
            var correcting by remember { mutableStateOf(false) }
            TextButton(onClick = { correcting = !correcting }, modifier = Modifier.testTag("activity-correct")) {
                Text(if (correcting) "Hide label, note and corrections" else "Label, note or correct this transaction")
            }
            if (!correcting) return@details
            Field("Label", label) { label = it }
            Field("Private note", note) { note = it }
            Choice("Classification correction", ActivityKind.entries.map { it to it.name.lowercase() }, kind) { kind = it }
            if (!amountsHidden) {
                item.activity.movements.forEachIndexed { index, movement ->
                    val metadata = data.valuations.find { it.asset == movement.amount.assetId }?.metadata
                    val unit = if (metadata == null) "atomic units" else "whole ${metadata.symbol}"
                    Field("Correct quantity ${index + 1} ($unit; empty = keep)", corrections[movement.id].orEmpty()) {
                        corrections[movement.id] = it
                    }
                    item.original.movements.find { it.id == movement.id }?.let { original ->
                        TextButton(onClick = {
                            corrections[movement.id] = metadata?.let { original.amount.decimal(it.decimals).toString() }
                                ?: original.amount.atomicUnits.toString()
                        }) { Text("Reset quantity ${index + 1} to source") }
                    }
                }
            }
            Text("Corrections are saved separately. Original source amounts and provenance remain available.", fontSize = 12.sp)
            Button(onClick = {
                val amounts = mutableMapOf<EventId, AtomicAmount>()
                for (movement in item.activity.movements) {
                    val input = if (amountsHidden) "" else corrections[movement.id].orEmpty()
                    val original = item.original.movements.find { it.id == movement.id }
                    val amount =
                        if (input.isBlank()) {
                            movement.amount
                        } else {
                            runCatching {
                                val decimals =
                                    data.valuations
                                        .find { it.asset == movement.amount.assetId }
                                        ?.metadata
                                        ?.decimals
                                if (decimals == null) {
                                    AtomicAmount(movement.amount.assetId, ExactInteger.parse(input))
                                } else {
                                    AtomicAmount.fromDecimal(movement.amount.assetId, ExactDecimal.parse(input), decimals)
                                }
                            }.getOrNull()
                        }
                    if (amount == null) {
                        error = "Enter an exact quantity in the units shown for each movement."
                        return@Button
                    }
                    if (original?.amount != amount) amounts[movement.id] = amount
                }
                save(ActivityOverlay(item.activity.id, label.trim().ifEmpty { null }, note.trim().ifEmpty { null }, kind, amounts))
            }, modifier = Modifier.fillMaxWidth()) { Text("Save correction") }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
}

/** An activity's kind as a word: "Trade", "Deposit", "Payment". */
internal fun activityKindLabel(kind: ActivityKind): String =
    kind.name
        .lowercase()
        .replace('_', ' ')
        .replaceFirstChar { it.uppercase() }
