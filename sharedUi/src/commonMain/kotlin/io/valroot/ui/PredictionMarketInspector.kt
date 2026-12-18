package io.valroot.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.valroot.core.model.ExactDecimal
import io.valroot.core.prediction.PolymarketReader
import io.valroot.core.prediction.PredictionPage
import io.valroot.core.prediction.PredictionRateLimited
import io.valroot.core.prediction.PredictionView
import io.valroot.core.prediction.predictionTransportAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun PredictionMarketInspector(
    host: PlatformActions,
    amountsHidden: Boolean,
) {
    if (!predictionTransportAvailable) return
    var expanded by remember { mutableStateOf(false) }
    TextButton(onClick = { expanded = !expanded }, modifier = Modifier.testTag("analysis-polymarket")) {
        Text(if (expanded) "Hide Polymarket" else "Inspect Polymarket positions")
    }
    if (expanded) PredictionMarketView(host, amountsHidden)
}

@Composable
private fun PredictionMarketView(
    host: PlatformActions,
    amountsHidden: Boolean,
) {
    var address by remember { mutableStateOf("") }
    var view by remember { mutableStateOf(PredictionView.OPEN) }
    var page by remember { mutableStateOf<PredictionPage?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun load(cursor: String?) {
        val wallet = PolymarketReader.validateAddress(address) ?: return
        val selected = view
        loading = true
        error = null
        if (cursor == null) page = null
        scope.launch {
            try {
                page = withContext(host.dispatcher) { PolymarketReader().load(wallet, selected, cursor) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: PredictionRateLimited) {
                error = "Polymarket is rate-limiting requests. Try again later."
            } catch (_: Exception) {
                error = "Could not read this page. Retry the lookup, or verify the public funding address."
            } finally {
                loading = false
            }
        }
    }

    Column(Modifier.fillMaxWidth().testTag("polymarket-inspector"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Polymarket · read-only", style = MaterialTheme.typography.titleMedium)
        Text(
            "Lookup sends the public Polymarket funding or proxy wallet and your IP to Polymarket. " +
                "Results stay outside portfolio totals, backups and the ledger, so Polygon positions are not counted twice.",
            style = MaterialTheme.typography.bodySmall,
        )
        OutlinedTextField(
            address,
            { new ->
                if (new.length <= 80) {
                    address = new
                    page = null
                    error = null
                }
            },
            Modifier.fillMaxWidth().testTag("polymarket-wallet"),
            enabled = !loading,
            singleLine = true,
            label = { Text("Public funding wallet") },
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val labels = mapOf(PredictionView.OPEN to "Open", PredictionView.CLOSED to "Closed", PredictionView.ACTIVITY to "Activity")
            labels.forEach { (choice, title) ->
                FilterChip(
                    view == choice,
                    {
                        view = choice
                        page = null
                        error = null
                    },
                    { Text(title) },
                    enabled = !loading,
                )
            }
        }
        TextButton(onClick = { load(null) }, enabled = !loading && PolymarketReader.validateAddress(address) != null) {
            Text(if (loading) "Reading Polymarket…" else "Look up public wallet")
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        page?.let { result ->
            PredictionPageContent(result, view, amountsHidden)
            result.nextCursor?.let { cursor ->
                TextButton(onClick = { load(cursor) }, enabled = !loading) { Text("Next page") }
            }
        }
    }
}

@Composable
private fun PredictionPageContent(
    page: PredictionPage,
    view: PredictionView,
    hidden: Boolean,
) {
    fun value(
        amount: ExactDecimal?,
        suffix: String,
    ): String = if (hidden) "••••" else amount?.let { "$it $suffix" } ?: "—"
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    if (page.positions.isEmpty() && page.activity.isEmpty()) Text("No entries returned on this page.", color = muted)
    if (page.skipped > 0) Text("${page.skipped} malformed or mismatched row(s) omitted.", color = muted)
    if (view != PredictionView.ACTIVITY) {
        Text(
            "Provider marks are indicative USDC values, not executable prices. A redeemable position is not cash already received.",
            color = muted,
            style = MaterialTheme.typography.bodySmall,
        )
    }
    page.positions.forEach { position ->
        HorizontalDivider()
        Text(position.title.ifBlank { "Outcome token ${position.tokenId.takeLast(10)}" }, style = MaterialTheme.typography.titleSmall)
        Text(
            listOfNotNull(
                position.outcome.ifBlank {
                    null
                },
                if (position.redeemable) "Redeemable" else position.status,
            ).joinToString(" · "),
            color = muted,
        )
        if (view == PredictionView.OPEN) {
            Text("Shares: ${value(position.currentSize, "")} · Mark: ${value(position.mark, "USDC")}")
            Text("Provider value: ${value(position.value, "USDC")} · Average entry: ${value(position.avgPrice, "USDC")}")
            Text("Unrealized: ${value(position.unrealized, "USDC")}")
        }
        Text("Realized: ${value(position.realized, "USDC")}")
        if (view == PredictionView.CLOSED) Text("Wallet: …${position.wallet.takeLast(8)}", color = muted)
    }
    page.activity.forEach { event ->
        HorizontalDivider()
        Text(
            listOfNotNull(event.kind, event.side, event.outcome.ifBlank { null }).joinToString(" · "),
            style = MaterialTheme.typography.titleSmall,
        )
        if (event.title.isNotBlank()) Text(event.title)
        Text("${dateTime(event.timestamp)} · Wallet …${event.wallet.takeLast(8)}", color = muted)
        Text("Reported amount: ${value(event.usdcSize, "USDC")}")
        if (event.shares != null) Text("Shares: ${value(event.shares, "")}")
        if (event.price != null) Text("Price: ${value(event.price, "USDC")}")
    }
}
