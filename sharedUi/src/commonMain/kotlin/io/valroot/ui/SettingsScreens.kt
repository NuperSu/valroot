package io.valroot.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.valroot.core.accounting.CostBasisMethod
import io.valroot.core.application.AssetListPreference
import io.valroot.core.application.GeneralPreferences
import io.valroot.core.application.NavigationDestination
import io.valroot.core.application.NavigationPreferences
import io.valroot.core.application.PortfolioSnapshot
import io.valroot.core.application.displayCurrencyLabel
import io.valroot.core.model.AssetId
import io.valroot.ui.model.LocalDesktopRail
import io.valroot.ui.model.SettingsActionRow
import io.valroot.ui.model.SettingsCard
import io.valroot.ui.model.SettingsIcon
import io.valroot.ui.model.SettingsMenuRow
import io.valroot.ui.model.SettingsNote
import io.valroot.ui.model.SettingsSectionLabel
import io.valroot.ui.model.SettingsSubHeader
import io.valroot.ui.model.SettingsSwitchRow
import io.valroot.ui.model.SettingsValueRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.time.Clock

/** Everything the Settings screens can change; the caller owns persistence, dialogs and navigation. */
internal class SettingsActions(
    val onAutomatic: (Boolean) -> Unit,
    val onWifi: (Boolean) -> Unit,
    val onCurrency: (String) -> Unit,
    val onAppearance: (AppearanceTheme) -> Unit,
    val onAssetPreference: (AssetListPreference) -> Unit,
    val onDialog: (String) -> Unit,
    val onExportCsv: () -> Unit,
    val onConnect: () -> Unit,
    val onLockNow: () -> Unit,
    val onRemoveLock: () -> Unit,
    val onSetup: (Boolean) -> Unit,
    val onRemoveExample: () -> Unit = {},
    val onGeneral: (GeneralPreferences) -> Unit = {},
    val onBiometric: (Boolean) -> Unit = {},
    val onScreenCaptureBlocked: (Boolean) -> Unit = {},
    /** Null removes the key. */
    val onCoingeckoKey: (String?) -> Unit = {},
    /** Null removes the key. Returns the rejection message, or null when the key was saved or removed. */
    val onAlchemyKey: suspend (String?) -> String? = { null },
    /** Null removes the key. Returns the rejection message, or null when the key was saved or removed. */
    val onHeliusKey: suspend (String?) -> String? = { null },
    val onOneInchKey: suspend (String?) -> String? = { null },
    val onEtherscanKey: suspend (String?) -> String? = { null },
    val onLockDelay: (Long) -> Unit = {},
    val onDestination: ((NavigationDestination) -> Unit)? = null,
    val onNavigation: ((NavigationPreferences) -> NavigationPreferences) -> Unit = {},
    val onLoadPriceStatus: suspend () -> String? = { null },
)

/** Device facts Settings shows but does not own. */
internal data class SettingsDevice(
    val defaultName: String = "This device",
    val biometric: BiometricUnlock = BiometricUnlock.UNSUPPORTED,
    val hasCoingeckoKey: Boolean = false,
    val lockDelayMillis: Long = io.valroot.core.application.DEFAULT_LOCK_DELAY_MILLIS,
    val hasAlchemyKey: Boolean = false,
    val hasHeliusKey: Boolean = false,
    val hasOneInchKey: Boolean = false,
    val hasEtherscanKey: Boolean = false,
    val deviceSyncSupported: Boolean = false,
    val defaultDisplayCurrency: AssetId? = null,
    val priceRefreshPhase: PriceRefreshPhase = PriceRefreshPhase.IDLE,
    val priceRefreshDetails: String? = null,
    val screenCaptureBlocked: Boolean? = null,
)

private fun lockDelayLabel(millis: Long) =
    when (millis) {
        0L -> "Immediately"
        3_600_000L -> "After 1 hour"
        else -> "After ${millis / 60_000L} minute${if (millis == 60_000L) "" else "s"}"
    }

private val currencies = listOf("USD" to "US dollar (USD)", "EUR" to "Euro (EUR)", "GBP" to "British pound (GBP)")

