package io.valroot.ui

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.valroot.core.application.MARKET_QUOTE_CURRENCY
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.application.PortfolioSnapshot
import io.valroot.core.bitcoin.BITCOIN_ASSET
import io.valroot.core.model.AssetId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@Composable
internal fun ColumnScope.PriceWorkflow(
    data: PortfolioSnapshot,
    app: PortfolioApplication,
    host: PlatformActions,
    scope: CoroutineScope,
    notify: (String) -> Unit,
    execute: (String, () -> Unit) -> Unit,
    priceConsentState: MutableState<Boolean>,
    marketConsentState: MutableState<Boolean?>,
    automaticPriceConsentState: MutableState<Boolean>,
    automaticPriceStatusState: MutableState<String?>,
    priceDaysState: MutableIntState,
    fetchingPriceState: MutableState<Boolean>,
    priceMessageState: MutableState<String?>,
    priceRefreshStatusState: State<PriceRefreshPhase>,
) {
    var priceConsent by priceConsentState
    var marketConsent by marketConsentState
    var automaticPriceConsent by automaticPriceConsentState
    val automaticPriceStatus by automaticPriceStatusState
    var priceDays by priceDaysState
    var fetchingPrice by fetchingPriceState
    var priceMessage by priceMessageState
    val priceRefreshStatus by priceRefreshStatusState

    Text("Where prices come from", fontWeight = FontWeight.SemiBold)
    Text(
        "CoinGecko provides market lists, prices and candles. DefiLlama fills gaps in dollar prices. " +
            "These providers receive coin identifiers, currency and your IP address. " +
            "An optional CoinGecko key in Settings › Provider access raises its request limit.",
        fontSize = 13.sp,
    )
    Row(
        Modifier
            .toggleable(value = marketConsent == true, enabled = marketConsent != null, role = Role.Checkbox) { accepted ->
                marketConsent = accepted
                execute("Price settings saved") { applyMarketDataConsent(app, host, accepted) }
            }.testTag("market-data-consent"),
    ) {
        Checkbox(checked = marketConsent == true, onCheckedChange = null, enabled = marketConsent != null)
        Text("Allow market data", modifier = Modifier.padding(top = 12.dp))
    }
    Text(
        "Kraken's Bitcoin prices fill in when CoinGecko has none. Kraken receives the price requests and your IP address. " +
            "While Auto-sync is on (Settings › Connections), prices refresh every hour.",
        fontSize = 13.sp,
    )
    Row(
        Modifier
            .toggleable(value = automaticPriceConsent, enabled = marketConsent != null, role = Role.Checkbox) { accepted ->
                automaticPriceConsent = accepted
                execute("Price settings saved") { applyKrakenPrices(app, host, accepted) }
            }.testTag("automatic-price-consent"),
    ) {
        Checkbox(checked = automaticPriceConsent, onCheckedChange = null, enabled = marketConsent != null)
        Text("Use Kraken's Bitcoin prices", modifier = Modifier.padding(top = 12.dp))
    }
    if (automaticPriceConsent) {
        Text(automaticPriceStatus ?: "Waiting for the first price refresh.", color = Muted, fontSize = 12.sp)
        when (priceRefreshStatus) {
            PriceRefreshPhase.QUEUED -> Text("Price refresh queued.", color = Muted, fontSize = 12.sp)
            PriceRefreshPhase.RUNNING -> Text("Refreshing prices…", color = Muted, fontSize = 12.sp)
            PriceRefreshPhase.IDLE -> Unit
        }
        OutlinedButton(
            onClick = {
                host.refreshAutomaticPrices { message ->
                    priceMessage = message
                    notify(message)
                }
            },
            enabled = priceRefreshStatus == PriceRefreshPhase.IDLE,
            modifier = Modifier.testTag("refresh-prices-now"),
        ) { Text("Refresh prices now") }
    }
    HorizontalDivider()
    val heldCoins =
        remember(data.valuations) {
            data.valuations
                .filter { it.asset != BITCOIN_ASSET && it.amount.atomicUnits.sign != 0 }
                .associate { it.asset to (it.metadata?.name ?: it.asset.value) }
        }

    fun coinLabel(
        asset: AssetId,
        name: String,
    ): String =
        assetPlace(asset)?.let { chain -> if (name.equals(chain, ignoreCase = true)) "$name · Mainnet" else "$name · $chain" } ?: name
    val priceRevision by host.dataRevision.collectAsState()
    var mappedAssets by remember(app) { mutableStateOf(emptySet<AssetId>()) }
    LaunchedEffect(app, host, heldCoins.keys, priceRevision) {
        mappedAssets = host.loadOrNull { heldCoins.keys.filter { app.market.coinId(it) != null }.toSet() }.orEmpty()
    }
    val coins =
        listOf(BITCOIN_ASSET to "Bitcoin") + heldCoins.filterKeys { it in mappedAssets }.map { (id, name) -> id to coinLabel(id, name) }
    var historyCoin by remember { mutableStateOf(BITCOIN_ASSET) }
    val selectedCoin = historyCoin.takeIf { it == BITCOIN_ASSET || it in heldCoins && it in mappedAssets } ?: BITCOIN_ASSET
    var savingHistoryConsent by remember { mutableStateOf(false) }
    val canChangeHistory = marketConsent != null && !savingHistoryConsent && !fetchingPrice
    Text("Price history", fontWeight = FontWeight.SemiBold)
    Text(
        "To fetch past prices now, allow CoinGecko to receive the coin, currency, date range and your IP address. " +
            "Downloads save USD prices. Valroot converts reporting values locally using saved rates.",
        fontSize = 13.sp,
    )
    Row(
        Modifier
            .toggleable(value = priceConsent, enabled = canChangeHistory, role = Role.Checkbox) { accepted ->
                savingHistoryConsent = true
                scope.launch {
                    val saved = host.loadOrNull { app.prices.setSourceConsent(accepted) }
                    if (saved != null) priceConsent = accepted else notify("Could not save the price history setting.")
                    savingHistoryConsent = false
                }
            }.testTag("price-source-consent"),
    ) {
        Checkbox(checked = priceConsent, onCheckedChange = null, enabled = canChangeHistory)
        Text("Allow on-demand CoinGecko history", modifier = Modifier.padding(top = 12.dp))
    }
    Choice("Coin", coins, selectedCoin) { historyCoin = it }
    Choice("Range", listOf(90 to "Last 90 days, hourly", 365 to "Last year, daily"), priceDays) { priceDays = it }
    Button(
        onClick = {
            val days = priceDays
            fetchingPrice = true
            scope.launch {
                val apiKey = host.loadOrNull { app.market.coingeckoApiKey().orEmpty() }
                if (apiKey == null) {
                    fetchingPrice = false
                    notify("Could not load the CoinGecko settings.")
                    return@launch
                }
                host.fetchPriceHistory(selectedCoin, MARKET_QUOTE_CURRENCY, days, apiKey) { message ->
                    fetchingPrice = false
                    priceMessage = message
                    notify(message)
                }
            }
        },
        enabled = canChangeHistory && priceConsent,
        modifier = Modifier.fillMaxWidth().testTag("fetch-historical-price"),
    ) { Text(if (fetchingPrice) "Fetching price history…" else "Fetch price history") }
    priceMessage?.let { Text(it, fontSize = 13.sp) }
    HorizontalDivider()
    EcbRateImport(app, host) { execute("Reference rates saved", {}) }
}

/** Changes Kraken consent and reconciles the schedule using the existing Auto-sync preference. */
internal fun applyKrakenPrices(
    app: PortfolioApplication,
    host: PlatformActions,
    enabled: Boolean,
) {
    val current = host.refreshPreferences()
    app.settings.setRefreshPreferences(current.automaticRefresh, current.wifiOnly)
    app.prices.setAutomaticConsent(enabled)
    host.updateRefreshPreferences(current)
}

/** Changes market-data consent and reconciles the schedule using the existing Auto-sync preference. */
internal fun applyMarketDataConsent(
    app: PortfolioApplication,
    host: PlatformActions,
    enabled: Boolean,
) {
    app.market.setConsent(enabled)
    host.updateRefreshPreferences(host.refreshPreferences())
}
