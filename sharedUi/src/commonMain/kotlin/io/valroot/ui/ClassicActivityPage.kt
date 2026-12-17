package io.valroot.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
) {
    item {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(
                shell.search,
                {
                    shell.search = it
                    shell.offset = 0
                },
                Modifier.weight(1f),
                label = { Text("Search activity") },
                singleLine = true,
                keyboardOptions = SearchKeyboard,
                shape = RoundedCornerShape(14.dp),
            )
            Button(
                onClick = { shell.dialog = "add" },
                modifier = Modifier.testTag("history-add"),
            ) { Text("+ Add") }
        }
    }
    item {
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
            if (!compact) item { ActivityColumnHeadings() }
            items(data.activities, key = { it.activity.id.value }) {
                ActivityRow(it, data, compact, activityAccounts) { shell.selectedActivity = it }
            }
        }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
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
