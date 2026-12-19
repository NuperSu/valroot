package io.valroot.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.valroot.core.alerts.NotificationKind
import io.valroot.core.alerts.NotificationMessage
import io.valroot.core.alerts.NotificationPreferences
import io.valroot.core.application.MarketOverview
import io.valroot.core.application.PortfolioApplication
import io.valroot.ui.model.SettingsNote
import io.valroot.ui.model.SettingsSectionLabel
import io.valroot.ui.model.SettingsSwitchRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val HISTORY_SHOWN = 20

private data class NotificationSettingsLoad(
    val preferences: NotificationPreferences,
    val market: MarketOverview,
    val lastPriceCheckMillis: Long?,
    val marketQuoteObservedMillis: Long?,
    val alertsOn: Int,
    val history: List<NotificationMessage>,
)

/** The Notifications page of Settings: the three notification switches, alert count and recent notifications. */
@Composable
internal fun NotificationSettingsSection(
    app: PortfolioApplication,
    host: PlatformActions,
) {
    val scope = rememberCoroutineScope()
    var loaded by remember(app) { mutableStateOf<NotificationSettingsLoad?>(null) }
    var loadFailed by remember(app) { mutableStateOf(false) }
    var reload by remember(app) { mutableStateOf(0) }
    var notice by remember(app) { mutableStateOf<String?>(null) }
    var addingAlert by remember(app) { mutableStateOf(false) }
    var checking by remember(app) { mutableStateOf(false) }
    val revision by host.dataRevision.collectAsState()
    LaunchedEffect(app, reload, revision) {
        try {
            loaded =
                withContext(host.dispatcher) {
                    NotificationSettingsLoad(
                        preferences = app.notifications.preferences(),
                        market = app.market.overview(),
                        lastPriceCheckMillis = app.notifications.lastPriceCheckMillis(),
                        marketQuoteObservedMillis = app.notifications.marketQuoteObservedMillis(),
                        alertsOn = app.notifications.alerts().count { it.enabled },
                        history = app.notifications.history(HISTORY_SHOWN),
                    )
                }
            loadFailed = false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            loadFailed = true
        }
    }

    fun change(update: (NotificationPreferences) -> NotificationPreferences) {
        if (loaded == null) return
        scope.launch {
            try {
                // Applied to the saved preferences, so quick changes in a row do not undo each other.
                withContext(host.dispatcher) { app.notifications.setPreferences(update(app.notifications.preferences())) }
                notice = null
                host.notificationSettingsChanged()
                reload++
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                notice = "Could not save notification settings. Try again."
            }
        }
    }

    val current = loaded
    if (current == null) {
        SettingsNote(if (loadFailed) "Notification settings could not be loaded." else "Loading notification settings…")
        return
    }
    val prefs = current.preferences
    SettingsSwitchRow(
        "Daily Portfolio Update",
        prefs.dailyUpdate,
        description =
            "The first check at or after 9:00 local time can send your portfolio value and 24-hour return. " +
                "Amounts follow your privacy setting.",
        tag = "notify-daily",
    ) { on -> change { it.copy(dailyUpdate = on) } }
    SettingsSwitchRow(
        "Significant Price Changes",
        prefs.priceMoves,
        description = "24-hour moves of 10% or more for coins you hold or favorite.",
        tag = "notify-moves",
    ) { on -> change { it.copy(priceMoves = on) } }
    SettingsSwitchRow(
        "All-Time Highs and Lows",
        prefs.highsAndLows,
        description = "When a coin you hold or favorite sets a new all-time high or low.",
        tag = "notify-extremes",
    ) { on -> change { it.copy(highsAndLows = on) } }
    if (!current.market.consent) {
        SettingsNote("Price notifications need market data in Markets. The daily update still works.")
    }

    SettingsSectionLabel("Price alerts")
    SettingsNote(
        when (current.alertsOn) {
            0 -> "No price alerts are on."
            1 -> "1 price alert is on."
            else -> "${current.alertsOn} price alerts are on."
        },
    )
    SettingsNote(priceCheckSummary(host, current.lastPriceCheckMillis, current.marketQuoteObservedMillis))
    TextButton(
        onClick = { addingAlert = true },
        enabled =
            current.market.consent &&
                current.market.markets
                    ?.items
                    ?.isNotEmpty() == true,
        modifier = Modifier.testTag("notifications-add-alert"),
    ) { Text("Add a price alert") }
    if (current.market.consent &&
        current.market.markets
            ?.items
            .isNullOrEmpty()
    ) {
        SettingsNote("Load a market list in Markets to choose a coin.")
    }
    if (addingAlert) {
        NotificationAlertPicker(app, host, current.market, close = { addingAlert = false }) {
            addingAlert = false
            notice = "Price alert saved."
            reload++
        }
    }

    SettingsSectionLabel("Recent notifications")
    TextButton(
        onClick = {
            checking = true
            host.checkNotifications { count ->
                checking = false
                notice =
                    when (count) {
                        0 -> "No new notifications."
                        1 -> "1 new notification."
                        else -> "$count new notifications."
                    }
                reload++
            }
        },
        enabled = !checking,
        modifier = Modifier.testTag("notifications-check"),
    ) { Text(if (checking) "Checking…" else "Check now", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold) }
    notice?.let { SettingsNote(it) }
    if (current.history.isEmpty()) {
        SettingsNote("No notifications yet.")
    }
    val amountsHidden = LocalAmountsHidden.current
    current.history.forEachIndexed { index, message ->
        Column(Modifier.fillMaxWidth().padding(vertical = 10.dp).testTag("notification-$index")) {
            Text(message.title, color = MaterialTheme.colorScheme.onSurface, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            // A daily update saved before amounts were hidden still carries the portfolio value, so it is hidden here too.
            val body = if (message.kind == NotificationKind.DAILY_UPDATE) message.body.hiddenIf(amountsHidden) else message.body
            Text(body, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
            Text(
                chartTime(message.atMillis, DAY_MILLIS),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 12.sp,
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
    }
}
