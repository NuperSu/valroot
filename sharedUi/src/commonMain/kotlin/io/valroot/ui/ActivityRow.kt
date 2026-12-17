package io.valroot.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.valroot.core.application.PortfolioSnapshot
import io.valroot.core.ledger.ActivityStatus
import io.valroot.core.model.AccountId
import io.valroot.core.reconcile.EffectiveActivity

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WrapActions(actions: List<Pair<String, () -> Unit>>) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        actions.forEach { (label, action) ->
            OutlinedButton(onClick = action) { Text(label, fontSize = 12.sp) }
        }
    }
}

@Composable
internal fun ActivityRow(
    item: EffectiveActivity,
    data: PortfolioSnapshot,
    compact: Boolean,
    accounts: Set<AccountId>,
    modern: Boolean = false,
    onClick: () -> Unit,
) {
    val a = item.activity
    val amounts = remember(a, accounts) { activityRowAmounts(a, accounts) }
    val hidden = LocalAmountsHidden.current
    if (modern) {
        val scheme = MaterialTheme.colorScheme
        val names =
            a.movements.map { it.accountId }.distinct().mapNotNull { id ->
                data.ownership.accounts
                    .find { it.id == id }
                    ?.label
            }
        val label = item.label ?: activityName(a) ?: activityKindLabel(a.kind)
        val values: @Composable () -> Unit = {
            Column(horizontalAlignment = Alignment.End) {
                amounts.quantities.forEach { (asset, units) ->
                    val meta =
                        data.valuations.find { it.asset == asset }?.metadata
                            ?: data.hiddenAssets.find { it.asset == asset }?.metadata
                    val value =
                        meta?.let { "${formatUnits(units, it.decimals)} ${it.symbol}" }
                            ?: "$units atomic units (${asset.value.substringAfterLast(':')})"
                    val signed = if (units.sign > 0) "+$value" else value
                    Text(
                        signed.hiddenIf(hidden),
                        style = ValrootType.numeric,
                        textAlign = TextAlign.End,
                        color = scheme.onSurface,
                    )
                }
                if (a.status != ActivityStatus.CONFIRMED) {
                    Text(
                        a.status.name
                            .lowercase()
                            .replaceFirstChar { it.uppercase() },
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        }
        val info: @Composable () -> Unit = {
            Text(label, style = MaterialTheme.typography.titleSmall)
            Text(
                names.joinToString(" · ").ifEmpty { activityKindLabel(a.kind) },
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Column(Modifier.fillMaxWidth()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 54.dp)
                    .clickable(
                        role = Role.Button,
                        onClickLabel = "Open activity details",
                        onClick = onClick,
                    ).padding(horizontal = 4.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) { info() }
                Column(Modifier.weight(if (compact) .9f else .65f), horizontalAlignment = Alignment.End) { values() }
            }
            HorizontalDivider(color = scheme.outlineVariant)
        }
        return
    }
    if (!compact) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surface)
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(date(a.occurredAtEpochMillis), Modifier.width(96.dp), style = MaterialTheme.typography.bodySmall)
            Text(
                a.movements
                    .map { it.accountId }
                    .distinct()
                    .mapNotNull { id ->
                        data.ownership.accounts
                            .find { it.id == id }
                            ?.label
                    }.joinToString(" · ")
                    .ifEmpty { "—" },
                Modifier.weight(1f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                item.label ?: activityName(a) ?: a.kind.name
                    .lowercase()
                    .replaceFirstChar { it.uppercase() },
                Modifier.weight(1f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium,
            )
            Column(Modifier.weight(1.2f), horizontalAlignment = Alignment.End) {
                amounts.quantities.forEach { (asset, quantity) ->
                    Text(
                        (
                            "${if (quantity.sign > 0) "+" else ""}" +
                                (
                                    data.valuations.find { it.asset == asset }?.metadata?.let {
                                        "${formatUnits(quantity, it.decimals)} ${it.symbol}"
                                    } ?: "$quantity atomic units (${asset.value})"
                                )
                        ).hiddenIf(hidden),
                        textAlign = TextAlign.End,
                        fontWeight = FontWeight.Medium,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (quantity.sign > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
            Text(
                a.status.name
                    .lowercase()
                    .replaceFirstChar { it.uppercase() },
                Modifier.width(88.dp),
                style = MaterialTheme.typography.labelMedium,
                color =
                    if (a.status ==
                        ActivityStatus.CONFIRMED
                    ) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.error
                    },
            )
        }
        return
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(
                RoundedCornerShape(16.dp),
            ).background(MaterialTheme.colorScheme.surface)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(if (compact) 14.dp else 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(36.dp).clip(CircleShape).background(Paper), contentAlignment = Alignment.Center) {
            Text(
                amounts.directionSymbol,
                fontSize = 21.sp,
                color = Teal,
            )
        }
        Column(Modifier.weight(1f).padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                item.label ?: activityName(a) ?: a.kind.name.lowercase().replaceFirstChar {
                    it.uppercase()
                },
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                date(a.occurredAtEpochMillis),
                color = Muted,
                fontSize = 10.sp,
            )
            if (a.status != ActivityStatus.CONFIRMED) {
                StatusPill(
                    a.status.name
                        .lowercase()
                        .replaceFirstChar { it.uppercase() },
                    false,
                )
            }
        }
        Column(horizontalAlignment = Alignment.End, modifier = Modifier.widthIn(max = if (compact) 125.dp else 220.dp)) {
            amounts.quantities.forEach { (asset, quantity) ->
                Text(
                    "${if (quantity.sign > 0) "+" else ""}${data.valuations.find { it.asset == asset }?.metadata?.let {
                        "${formatUnits(quantity, it.decimals)} ${it.symbol}"
                    } ?: "$quantity atomic units (${asset.value})"}".hiddenIf(hidden),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color =
                        if (quantity.sign >
                            0
                        ) {
                            Teal
                        } else {
                            Ink
                        },
                    maxLines = 2,
                )
            }
        }
    }
}

@Composable
internal fun ActivityColumnHeadings() {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("Date", Modifier.width(96.dp), color = Muted, style = MaterialTheme.typography.labelSmall)
        Text("Account", Modifier.weight(1f), color = Muted, style = MaterialTheme.typography.labelSmall)
        Text("Type", Modifier.weight(1f), color = Muted, style = MaterialTheme.typography.labelSmall)
        Text("Amount", Modifier.weight(1.2f), color = Muted, style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.End)
        Text("Status", Modifier.width(88.dp), color = Muted, style = MaterialTheme.typography.labelSmall)
    }
}
