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
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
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
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.application.PortfolioSnapshot
import io.valroot.core.market.PriceObservation
import io.valroot.core.model.AssetId
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.Price
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.Clock

@Composable
internal fun ColumnScope.PriceWorkflow(
    data: PortfolioSnapshot,
    app: PortfolioApplication,
    host: PlatformActions,
    scope: CoroutineScope,
    notify: (String) -> Unit,
    execute: (String, () -> Unit) -> Unit,
    close: () -> Unit,
    amountState: MutableState<String>,
    addressState: MutableState<String>,
    assetState: MutableState<AssetId>,
    errorState: MutableState<String?>,
    priceConsentState: MutableState<Boolean>,
    automaticPriceConsentState: MutableState<Boolean>,
    automaticPriceStatusState: MutableState<String?>,
    priceDaysState: MutableIntState,
    fetchingPriceState: MutableState<Boolean>,
    priceMessageState: MutableState<String?>,
    priceRefreshStatusState: State<PriceRefreshPhase>,
) {
    var amount by amountState
    var address by addressState
    var asset by assetState
    var error by errorState
    var priceConsent by priceConsentState
    var automaticPriceConsent by automaticPriceConsentState
    val automaticPriceStatus by automaticPriceStatusState
    var priceDays by priceDaysState
    var fetchingPrice by fetchingPriceState
    var priceMessage by priceMessageState
    val priceRefreshStatus by priceRefreshStatusState

    // Sources first: where every price comes from and what each one is sent.
    Text("Where prices come from", fontWeight = FontWeight.SemiBold)
    Text(
        "CoinGecko prices every coin. It receives the coin, currency and dates, and your IP address; wallet addresses are " +
            "never sent. An optional CoinGecko key in Settings › API Keys raises its request limit.",
        fontSize = 13.sp,
    )
    Row(
        Modifier
            .toggleable(value = priceConsent, enabled = !fetchingPrice, role = Role.Checkbox) { accepted ->
                priceConsent = accepted
                scope.launch { withContext(host.dispatcher) { app.prices.setSourceConsent(accepted) } }
            }.testTag("price-source-consent"),
    ) {
        Checkbox(checked = priceConsent, onCheckedChange = null, enabled = !fetchingPrice)
        Text("Use CoinGecko prices", modifier = Modifier.padding(top = 12.dp))
    }
    Text(
        "Kraken's Bitcoin prices fill in when CoinGecko has none. Kraken receives the price requests and your IP address. " +
            "While Auto-sync is on (Settings › General), prices refresh every hour.",
        fontSize = 13.sp,
    )
    Row(
        Modifier
            .toggleable(value = automaticPriceConsent, role = Role.Checkbox) { accepted ->
                automaticPriceConsent = accepted
                execute("Price settings saved") { applyKrakenPrices(app, host, accepted) }
            }.testTag("automatic-price-consent"),
    ) {
        Checkbox(checked = automaticPriceConsent, onCheckedChange = null)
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
    // Coins whose CoinGecko price Valroot knows; Bitcoin first.
    val coins =
        (
            listOf(AssetId("bitcoin:btc") to "Bitcoin") +
                data.valuations
                    .filter {
                        it.amount.atomicUnits.sign != 0 &&
                            it.price?.providerId?.value == io.valroot.core.market.CoingeckoPrices.PROVIDER_ID
                    }.map { it.asset to (it.metadata?.name ?: it.asset.value) }
        ).distinctBy { it.first }
    var historyCoin by remember { mutableStateOf(coins.first().first) }
    Text("Price history", fontWeight = FontWeight.SemiBold)
    Text(
        "Valroot fills in past prices of held coins by itself. To fetch a range now, choose a coin. Saved prices stay " +
            "available offline; they value holdings, not what you paid.",
        fontSize = 13.sp,
    )
    Choice("Coin", coins, historyCoin) { historyCoin = it }
    Choice("Range", listOf(90 to "Last 90 days, hourly", 365 to "Last year, daily"), priceDays) { priceDays = it }
    Button(
        onClick = {
            fetchingPrice = true
            scope.launch {
                val apiKey =
                    withContext(host.dispatcher) {
                        app.prices.setSourceConsent(priceConsent)
                        app.market.coingeckoApiKey().orEmpty()
                    }
                host.fetchPriceHistory(historyCoin, data.currency, priceDays, apiKey) { message ->
                    fetchingPrice = false
                    priceMessage = message
                    notify(message)
                }
            }
        },
        enabled = priceConsent && !fetchingPrice,
        modifier = Modifier.fillMaxWidth().testTag("fetch-historical-price"),
    ) { Text(if (fetchingPrice) "Fetching price history…" else "Fetch price history") }
    priceMessage?.let { Text(it, fontSize = 13.sp) }
    HorizontalDivider()
    Text("Enter a price yourself", fontWeight = FontWeight.SemiBold)
    Text(
        "For a coin no source prices, or a date one misses. Your price is used from its date until a newer one, and coin " +
            "pages show it as yours.",
        fontSize = 13.sp,
    )
    val assets =
        (
            (data.valuations + data.marketCoins.map { it.detailValuation() }).map {
                it.asset to
                    (it.metadata?.name ?: it.asset.value)
            } +
                (AssetId("bitcoin:btc") to "Bitcoin")
        ).distinctBy { it.first }.filter { it.first != data.currency }
    Choice("Coin", assets, asset) { asset = it }
    Field("Price of one coin in ${data.currency.value}", amount) { amount = it }
    Field("Date, as YYYY-MM-DD (leave empty for now)", address) { address = it }
    OutlinedButton(onClick = {
        val price = runCatching { ExactDecimal.parse(amount) }.getOrNull()
        val at =
            if (address.isBlank()) {
                Clock.System.now().toEpochMilliseconds()
            } else {
                runCatching {
                    kotlin.time.Instant
                        .parse("${address.trim()}T00:00:00Z")
                        .toEpochMilliseconds()
                }.getOrNull()
            }
        if (price == null ||
            price.coefficient.sign < 0 ||
            at == null ||
            at > Clock.System.now().toEpochMilliseconds()
        ) {
            error = "Enter a price of zero or more and a date up to today."
            return@OutlinedButton
        }
        execute("Price saved") {
            app.prices.recordManual(
                PriceObservation(
                    uniqueId("manual-price"),
                    Price(asset, data.currency, price),
                    null,
                    at,
                    Clock.System.now().toEpochMilliseconds(),
                    true,
                ),
            )
        }
        close()
    }, modifier = Modifier.fillMaxWidth()) { Text("Save this price") }
}

/**
 * Turns Kraken's Bitcoin prices on or off on their own: wallet refresh keeps its Auto-sync choice, which is saved first
 * so it no longer follows this one.
 */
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
