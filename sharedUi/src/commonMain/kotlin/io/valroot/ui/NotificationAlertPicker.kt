package io.valroot.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.valroot.core.alerts.AlertCondition
import io.valroot.core.application.MarketOverview
import io.valroot.core.application.PortfolioApplication
import io.valroot.ui.model.ModelAlertEditor
import io.valroot.ui.model.ModelAlertEditorState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Select a coin from the same saved list in which price alerts are evaluated. */
@Composable
internal fun NotificationAlertPicker(
    app: PortfolioApplication,
    host: PlatformActions,
    market: MarketOverview,
    close: () -> Unit,
    saved: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var coinId by rememberSaveable { mutableStateOf<String?>(null) }
    var editor by remember { mutableStateOf<ModelAlertEditorState?>(null) }
    val scope = rememberCoroutineScope()
    val current = editor
    if (current != null) {
        ModelAlertEditor(
            current,
            onCondition = { editor = current.copy(condition = it, error = null) },
            onThreshold = { editor = current.copy(threshold = it, error = null) },
            onSave = save@{
                if (current.saving) return@save
                val id = coinId ?: return@save
                val threshold =
                    try {
                        parseAlertThreshold(current.threshold)
                    } catch (invalid: IllegalArgumentException) {
                        editor = current.copy(error = invalid.message)
                        return@save
                    }
                editor = current.copy(saving = true, error = null)
                scope.launch {
                    try {
                        withContext(host.dispatcher) { app.notifications.saveAlert(id, current.condition, threshold) }
                        host.notificationSettingsChanged()
                        saved()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        editor =
                            current.copy(
                                error = (failure as? IllegalArgumentException)?.message ?: "Could not save this alert. Try again.",
                            )
                    }
                }
            },
            onDelete = {},
            onCancel = {
                coinId = null
                editor = null
            },
        )
        return
    }

    val feed = market.markets
    val needle = query.trim()
    val results =
        remember(feed, needle) {
            feed?.items.orEmpty().filter { it.name.contains(needle, ignoreCase = true) || it.symbol.contains(needle, ignoreCase = true) }
        }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Choose a coin for your alert") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Available for coins in CoinGecko’s saved top 250.", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    query,
                    { query = it },
                    label = { Text("Name or symbol") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("notification-alert-search"),
                )
                if (results.isEmpty()) Text("No matching coins.")
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 340.dp)) {
                    items(results, key = { it.coinId }) { listing ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable(role = Role.Button) {
                                    coinId = listing.coinId
                                    editor =
                                        ModelAlertEditorState(
                                            alertId = null,
                                            currency = market.currency.value,
                                            currentPrice = marketPrice(listing.price, market.currency),
                                            condition = AlertCondition.ABOVE,
                                            threshold = "",
                                            observedAt = feed?.observedAtMillis?.let(::dateTime),
                                            coinName = listing.name,
                                        )
                                }.testTag("notification-alert-coin-${listing.coinId}")
                                .padding(vertical = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(listing.name, Modifier.weight(1f))
                            Text(listing.symbol.uppercase(), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("Cancel") } },
    )
}
