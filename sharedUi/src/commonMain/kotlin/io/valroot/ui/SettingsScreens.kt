package io.valroot.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.valroot.core.accounting.CostBasisMethod
import io.valroot.core.application.AssetListPreference
import io.valroot.core.application.GeneralPreferences
import io.valroot.core.application.LandingPage
import io.valroot.core.application.PortfolioSnapshot
import io.valroot.core.model.AssetId
import io.valroot.ui.model.SettingsActionRow
import io.valroot.ui.model.SettingsIcon
import io.valroot.ui.model.SettingsMenuRow
import io.valroot.ui.model.SettingsNote
import io.valroot.ui.model.SettingsSectionLabel
import io.valroot.ui.model.SettingsSubHeader
import io.valroot.ui.model.SettingsSwitchRow
import io.valroot.ui.model.SettingsValueRow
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
    /** Null removes the key. */
    val onCoingeckoKey: (String?) -> Unit = {},
    /** Null removes the key. Returns the rejection message, or null when the key was saved or removed. */
    val onAlchemyKey: suspend (String?) -> String? = { null },
    /** Null removes the key. Returns the rejection message, or null when the key was saved or removed. */
    val onHeliusKey: suspend (String?) -> String? = { null },
    val onOneInchKey: suspend (String?) -> String? = { null },
    val onEtherscanKey: suspend (String?) -> String? = { null },
    val onLockDelay: (Long) -> Unit = {},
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
)

private fun lockDelayLabel(millis: Long) =
    when (millis) {
        0L -> "Immediately"
        3_600_000L -> "After 1 hour"
        else -> "After ${millis / 60_000L} minute${if (millis == 60_000L) "" else "s"}"
    }

private val currencies = listOf("USD" to "US dollar (USD)", "EUR" to "Euro (EUR)", "GBP" to "British pound (GBP)")

private fun currencyLabel(code: String?) = currencies.firstOrNull { it.first == code }?.second ?: code.orEmpty()

/** Title shown by the shell for an open Settings section. */
internal fun settingsSectionTitle(section: String): String? =
    when (section) {
        "general" -> "General"
        "portfolio" -> "Portfolio"
        "notifications" -> "Notifications"
        "connections" -> "Connections"
        "keys" -> "Provider access"
        "security" -> "Security"
        "data" -> "Devices & Data"
        "support" -> "Support"
        "csv" -> "CSV Import History"
        "help" -> "Help"
        else -> null
    }

internal fun settingsParentSection(section: String): String = if (section == "csv") "data" else ""

private val LandingPage.label get() =
    when (this) {
        LandingPage.MAIN -> "Main"
        LandingPage.PORTFOLIO -> "Portfolio"
        LandingPage.INSIGHTS -> "Insights"
    }