private fun currencyLabel(code: String?): String {
    val symbol = code?.let { displayCurrencyLabel(AssetId(it)) }.orEmpty()
    return if (symbol == "BTC") "Bitcoin (BTC)" else currencies.firstOrNull { it.first == symbol }?.second ?: symbol
}

/** Title shown by the shell for an open Settings section. */
internal fun settingsSectionTitle(section: String): String? =
    when (section) {
        "csv" -> "CSV Import History"
        "help" -> "Help"
        else -> SettingsDestination.entries.firstOrNull { it.route == section }?.title
    }

internal fun settingsParentSection(section: String): String = if (section == "csv") "data" else ""

/** More groups app destinations and settings. Internal route keys remain stable for other entry points. */
@Composable
internal fun ColumnScope.ProductSettings(
    data: PortfolioSnapshot?,
    preferences: RefreshPreferences,
    wifiOnlyRefreshSupported: Boolean,
    appearance: AppearanceTheme,
    assetPreference: AssetListPreference,
    hasLock: Boolean,
    onAdvanced: (Page) -> Unit,
    actions: SettingsActions,
    general: GeneralPreferences = GeneralPreferences(),
    device: SettingsDevice = SettingsDevice(),
    notifications: @Composable () -> Unit = {},
    csvImports: @Composable () -> Unit = {},
    sectionState: androidx.compose.runtime.MutableState<String> = rememberSaveable { mutableStateOf("") },
    /** Whether sections show their own back arrow; off where the surrounding screen has a back control for them. */
    sectionBack: Boolean = true,
    connections: @Composable () -> Unit = {},
) {
    var section by sectionState
    var jumpTarget by rememberSaveable { mutableStateOf<String?>(null) }
    val back =
        {
            section = ""
            jumpTarget = null
        }.takeIf { sectionBack }
    when (section) {
        "navigation" -> {
            if (sectionBack) SettingsSubHeader(SettingsDestination.NAVIGATION.title, back)
            NavigationSettings(
                general.navigation,
                general.landing,
                actions.onNavigation,
                onLanding = { actions.onGeneral(general.copy(landing = it)) },
            )
        }
        "general" -> {
            if (sectionBack) SettingsSubHeader(SettingsDestination.GENERAL.title, back)
            val defaultCurrency = device.defaultDisplayCurrency ?: data?.currency
            var currencyMenu by remember { mutableStateOf(false) }
            Box {
                SettingsValueRow("Display currency", currencyLabel(defaultCurrency?.value), tag = "settings-currency") {
                    currencyMenu = true
                }
                DropdownMenu(currencyMenu, { currencyMenu = false }) {
                    CurrencyMenuItems(label = ::currencyLabel) { code ->
                        currencyMenu = false
                        actions.onCurrency(code)
                    }
                }
            }
            var secondaryMenu by remember { mutableStateOf(false) }
            Box {
                SettingsValueRow(
                    "Secondary display currency",
                    general.secondaryCurrency?.let { currencyLabel(it.value) } ?: "None",
                    tag = "settings-secondary-currency",
                ) { secondaryMenu = true }
                DropdownMenu(secondaryMenu, { secondaryMenu = false }) {
                    DropdownMenuItem(
                        text = { Text("None") },
                        onClick = {
                            secondaryMenu = false
                            actions.onGeneral(general.copy(secondaryCurrency = null))
                        },
                        modifier = Modifier.testTag("settings-secondary-none"),
                    )
                    CurrencyMenuItems(exclude = defaultCurrency?.value, label = ::currencyLabel) { code ->
                        secondaryMenu = false
                        actions.onGeneral(general.copy(secondaryCurrency = AssetId(code)))
                    }
                }
            }
            SettingsNote("Applies to portfolio and analysis values. Valroot uses saved historical rates; Markets and candles stay in USD.")
            SettingsSectionLabel("Prices")
            SettingsActionRow("Prices and price sources", tag = "settings-prices") { actions.onDialog("price") }
            SettingSearchAnchor(jumpTarget, "settings-price-status") {
                PriceRefreshSettings(device, actions.onLoadPriceStatus)
            }
        }
        "portfolio" -> {
            if (sectionBack) SettingsSubHeader("Portfolio", back)
            SettingsSwitchRow("Hide empty holdings", assetPreference.hideEmpty, tag = "settings-hide-empty") {
                actions.onAssetPreference(assetPreference.copy(hideEmpty = it))
            }
            SettingsSwitchRow("Hide small holdings", assetPreference.hideSmall, tag = "settings-hide-small") {
                actions.onAssetPreference(assetPreference.copy(hideSmall = it))
            }
            SettingsSwitchRow("Show portfolio chart", general.showPortfolioChart, tag = "settings-show-chart") {
                actions.onGeneral(general.copy(showPortfolioChart = it))
            }
            SettingsSectionLabel("Accounting")
            SettingsSwitchRow(
                "Use zero cost basis for rewards",
                general.zeroBasisRewards,
                description =
                    "Transactions recorded as rewards, such as mining, staking, forks and airdrops, count with zero cost " +
                        "instead of their recorded value. Their recorded value is kept.",
                tag = "settings-zero-basis",
            ) { actions.onGeneral(general.copy(zeroBasisRewards = it)) }
            SettingSearchAnchor(jumpTarget, "settings-cost-basis") {
                var methodMenu by remember { mutableStateOf(false) }
                Box {
                    SettingsValueRow("Cost basis method", general.costBasisMethod.label, tag = "settings-cost-basis") { methodMenu = true }
                    DropdownMenu(methodMenu, { methodMenu = false }) {
                        CostBasisMethod.entries.forEach { method ->
                            DropdownMenuItem(
                                text = { Text(method.label) },
                                onClick = {
                                    methodMenu = false
                                    actions.onGeneral(general.copy(costBasisMethod = method))
                                },
                                modifier = Modifier.testTag("settings-cost-basis-${method.name.lowercase()}"),
                            )
                        }
                    }
                }
            }
            SettingsNote(
                "FIFO uses the oldest lots, LIFO the newest, and HIFO the highest unit cost first. Average cost " +
                    "weights all units of the same asset in an account. This changes gain reports, not your holdings.",
            )
            SettingsActionRow("Classification rules", tag = "settings-rules") { actions.onDialog("rule") }
        }
        "notifications" -> {
            if (sectionBack) SettingsSubHeader(SettingsDestination.NOTIFICATIONS.title, back)
            notifications()
        }
        "connections" -> {
            if (sectionBack) SettingsSubHeader(SettingsDestination.CONNECTIONS.title, back)
            SettingsSectionLabel("Accounts")
            SettingsActionRow("Add an account", tag = "settings-add-connection") { actions.onConnect() }
            connections()
            SettingsSectionLabel("Background updates")
            var explainingRefresh by rememberSaveable { mutableStateOf(false) }
            SettingSearchAnchor(jumpTarget, "automatic-refresh") {
                SettingsSwitchRow(
                    "Automatic refresh",
                    preferences.automaticRefresh,
                    description = "Refresh prices and account history with providers you’ve allowed.",
                    tag = "automatic-refresh",
                ) { enabled ->
                    if (enabled) explainingRefresh = true else actions.onAutomatic(false)
                }
            }
            if (explainingRefresh) {
                SettingsCard {
                    Text("Allow scheduled updates?", style = MaterialTheme.typography.titleSmall)
                    SettingsNote(
                        "Valroot will contact only providers you’ve already allowed. " +
                            "Choose or revoke access under Display & preferences › Prices and price sources.",
                    )
                    SettingsInlineActions(
                        enabled = true,
                        primary = "Turn on",
                        tag = "automatic-refresh-confirm",
                        onCancel = { explainingRefresh = false },
                    ) {
                        explainingRefresh = false
                        actions.onAutomatic(true)
                    }
                }
            }
            if (wifiOnlyRefreshSupported) {
                SettingsSwitchRow(
                    "Unmetered networks only in background",
                    preferences.wifiOnly,
                    description = "Applies to automatic refresh",
                    tag = "wifi-only-refresh",
                ) { actions.onWifi(it) }
            }
            SettingsActionRow("Connections FAQ", tag = "settings-connections-help") { section = "help" }
        }
        "keys" -> {
            if (sectionBack) SettingsSubHeader(SettingsDestination.PROVIDER_ACCESS.title, back)
            SettingsNote(
                "Valroot protects saved keys on this device. Password-encrypted portable backups can include them; " +
                    "device sync does not include credentials.",
            )
            SettingsSectionLabel("Exchange accounts")
            SettingsNote("Read-only exchange keys belong to their account. Kraken prices need no key.")
            SettingsActionRow("Manage exchange credentials", tag = "settings-exchange-credentials") { section = "connections" }

            // Switching away discards the unsaved secret. Never include the provider key in saveable state.
            var activeEditor by remember { mutableStateOf<String?>(null) }

            @Composable
            fun ProviderRow(
                id: String,
                name: String,
                value: String,
                saved: Boolean,
                help: String,
                save: suspend (String?) -> String?,
                validKey: (String) -> Boolean = { it.isNotBlank() },
            ) {
                SettingsValueRow(name, value, enabled = activeEditor == null, tag = "settings-$id-key") { activeEditor = id }
                if (activeEditor == id) {
                    ProviderKeyEditor(
                        name,
                        if (id == "coingecko") "settings-coingecko" else id,
                        saved,
                        help,
                        validKey,
                        save,
                    ) { activeEditor = null }
                }
            }

            SettingsSectionLabel("Market data")
            ProviderRow(
                "coingecko",
                "CoinGecko",
                if (device.hasCoingeckoKey) "Demo key added" else "Not set · public request limit",
                device.hasCoingeckoKey,
                "Market lists and price history work without a key. A free Demo key raises the request limit.",
                save = { key ->
                    actions.onCoingeckoKey(key)
                    null
                },
                validKey = { it.matches(Regex("[A-Za-z0-9_-]{10,100}")) },
            )
            SettingsSectionLabel("EVM networks")
            ProviderRow("alchemy", "Alchemy", keyState(device.hasAlchemyKey), device.hasAlchemyKey, ALCHEMY_KEY_HELP, actions.onAlchemyKey)
            ProviderRow("oneinch", "1inch", keyState(device.hasOneInchKey), device.hasOneInchKey, ONE_INCH_KEY_HELP, actions.onOneInchKey)
            ProviderRow(
                "etherscan",
                "Etherscan",
                keyState(device.hasEtherscanKey),
                device.hasEtherscanKey,
                ETHERSCAN_KEY_HELP,
                actions.onEtherscanKey,
            )
            SettingsSectionLabel("Solana")
            ProviderRow("helius", "Helius", keyState(device.hasHeliusKey), device.hasHeliusKey, HELIUS_KEY_HELP, actions.onHeliusKey)
        }
        "security" -> {
            if (sectionBack) SettingsSubHeader(SettingsDestination.SECURITY.title, back)
            SettingSearchAnchor(jumpTarget, "settings-hide-amounts") {
                SettingsSwitchRow(
                    "Hide portfolio amounts",
                    general.hideAmounts,
                    description = "Mask sensitive balances when sharing your screen.",
                    tag = "settings-hide-amounts",
                ) { actions.onGeneral(general.copy(hideAmounts = it)) }
            }
            SettingsSectionLabel("App lock")
            SettingsNote("App lock protects the screen, not the local database. Use device encryption to protect saved records.")
            var removingLock by remember { mutableStateOf(false) }
            SettingsSwitchRow(
                "Password Lock",
                hasLock,
                description =
                    if (hasLock) {
                        "Valroot asks for your password when you return."
                    } else {
                        "Set a password to lock Valroot on this device."
                    },
                tag = "settings-lock",
            ) { if (it) actions.onDialog("lock") else removingLock = true }
            if (removingLock && hasLock) {
                SettingsCard {
                    Text("Turn off app lock?", style = MaterialTheme.typography.titleSmall)
                    SettingsNote(
                        "Anyone using this device will be able to open Valroot without a password or fingerprint. " +
                            "Your portfolio records are not deleted.",
                    )
                    SettingsInlineActions(
                        enabled = true,
                        primary = "Turn off app lock",
                        tag = "settings-remove-lock-confirm",
                        onCancel = { removingLock = false },
                    ) {
                        removingLock = false
                        actions.onRemoveLock()
                    }
                }
            }
            var delayMenu by remember { mutableStateOf(false) }
            SettingSearchAnchor(jumpTarget, "settings-lock-delay") {
                SettingsValueRow(
                    "Lock after leaving Valroot",
                    lockDelayLabel(device.lockDelayMillis),
                    enabled = hasLock,
                    tag = "settings-lock-delay",
                ) { delayMenu = true }
                DropdownMenu(delayMenu, { delayMenu = false }) {
                    io.valroot.core.application.LOCK_DELAYS.forEach { millis ->
                        DropdownMenuItem(
                            text = { Text(lockDelayLabel(millis)) },
                            onClick = {
                                delayMenu = false
                                actions.onLockDelay(millis)
                            },
                            modifier = Modifier.testTag("settings-lock-delay-$millis"),
                        )
                    }
                }
            }
            SettingsActionRow("Lock now", enabled = hasLock, tag = "settings-lock-now") { actions.onLockNow() }
            if (device.biometric != BiometricUnlock.UNSUPPORTED) {
                SettingsSwitchRow(
                    "Fingerprint Authentication",
                    device.biometric == BiometricUnlock.ON,
                    enabled = hasLock && device.biometric in setOf(BiometricUnlock.ON, BiometricUnlock.OFF),
                    description =
                        when {
                            device.biometric == BiometricUnlock.NOT_ENROLLED -> "Add a fingerprint in your device settings first."
                            !hasLock -> "Set a password first."
                            else -> "Unlock with a fingerprint; the password still works."
                        },
                    tag = "settings-biometric",
                ) { actions.onBiometric(it) }
            }
            device.screenCaptureBlocked?.let { blocked ->
                SettingsSwitchRow(
                    "Block screenshots and screen sharing",
                    blocked,
                    description = "Applies on this device. The Valroot preview in Recent Apps stays hidden either way.",
                    tag = "settings-screen-capture",
                ) { actions.onScreenCaptureBlocked(it) }
            }
        }
        "data" -> {
            if (sectionBack) SettingsSubHeader(SettingsDestination.DATA.title, back)
            SettingsSectionLabel("This device")
            var naming by rememberSaveable { mutableStateOf(false) }
            SettingSearchAnchor(jumpTarget, "settings-device-name") {
                SettingsValueRow("Device name", general.deviceName ?: device.defaultName, tag = "settings-device-name") { naming = true }
            }
            if (naming) {
                var name by rememberSaveable { mutableStateOf(general.deviceName ?: device.defaultName) }
                val valid = name.trim().length <= 40 && name.none { it.isISOControl() }

                fun saveName() {
                    if (!valid) return
                    naming = false
                    actions.onGeneral(general.copy(deviceName = name.trim().takeIf { it.isNotEmpty() && it != device.defaultName }))
                }
                SettingsCard {
                    OutlinedTextField(
                        name,
                        { name = it },
                        label = { Text("Device name") },
                        singleLine = true,
                        isError = !valid,
                        supportingText = { Text("Up to 40 characters. Leave empty to use \"${device.defaultName}\".") },
                        keyboardOptions = enterKeyboard(last = true),
                        keyboardActions = enterActions(::saveName),
                        modifier = Modifier.fillMaxWidth().testTag("settings-device-name-field"),
                    )
                    SettingsInlineActions(valid, "Save name", "settings-device-name-save", { naming = false }, ::saveName)
                }
            }
            SettingsSectionLabel("Backup and restore")
            SettingsNote("Portable backups use a password you choose and can include saved provider credentials.")
            SettingSearchAnchor(jumpTarget, "settings-backup") {
                SettingsActionRow("Create Encrypted Backup", tag = "settings-backup") { actions.onDialog("backup") }
            }
            SettingSearchAnchor(jumpTarget, "settings-restore") {
                SettingsActionRow("Restore From Backup", tag = "settings-restore") { actions.onDialog("restore") }
            }
            if (device.deviceSyncSupported) {
                SettingsActionRow(
                    "Sync with another device",
                    tag = "settings-device-sync",
                ) { actions.onDialog("device-sync") }
            }
            SettingsSectionLabel("History and files")
            SettingSearchAnchor(jumpTarget, "settings-history") {
                SettingsActionRow("Full Transaction History", tag = "settings-history") { onAdvanced(Page.ACTIVITY) }
            }
            SettingsActionRow("Export Data (CSV)", tag = "settings-export") { actions.onExportCsv() }
            SettingSearchAnchor(jumpTarget, "settings-exchange-import") {
                SettingsActionRow("Import exchange exports", tag = "settings-exchange-import") { actions.onDialog("exchange-import") }
            }
            SettingsActionRow("CSV Import History", tag = "settings-csv-history") { section = "csv" }
            if (data?.sampleData == true) {
                var confirm by remember { mutableStateOf(false) }
                SettingsActionRow("Remove example data", tag = "settings-remove-example") { confirm = true }
                if (confirm) {
                    AlertDialog(
                        onDismissRequest = { confirm = false },
                        title = { Text("Remove example data?") },
                        text = {
                            Text(
                                "Example transactions are reversed and kept in history, example prices stop valuing your coins, " +
                                    "and the example account and portfolio are removed from view. Your own records are unchanged.",
                            )
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                confirm = false
                                actions.onRemoveExample()
                            }, modifier = Modifier.testTag("settings-remove-example-confirm")) { Text("Remove") }
                        },
                        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
                    )
                }
            }
            SettingsSectionLabel("Delete local data")
            SettingsActionRow("Erase local portfolio data", tag = "settings-erase", color = MaterialTheme.colorScheme.error) {
                actions.onDialog("wipe")
            }
        }
        "support" -> {
            if (sectionBack) SettingsSubHeader(SettingsDestination.SUPPORT.title, back)
            SettingsActionRow("Help", tag = "settings-help") { section = "help" }
            SettingsActionRow("Resume setup", tag = "settings-resume-setup") { actions.onSetup(false) }
            SettingsActionRow("Restart setup", tag = "settings-restart-setup") { actions.onSetup(true) }
        }
        "csv" -> {
            if (sectionBack) SettingsSubHeader("CSV Import History") { section = "data" }
            csvImports()
        }
        "help" -> {
            if (sectionBack) SettingsSubHeader("Help", back)
            SettingsHelp()
        }
        else -> {
            if (!LocalDesktopRail.current) {
                actions.onDestination?.let { open ->
                    SettingsSectionLabel("Workspace")
                    NavigationDestination.entries
                        .filter { it !in general.navigation.primary && it != NavigationDestination.ALERTS }
                        .forEach { destination ->
                            val (icon, summary) =
                                when (destination) {
                                    NavigationDestination.PORTFOLIO -> SettingsIcon.PORTFOLIO to "Value, holdings and changes"
                                    NavigationDestination.MARKETS -> SettingsIcon.GENERAL to "Market prices and discovery"
                                    NavigationDestination.ANALYSIS -> SettingsIcon.PORTFOLIO to "Allocation and performance"
                                    NavigationDestination.ACTIVITY -> SettingsIcon.DATA to "Search and filter transactions"
                                    NavigationDestination.ACCOUNTS -> SettingsIcon.CONNECTIONS to "Balances and connected sources"
                                    NavigationDestination.FAVORITES -> SettingsIcon.PORTFOLIO to "Coins you starred"
                                    NavigationDestination.ALERTS -> SettingsIcon.NOTIFICATIONS to "Price alerts and updates"
                                }
                            SettingsMenuRow(
                                icon,
                                destination.modelPage.label,
                                "more-${destination.name.lowercase()}",
                                summary,
                            ) { open(destination) }
                        }
                }
            }

            SettingsSectionLabel("Settings")
            var searching by remember { mutableStateOf(false) }
            SettingsActionRow(SETTINGS_SEARCH_LABEL, tag = "settings-search") { searching = !searching }
            if (searching) {
                SettingsSearchPanel(
                    onDismiss = { searching = false },
                    onTheme = {
                        searching = false
                        jumpTarget = "settings-appearance"
                    },
                ) { destination, anchor ->
                    searching = false
                    jumpTarget = anchor
                    section = destination.route
                }
            } else {
                SettingSearchAnchor(jumpTarget, "settings-appearance") {
                    Column(Modifier.padding(vertical = 12.dp)) {
                        Text(
                            "Theme",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(bottom = 6.dp),
                        )
                        AppearanceSelector(appearance, actions.onAppearance)
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                SettingsDestination.entries.forEach { destination ->
                    if (destination == SettingsDestination.PROVIDER_ACCESS) SettingsSectionLabel("Advanced & help")
                    SettingsMenuRow(
                        destination.icon,
                        destination.title,
                        "settings-${destination.route}",
                        destination.summary,
                    ) {
                        jumpTarget = null
                        section = destination.route
                    }
                }
            }
        }
    }
}

