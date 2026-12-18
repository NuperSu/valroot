package io.valroot.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import io.valroot.ui.model.SettingsIcon
import io.valroot.ui.model.SettingsMenuRow
import io.valroot.ui.model.SettingsNote

internal const val SETTINGS_SEARCH_LABEL = "Find a setting"

private val settingsSearchSeparators = Regex("[^a-z0-9]+")

private fun settingsSearchTerms(text: String): List<String> = text.lowercase().split(settingsSearchSeparators).filter(String::isNotEmpty)

private val themeSearches = setOf("theme", "themes", "appearance", "dark", "dark mode", "light", "light mode", "system theme")

/** Search only indexes Valroot's setting labels and aliases, never the user's data. */
internal enum class SettingsDestination(
    val route: String,
    val title: String,
    val icon: SettingsIcon,
    val summary: String,
    keywords: String,
) {
    NAVIGATION(
        "navigation",
        "Navigation",
        SettingsIcon.GENERAL,
        "Shortcuts, their order and your opening screen",
        "reorder move tabs sidebar default landing page startup opening screen shortcuts",
    ),
    GENERAL(
        "general",
        "Display & preferences",
        SettingsIcon.GENERAL,
        "Currencies and prices",
        "local secondary fiat currency prices price sources refresh status queued result",
    ),
    PORTFOLIO(
        "portfolio",
        "Portfolio",
        SettingsIcon.PORTFOLIO,
        "Visible holdings, chart and accounting",
        "hide empty small zero holdings balances show chart rewards cost basis fifo average classification rules",
    ),
    NOTIFICATIONS(
        "notifications",
        "Alerts & notifications",
        SettingsIcon.NOTIFICATIONS,
        "Price alerts and updates",
        "daily portfolio update significant price changes all-time highs lows price alerts recent notifications",
    ),
    CONNECTIONS(
        "connections",
        "Accounts & connections",
        SettingsIcon.CONNECTIONS,
        "Add sources and choose when they refresh",
        "add new connection account wallet exchange auto-sync automatic refresh background wifi wi-fi unmetered networks faq",
    ),
    SECURITY(
        "security",
        "Privacy & security",
        SettingsIcon.SECURITY,
        "Hide amounts, app lock and fingerprint unlock",
        "passcode password lock delay fingerprint biometric timeout hide amounts private balances",
    ),
    DATA(
        "data",
        "Backup, sync & files",
        SettingsIcon.DATA,
        "Restore, device sync and CSV files",
        "device name rename encrypted backup restore sync full transaction history activity csv import exchange exports erase local data " +
            "remove example",
    ),
    PROVIDER_ACCESS(
        "keys",
        "Provider access",
        SettingsIcon.KEYS,
        "Optional API keys and provider permissions",
        "api keys coingecko alchemy helius 1inch etherscan market data evm networks solana exchange accounts manage credentials",
    ),
    SUPPORT(
        "support",
        "Help & setup",
        SettingsIcon.SUPPORT,
        "Documentation and guided setup",
        "help faq privacy resume restart setup onboarding",
    ),
    ;

    private val searchable = settingsSearchTerms("$title $keywords")

    fun matches(terms: List<String>): Boolean = terms.all { term -> searchable.any { it.startsWith(term) } }
}

internal fun searchSettings(query: String): List<SettingsDestination> {
    val terms = settingsSearchTerms(query)
    return if (terms.isEmpty()) emptyList() else SettingsDestination.entries.filter { it.matches(terms) }
}

private data class SettingsShortcut(
    val route: String,
    val title: String,
    val tag: String,
    val terms: String,
) {
    fun matches(query: List<String>): Boolean {
        val candidates = settingsSearchTerms(terms)
        return query.all { term -> candidates.any { it.startsWith(term) } }
    }
}

private val shortcuts =
    listOf(
        SettingsShortcut("general", "Price refresh status", "settings-price-status", "prices price refresh status queued last result"),
        SettingsShortcut("data", "Create an encrypted backup", "settings-backup", "backup encrypted create save"),
        SettingsShortcut("data", "Restore from backup", "settings-restore", "restore backup replace"),
        SettingsShortcut("data", "Import exchange exports", "settings-exchange-import", "import exchange exports"),
        SettingsShortcut("data", "Full transaction history", "settings-history", "full transaction history activity"),
        SettingsShortcut("data", "Device name", "settings-device-name", "device name rename"),
        SettingsShortcut("security", "Hide portfolio amounts", "settings-hide-amounts", "hide amounts private balances"),
        SettingsShortcut("security", "Lock after leaving Valroot", "settings-lock-delay", "lock delay timeout"),
        SettingsShortcut("connections", "Automatic refresh", "automatic-refresh", "auto automatic refresh wifi wi-fi unmetered background"),
        SettingsShortcut("portfolio", "Cost basis method", "settings-cost-basis", "cost basis method fifo average"),
    )

@Composable
internal fun SettingSearchAnchor(
    active: String?,
    tag: String,
    content: @Composable () -> Unit,
) {
    val requester = remember { BringIntoViewRequester() }
    val selected = active == tag
    Box(
        Modifier.fillMaxWidth().bringIntoViewRequester(requester).then(
            if (selected) {
                Modifier.background(MaterialTheme.colorScheme.primary.copy(alpha = 0.08f), RoundedCornerShape(8.dp))
            } else {
                Modifier
            },
        ),
    ) { content() }
    LaunchedEffect(selected) {
        if (selected) {
            withFrameNanos { }
            requester.bringIntoView()
        }
    }
}

@Composable
internal fun SettingsSearchPanel(
    onDismiss: () -> Unit,
    onTheme: () -> Unit,
    onOpen: (SettingsDestination, String?) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val results = remember(query) { searchSettings(query) }
    val terms = remember(query) { settingsSearchTerms(query) }
    val theme = terms.joinToString(" ") in themeSearches
    val focus = remember { FocusRequester() }

    fun target(destination: SettingsDestination): SettingsShortcut? =
        shortcuts.filter { it.route == destination.route && it.matches(terms) }.singleOrNull()

    fun open(destination: SettingsDestination) = onOpen(destination, target(destination)?.tag)
    LaunchedEffect(Unit) { focus.requestFocus() }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            label = { Text("Search settings") },
            singleLine = true,
            keyboardOptions = enterKeyboard(last = true),
            keyboardActions =
                KeyboardActions(onDone = {
                    if (theme) onTheme() else results.singleOrNull()?.let(::open) ?: defaultKeyboardAction(ImeAction.Done)
                }),
            modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("settings-search-query"),
        )
        when {
            query.isBlank() -> SettingsNote("Try “restore”, “API key”, or “cost basis”.")
            theme -> {
                SettingsNote("Theme is at the top of Settings, outside the sections.")
                SettingsMenuRow(SettingsIcon.GENERAL, "Theme", "settings-match-theme", "Dark, light and system", onTheme)
            }
            results.isEmpty() -> SettingsNote("No matching sections. Try a shorter search.")
            else ->
                results.forEach { destination ->
                    val shortcut = target(destination)
                    SettingsMenuRow(
                        destination.icon,
                        shortcut?.title ?: destination.title,
                        "settings-match-${destination.route}",
                        summary = if (shortcut != null) destination.title else destination.summary,
                    ) { open(destination) }
                }
        }
        TextButton(onClick = onDismiss, modifier = Modifier.testTag("settings-search-close")) { Text("Close search") }
    }
}
