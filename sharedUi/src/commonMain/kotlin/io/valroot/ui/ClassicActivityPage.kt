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
import io.valroot.core.application.ActivityFilter
import io.valroot.core.application.PortfolioSnapshot
import io.valroot.core.ledger.ActivityKind
import io.valroot.core.ledger.ActivityStatus
import io.valroot.core.model.AccountId
import io.valroot.core.reconcile.EffectiveActivity

/** History toolbar and paged activity rows. */
@OptIn(ExperimentalLayoutApi::class)
internal fun LazyListScope.classicActivityItems(
    search: String,
    setSearch: (String) -> Unit,
    kind: ActivityKind?,
    setKind: (ActivityKind?) -> Unit,
    offset: Int,
    /** Changes the page offset from its current value. */
    updateOffset: ((Int) -> Int) -> Unit,
    activityStatus: ActivityStatus?,
    setActivityStatus: (ActivityStatus?) -> Unit,
    activityNetwork: String?,
    setActivityNetwork: (String?) -> Unit,
    selectedAccount: AccountId?,
    setSelectedAccount: (AccountId?) -> Unit,
    setSelectedActivity: (EffectiveActivity?) -> Unit,
    setDialog: (String?) -> Unit,
    data: PortfolioSnapshot,
    compact: Boolean,
    presenter: ProductPresenter,
    snapshotFilter: ActivityFilter,
    activityAccounts: Set<AccountId>,
) {
    item {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(
                search,
                {
                    setSearch(it)
                    updateOffset { 0 }
                },
                Modifier.weight(
                    1f,
                ),
                label = { Text("Search activity") },
                singleLine = true,
                keyboardOptions = SearchKeyboard,
                shape = RoundedCornerShape(14.dp),
            )
            Button(
                onClick = { setDialog("add") },
                modifier = Modifier.testTag("history-add"),
            ) { Text("+ Add") }
        }
    }
    item {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            FilterActivityKind(kind) {
                setKind(it)
                updateOffset { 0 }
            }
            AccountSelector(data, selectedAccount) {
                setSelectedAccount(it)
                updateOffset { 0 }
            }
            FilterActivityStatus(activityStatus) {
                setActivityStatus(it)
                updateOffset { 0 }
            }
            FilterActivityNetwork(data.activityNetworks, activityNetwork) {
                setActivityNetwork(it)
                updateOffset { 0 }
            }
            if (presenter.state.hasActivityFilters) {
                TextButton(
                    onClick = { presenter.dispatch(ProductEvent.ClearActivityFilters) },
                    modifier = Modifier.testTag("activity-clear-filters"),
                ) { Text("Clear filters") }
            }
        }
    }
    presenter.state.activityAsset?.let { asset ->
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val name =
                    data.valuations
                        .find { it.asset == asset }
                        ?.metadata
                        ?.name ?: asset.value
                Text("Asset: $name", modifier = Modifier.weight(1f))
                TextButton(
                    onClick = { presenter.dispatch(ProductEvent.ClearActivityAsset) },
                ) { Text("Clear asset") }
            }
        }
    }
    if (snapshotFilter != presenter.state.requestedFilter()) {
        item {
            Text(
                if (presenter.state.snapshotLoading) {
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
                    if (presenter.state.hasActivityFilters) {
                        "Change or clear the filters to broaden the results."
                    } else {
                        "Add a transaction or sync an account to fetch its history."
                    },
                )
            }
        } else {
            if (!compact) item { ActivityColumnHeadings() }
            items(data.activities, key = { it.activity.id.value }) {
                ActivityRow(it, data, compact, activityAccounts) {
                    setSelectedActivity(it)
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                OutlinedButton(
                    onClick = { updateOffset { (it - 50).coerceAtLeast(0) } },
                    enabled = offset > 0,
                ) { Text("Previous") }
                Text(
                    "${if (data.activityTotal == 0) 0 else offset + 1}–${minOf(
                        offset + 50,
                        data.activityTotal,
                    )}",
                    color = Muted,
                    modifier = Modifier.padding(top = 12.dp),
                )
                OutlinedButton(
                    onClick = { updateOffset { it + 50 } },
                    enabled = offset + 50 < data.activityTotal,
                ) { Text("Next") }
            }
        }
    }
}