@Composable
private fun PriceRefreshSettings(
    device: SettingsDevice,
    load: suspend () -> String?,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var details by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    LaunchedEffect(expanded, device.priceRefreshPhase, device.priceRefreshDetails) {
        if (!expanded) return@LaunchedEffect
        loading = true
        try {
            details = device.priceRefreshDetails ?: load()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            details = "Could not read the last refresh result. Close and open this section to retry."
        } finally {
            loading = false
        }
    }
    val phase =
        when (device.priceRefreshPhase) {
            PriceRefreshPhase.QUEUED -> "Queued"
            PriceRefreshPhase.RUNNING -> "Refreshing"
            PriceRefreshPhase.IDLE -> "Show last result"
        }
    Column(Modifier.fillMaxWidth()) {
        SettingsValueRow("Price refresh status", phase, tag = "settings-price-status") { expanded = !expanded }
        if (expanded) {
            SettingsCard {
                when (device.priceRefreshPhase) {
                    PriceRefreshPhase.QUEUED -> SettingsNote("Update queued. Saved prices stay available.")
                    PriceRefreshPhase.RUNNING -> SettingsNote("Updating prices. Saved prices stay available.")
                    PriceRefreshPhase.IDLE -> Unit
                }
                SettingsNote(
                    details ?: if (loading) "Reading the last result…" else "No price refresh has been recorded on this device.",
                )
            }
        }
    }
}