/** Settings as a list of destinations; each opens its own page. Rows for features scheduled for a later phase are dimmed. */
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
    val back = { section = "" }.takeIf { sectionBack }
    when (section) {
        "general" -> {
            if (sectionBack) SettingsSubHeader("General", back)
            var currencyMenu by remember { mutableStateOf(false) }
            Box {
                SettingsValueRow("Local Fiat Currency", currencyLabel(data?.currency?.value), tag = "settings-currency") {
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
                    "Secondary Fiat Currency",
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
                    CurrencyMenuItems(exclude = data?.currency?.value, label = ::currencyLabel) { code ->
                        secondaryMenu = false
                        actions.onGeneral(general.copy(secondaryCurrency = AssetId(code)))
                    }
                }
            }
            var landingMenu by remember { mutableStateOf(false) }
            Box {
                SettingsValueRow("Default Landing", general.landing.label, tag = "settings-landing") { landingMenu = true }
                DropdownMenu(landingMenu, { landingMenu = false }) {
                    LandingPage.entries.forEach { landing ->
                        DropdownMenuItem(
                            text = { Text(landing.label) },
                            onClick = {
                                landingMenu = false
                                actions.onGeneral(general.copy(landing = landing))
                            },
                            modifier = Modifier.testTag("settings-landing-${landing.name.lowercase()}"),
                        )
                    }
                }
            }
            SettingsActionRow("Prices and price sources", tag = "settings-prices") { actions.onDialog("price") }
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
            SettingsSwitchRow(
                "Use 0 cost basis for rewards",
                general.zeroBasisRewards,
                description =
                    "Transactions recorded as rewards, such as mining, staking, forks and airdrops, count with zero cost " +
                        "instead of their recorded value. Their recorded value is kept.",
                tag = "settings-zero-basis",
            ) { actions.onGeneral(general.copy(zeroBasisRewards = it)) }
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
            SettingsNote(
                "FIFO sells your oldest coins first, each at its own cost. Average cost gives every coin of an asset in " +
                    "one account the same cost. Both give the same total gain; they split it differently between " +
                    "realized and unrealized.",
            )
            SettingsActionRow("Classification rules", tag = "settings-rules") { actions.onDialog("rule") }
        }
        "notifications" -> {
            if (sectionBack) SettingsSubHeader("Notifications", back)
            notifications()
        }
        "connections" -> {
            if (sectionBack) SettingsSubHeader("Connections", back)
            SettingsSectionLabel("All connections")
            connections()
            SettingsSectionLabel("More")
            SettingsActionRow("Add New Connection", tag = "settings-add-connection") { actions.onConnect() }
            SettingsSwitchRow(
                "Auto-sync",
                preferences.automaticRefresh,
                description = "Allowed prices hourly and wallets every 30 minutes",
                tag = "automatic-refresh",
            ) { actions.onAutomatic(it) }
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
            if (sectionBack) SettingsSubHeader("Provider access", back)
            SettingsSectionLabel("Exchange accounts")
            SettingsNote("Read-only exchange keys belong to their account. Kraken prices need no key.")
            SettingsActionRow("Manage exchange credentials", tag = "settings-exchange-credentials") { section = "connections" }
            SettingsSectionLabel("Market data")
            var editing by remember { mutableStateOf(false) }
            SettingsValueRow(
                "CoinGecko",
                if (device.hasCoingeckoKey) "Demo key added" else "Not set · public request limit",
                tag = "settings-coingecko-key",
            ) { editing = true }
            SettingsNote(
                "Market lists and price history work without a key. A free CoinGecko Demo key raises the request limit. " +
                    "Keys stay on this device and are not included in backups.",
            )
            if (editing) {
                var key by remember { mutableStateOf("") }
                val valid = key.trim().matches(Regex("[A-Za-z0-9_-]{10,100}"))
                AlertDialog(
                    onDismissRequest = { editing = false },
                    title = { Text("CoinGecko API key") },
                    text = {
                        OutlinedTextField(
                            key,
                            { key = it },
                            singleLine = true,
                            label = { Text("Demo API key") },
                            isError = key.isNotEmpty() && !valid,
                            visualTransformation =
                                androidx.compose.ui.text.input
                                    .PasswordVisualTransformation(),
                            keyboardOptions = enterKeyboard(last = true, base = SecretKeyboard),
                            keyboardActions =
                                enterActions {
                                    if (valid) {
                                        editing = false
                                        actions.onCoingeckoKey(key.trim())
                                    }
                                },
                            modifier = Modifier.testTag("settings-coingecko-key-field"),
                        )
                    },
                    confirmButton = {
                        TextButton(enabled = valid, onClick = {
                            editing = false
                            actions.onCoingeckoKey(key.trim())
                        }, modifier = Modifier.testTag("settings-coingecko-key-save")) { Text("Save") }
                    },
                    dismissButton = {
                        Row {
                            if (device.hasCoingeckoKey) {
                                TextButton(onClick = {
                                    editing = false
                                    actions.onCoingeckoKey(null)
                                }, modifier = Modifier.testTag("settings-coingecko-key-remove")) { Text("Remove") }
                            }
                            TextButton(onClick = { editing = false }) { Text("Cancel") }
                        }
                    },
                )
            }
            SettingsSectionLabel("EVM networks")
            var editingAlchemy by remember { mutableStateOf(false) }
            SettingsValueRow(
                "Alchemy",
                if (device.hasAlchemyKey) "Set" else "Not set",
                tag = "settings-alchemy-key",
            ) { editingAlchemy = true }
            SettingsNote(ALCHEMY_KEY_HELP)
            if (editingAlchemy) {
                AlchemyKeyDialog(device.hasAlchemyKey, actions.onAlchemyKey) { editingAlchemy = false }
            }
            var editingOneInch by remember { mutableStateOf(false) }
            SettingsValueRow(
                "1inch",
                if (device.hasOneInchKey) "Set" else "Not set",
                tag = "settings-oneinch-key",
            ) { editingOneInch = true }
            SettingsNote(ONE_INCH_KEY_HELP)
            if (editingOneInch) {
                AlchemyKeyDialog(
                    device.hasOneInchKey,
                    actions.onOneInchKey,
                    "1inch",
                    ONE_INCH_KEY_HELP,
                    "oneinch",
                ) { editingOneInch = false }
            }
            var editingEtherscan by remember { mutableStateOf(false) }
            SettingsValueRow(
                "Etherscan",
                if (device.hasEtherscanKey) "Set" else "Not set",
                tag = "settings-etherscan-key",
            ) { editingEtherscan = true }
            SettingsNote(ETHERSCAN_KEY_HELP)
            if (editingEtherscan) {
                AlchemyKeyDialog(
                    device.hasEtherscanKey,
                    actions.onEtherscanKey,
                    "Etherscan",
                    ETHERSCAN_KEY_HELP,
                    "etherscan",
                ) { editingEtherscan = false }
            }
            SettingsSectionLabel("Solana")
            var editingHelius by remember { mutableStateOf(false) }
            SettingsValueRow("Helius", if (device.hasHeliusKey) "Set" else "Not set", tag = "settings-helius-key") { editingHelius = true }
            SettingsNote(HELIUS_KEY_HELP)
            if (editingHelius) {
                AlchemyKeyDialog(device.hasHeliusKey, actions.onHeliusKey, "Helius", HELIUS_KEY_HELP, "helius") { editingHelius = false }
            }
        }
        "security" -> {
            if (sectionBack) SettingsSubHeader("Security", back)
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
            ) { if (it) actions.onDialog("lock") else actions.onRemoveLock() }
            var delayMenu by remember { mutableStateOf(false) }
            Box {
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
        }
        "data" -> {
            if (sectionBack) SettingsSubHeader("Devices & Data", back)
            SettingsSectionLabel("This device")
            var naming by remember { mutableStateOf(false) }
            SettingsValueRow("Device Name", general.deviceName ?: device.defaultName, tag = "settings-device-name") { naming = true }
            if (naming) {
                var name by remember { mutableStateOf(general.deviceName ?: device.defaultName) }
                val valid = name.trim().length <= 40 && name.none { it.isISOControl() }
                AlertDialog(
                    onDismissRequest = { naming = false },
                    title = { Text("Device name") },
                    text = {
                        OutlinedTextField(
                            name,
                            { name = it },
                            singleLine = true,
                            isError = !valid,
                            supportingText = { Text("Up to 40 characters. Leave empty to use \"${device.defaultName}\".") },
                            keyboardOptions = enterKeyboard(last = true),
                            keyboardActions =
                                enterActions {
                                    if (valid) {
                                        naming = false
                                        actions.onGeneral(
                                            general.copy(deviceName = name.trim().takeIf { it.isNotEmpty() && it != device.defaultName }),
                                        )
                                    }
                                },
                            modifier = Modifier.testTag("settings-device-name-field"),
                        )
                    },
                    confirmButton = {
                        TextButton(enabled = valid, onClick = {
                            naming = false
                            actions.onGeneral(general.copy(deviceName = name.trim().takeIf { it.isNotEmpty() && it != device.defaultName }))
                        }, modifier = Modifier.testTag("settings-device-name-save")) { Text("Save") }
                    },
                    dismissButton = { TextButton(onClick = { naming = false }) { Text("Cancel") } },
                )
            }
            SettingsSectionLabel("Backup and restore")
            SettingsActionRow("Create Encrypted Backup", tag = "settings-backup") { actions.onDialog("backup") }
            SettingsActionRow("Restore From Backup", tag = "settings-restore") { actions.onDialog("restore") }
            if (device.deviceSyncSupported) {
                SettingsActionRow(
                    "Sync with another device",
                    tag = "settings-device-sync",
                ) { actions.onDialog("device-sync") }
            }
            SettingsSectionLabel("History and files")
            SettingsActionRow("Full Transaction History", tag = "settings-history") { onAdvanced(Page.ACTIVITY) }
            SettingsActionRow("Export Data (CSV)", tag = "settings-export") { actions.onExportCsv() }
            SettingsActionRow("Import exchange exports", tag = "settings-exchange-import") { actions.onDialog("exchange-import") }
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
            SettingsSectionLabel("Danger zone")
            SettingsActionRow("Erase local portfolio data", tag = "settings-erase", color = MaterialTheme.colorScheme.error) {
                actions.onDialog("wipe")
            }
        }
        "support" -> {
            if (sectionBack) SettingsSubHeader("Support", back)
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
            Column(Modifier.padding(vertical = 12.dp)) {
                Text(
                    "Theme",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(bottom = 6.dp),
                )
                AppearanceSelector(appearance, actions.onAppearance)
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
            SettingsMenuRow(SettingsIcon.GENERAL, "General", "settings-general") { section = "general" }
            SettingsMenuRow(SettingsIcon.PORTFOLIO, "Portfolio", "settings-portfolio") { section = "portfolio" }
            SettingsMenuRow(SettingsIcon.NOTIFICATIONS, "Notifications", "settings-notifications") { section = "notifications" }
            SettingsMenuRow(SettingsIcon.CONNECTIONS, "Connections", "settings-connections") { section = "connections" }
            SettingsMenuRow(SettingsIcon.KEYS, "Provider access", "settings-keys") { section = "keys" }
            SettingsMenuRow(SettingsIcon.SECURITY, "Security", "settings-security") { section = "security" }
            SettingsMenuRow(SettingsIcon.DATA, "Devices & Data", "settings-data") { section = "data" }
            SettingsMenuRow(SettingsIcon.SUPPORT, "Support", "settings-support") { section = "support" }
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
