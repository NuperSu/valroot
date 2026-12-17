package io.valroot.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import io.valroot.ui.model.SettingsIcon
import io.valroot.ui.model.SettingsMenuRow
import io.valroot.ui.model.SettingsNote

internal const val SETTINGS_SEARCH_LABEL = "Find a settings section"

private val settingsSearchSeparators = Regex("[^a-z0-9]+")

private fun settingsSearchTerms(text: String): List<String> = text.lowercase().split(settingsSearchSeparators).filter(String::isNotEmpty)

private val themeSearches = setOf("theme", "themes", "appearance", "dark", "dark mode", "light", "light mode", "system theme")

/** The main settings sections in menu order. Search indexes labels and common terms, never user data. */
internal enum class SettingsDestination(
    val route: String,
    val title: String,
    val icon: SettingsIcon,
    keywords: String,
) {
    GENERAL("general", "General", SettingsIcon.GENERAL, "local secondary fiat currency default landing page prices price sources"),
    PORTFOLIO(
        "portfolio",
        "Portfolio",
        SettingsIcon.PORTFOLIO,
        "hide empty small zero holdings balances show chart rewards cost basis fifo average classification rules",
    ),
    NOTIFICATIONS(
        "notifications",
        "Notifications",
        SettingsIcon.NOTIFICATIONS,
        "daily portfolio update significant price changes all-time highs lows price alerts recent notifications",
    ),
    CONNECTIONS(
        "connections",
        "Connections",
        SettingsIcon.CONNECTIONS,
        "add new connection account wallet exchange auto-sync automatic refresh background wifi wi-fi unmetered networks faq",
    ),
    PROVIDER_ACCESS(
        "keys",
        "Provider access",
        SettingsIcon.KEYS,
        "api keys coingecko alchemy helius 1inch etherscan market data evm networks solana exchange accounts manage credentials",
    ),
    SECURITY("security", "Security", SettingsIcon.SECURITY, "passcode password lock delay fingerprint biometric timeout"),
    DATA(
        "data",
        "Devices & Data",
        SettingsIcon.DATA,
        "device name rename encrypted backup restore sync full transaction history csv import exchange exports erase local data remove example",
    ),
    SUPPORT("support", "Support", SettingsIcon.SUPPORT, "help faq privacy resume restart setup onboarding"),
    ;

    private val searchable = settingsSearchTerms("$title $keywords")

    fun matches(terms: List<String>): Boolean = terms.all { term -> searchable.any { it.startsWith(term) } }
}

internal fun searchSettings(query: String): List<SettingsDestination> {
    val terms = settingsSearchTerms(query)
    return if (terms.isEmpty()) emptyList() else SettingsDestination.entries.filter { it.matches(terms) }
}

@Composable
internal fun SettingsSearchDialog(
    onDismiss: () -> Unit,
    onOpen: (SettingsDestination) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val results = remember(query) { searchSettings(query) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(SETTINGS_SEARCH_LABEL) },
        text = {
            Column {
                val focus = remember { FocusRequester() }
                LaunchedEffect(Unit) { focus.requestFocus() }
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("Search settings") },
                    singleLine = true,
                    keyboardOptions = enterKeyboard(last = true),
                    keyboardActions =
                        KeyboardActions(onDone = { results.singleOrNull()?.let(onOpen) ?: defaultKeyboardAction(ImeAction.Done) }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("settings-search-query"),
                )
                when {
                    query.isBlank() -> SettingsNote("Try “backup”, “API key”, or “cost basis”.")
                    settingsSearchTerms(query).joinToString(" ") in themeSearches ->
                        SettingsNote("Theme is at the top of Settings, outside the sections.")
                    results.isEmpty() -> SettingsNote("No matching sections. Try a shorter search.")
                    else -> {
                        SettingsNote("Choose a section to open it.")
                        Column(Modifier.heightIn(max = 248.dp).verticalScroll(rememberScrollState())) {
                            results.forEach { destination ->
                                SettingsMenuRow(destination.icon, destination.title, "settings-match-${destination.route}") {
                                    onOpen(destination)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("settings-search-close")) { Text("Close") }
        },
    )
}