private fun keyState(saved: Boolean) = if (saved) "Set" else "Not set"

@Composable
private fun SettingsInlineActions(
    enabled: Boolean,
    primary: String,
    tag: String,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Button(onClick = onConfirm, enabled = enabled, modifier = Modifier.fillMaxWidth().testTag(tag)) { Text(primary) }
        TextButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) { Text("Cancel") }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProviderKeyEditor(
    name: String,
    tag: String,
    hasKey: Boolean,
    help: String,
    valid: (String) -> Boolean,
    save: suspend (String?) -> String?,
    close: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    var key by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val canSave = !busy && valid(key.trim())

    fun submit(value: String?) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                error = save(value)
                if (error == null) close()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = "Could not update the key on this device. Try again."
            } finally {
                busy = false
            }
        }
    }

    SettingsCard {
        SettingsNote(help)
        OutlinedTextField(
            key,
            {
                key = it
                error = null
            },
            label = { Text(if (name == "CoinGecko") "Demo API key" else "$name API key") },
            enabled = !busy,
            singleLine = true,
            isError = error != null || key.isNotEmpty() && !valid(key.trim()),
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = enterKeyboard(last = true, base = SecretKeyboard),
            keyboardActions = enterActions { if (canSave) submit(key.trim()) },
            modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("$tag-key-field"),
        )
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("$tag-key-error")) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { submit(key.trim()) }, enabled = canSave, modifier = Modifier.testTag("$tag-key-save")) { Text("Save") }
            if (hasKey) {
                TextButton(onClick = { submit(null) }, enabled = !busy, modifier = Modifier.testTag("$tag-key-remove")) { Text("Remove") }
            }
            TextButton(onClick = close, enabled = !busy) { Text("Cancel") }
        }
    }
}

/** "just now", "5 minutes ago", "3 hours ago" or "2 days ago" for a past epoch-millis time. */
internal fun relativeAgo(millis: Long): String {
    val minutes = ((Clock.System.now().toEpochMilliseconds() - millis) / 60_000L).coerceAtLeast(0)

    fun plural(
        count: Long,
        unit: String,
    ) = "$count $unit${if (count == 1L) "" else "s"} ago"
    return when {
        minutes < 1 -> "just now"
        minutes < 60 -> plural(minutes, "minute")
        minutes < 48 * 60 -> plural(minutes / 60, "hour")
        else -> plural(minutes / (24 * 60), "day")
    }
}
