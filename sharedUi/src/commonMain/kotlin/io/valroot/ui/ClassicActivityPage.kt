package io.valroot.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.valroot.core.application.PortfolioSnapshot
import io.valroot.core.model.AccountId

/** History toolbar and paged activity rows. */
@OptIn(ExperimentalLayoutApi::class)
internal fun LazyListScope.classicActivityItems(
    shell: ProductShellState,
    data: PortfolioSnapshot,
    compact: Boolean,
    activityAccounts: Set<AccountId>,
    modern: Boolean = false,
) {
    item {
        val search: @androidx.compose.runtime.Composable (Modifier) -> Unit = { field ->
            OutlinedTextField(
                shell.search,
                { shell.search = it },
                field.testTag("activity-search"),
                label = { Text("Search activity") },
                singleLine = true,
                keyboardOptions = SearchKeyboard,
                shape = ValrootShape.control,
            )
        }
        if (modern && compact) {
            search(Modifier.fillMaxWidth())
        } else {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                search(Modifier.weight(1f))
                Button(
                    onClick = { shell.dialog = "add" },
                    modifier = Modifier.testTag("history-add"),
                ) { Text("+ Add") }
            }
        }
    }
    item {
        var expanded by rememberSaveable { mutableStateOf(false) }
        Column(Modifier.fillMaxWidth()) {
            if (modern) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(
                        onClick = { expanded = !expanded },
                        modifier = Modifier.testTag("activity-filters-toggle"),
                    ) { Text(if (expanded) "Hide filters" else "Filters") }
                    if (compact) {
                        Button(onClick = { shell.dialog = "add" }, modifier = Modifier.testTag("history-add")) { Text("Add") }
                    }
                    if (!expanded && shell.presenter.state.hasActivityFilters) {
                        TextButton(
                            onClick = { shell.presenter.dispatch(ProductEvent.ClearActivityFilters) },
                            modifier = Modifier.testTag("activity-clear-filters"),
                        ) { Text("Clear filters") }
                    }
                }
            }
            if (!modern || expanded) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    FilterActivityKind(shell.kind) {
                        shell.kind = it
                        shell.offset = 0
                    }
                    AccountSelector(data, shell.selectedAccount) {
                        shell.selectedAccount = it
                        shell.offset = 0
                    }
                    FilterActivityStatus(shell.activityStatus) {
                        shell.activityStatus = it
                        shell.offset = 0
                    }
                    FilterActivityNetwork(data.activityNetworks, shell.activityNetwork) {
                        shell.activityNetwork = it
                        shell.offset = 0
                    }
                    if (shell.presenter.state.hasActivityFilters) {
                        TextButton(
                            onClick = { shell.presenter.dispatch(ProductEvent.ClearActivityFilters) },
                            modifier = Modifier.testTag("activity-clear-filters"),
                        ) { Text("Clear filters") }
                    }
                }
            }
        }
    }
    shell.presenter.state.activityAsset?.let { asset ->
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val name =
                    data.valuations
                        .find { it.asset == asset }
                        ?.metadata
                        ?.name ?: asset.value
                Text("Asset: $name", modifier = Modifier.weight(1f))
                TextButton(
                    onClick = { shell.presenter.dispatch(ProductEvent.ClearActivityAsset) },
                ) { Text("Clear asset") }
            }
        }
    }
    if (shell.snapshotFilter != shell.presenter.state.requestedFilter()) {
        item {
            Text(
                if (shell.presenter.state.snapshotLoading) {
                    "Updating activity results…"
                } else {
                    "Activity results are unavailable for these filters."
                },
                color = Muted,
            )
        }
    } else {
        item {
            Text(
                "${data.activityTotal} activities · matching filters",
                color = Muted,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (data.activities.isEmpty()) {
            item {
                EmptyCard(
                    "No matching activity",
                    if (shell.presenter.state.hasActivityFilters) {
                        "Change or clear the filters to broaden the results."
                    } else {
                        "Add a transaction or sync an account to fetch its history."
                    },
                )
            }
        } else {
            if (modern) {
                data.activities.forEachIndexed { index, entry ->
                    val activity = entry.activity
                    val day = date(activity.occurredAtEpochMillis)
                    val pending = activity.status == io.valroot.core.ledger.ActivityStatus.PENDING
                    val previous = data.activities.getOrNull(index - 1)?.activity
                    val id = activity.id.value
                    if (previous == null ||
                        date(previous.occurredAtEpochMillis) != day ||
                        (previous.status == io.valroot.core.ledger.ActivityStatus.PENDING) != pending
                    ) {
                        item(key = "header:$id") {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(if (pending) "Pending · $day" else day, style = MaterialTheme.typography.labelLarge)
                                HorizontalDivider()
                            }
                        }
                    }
                    item(key = "entry:$id") {
                        ActivityRow(entry, data, compact, activityAccounts, modern = true) { shell.selectedActivity = entry }
                    }
                }
            } else {
                if (!compact) item { ActivityColumnHeadings() }
                items(data.activities, key = { it.activity.id.value }) { entry ->
                    ActivityRow(entry, data, compact, activityAccounts) { shell.selectedActivity = entry }
                }
            }
        }
        if (shell.offset > 0 || data.activityTotal > 50 || !modern) {
            item {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    OutlinedButton(
                        onClick = { shell.offset = (shell.offset - 50).coerceAtLeast(0) },
                        enabled = shell.offset > 0,
                    ) { Text("Previous") }
                    Text(
                        "${if (data.activityTotal == 0) 0 else shell.offset + 1}–${minOf(shell.offset + 50, data.activityTotal)}",
                        color = Muted,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                    OutlinedButton(
                        onClick = { shell.offset += 50 },
                        enabled = shell.offset + 50 < data.activityTotal,
                    ) { Text("Next") }
                }
            }
        }
    }
}
