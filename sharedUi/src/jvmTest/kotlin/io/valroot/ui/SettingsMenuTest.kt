package io.valroot.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import io.valroot.core.accounting.CostBasisMethod
import io.valroot.core.application.AssetListPreference
import io.valroot.core.application.GeneralPreferences
import io.valroot.core.application.LandingPage
import io.valroot.core.model.AssetId
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class SettingsMenuTest {
    @Test fun menuOpensSectionsAndKeepsActionsInTheirPurposeGroups() {
        val calls = mutableListOf<String>()
        val actions =
            SettingsActions(
                onAutomatic = { calls += "automatic:$it" },
                onWifi = { calls += "wifi:$it" },
                onCurrency = { calls += "currency:$it" },
                onAppearance = { calls += "appearance:${it.key}" },
                onAssetPreference = { calls += "hide-empty:${it.hideEmpty}" },
                onDialog = { calls += "dialog:$it" },
                onExportCsv = { calls += "export" },
                onConnect = { calls += "connect" },
                onLockNow = { calls += "lock-now" },
                onRemoveLock = { calls += "remove-lock" },
                onSetup = { calls += "setup:$it" },
            )
        runDesktopComposeUiTest(width = 390, height = 1600) {
            setContent {
                ValrootTheme(AppearanceTheme.DARK) {
                    Column {
                        ProductSettings(null, RefreshPreferences(), false, AppearanceTheme.DARK, AssetListPreference(), false, {}, actions)
                    }
                }
            }
            onNodeWithText("Subscriptions").assertDoesNotExist()
            // Auto-sync is with the other sync settings, under Connections.
            onNodeWithTag("automatic-refresh").assertDoesNotExist()
            onNodeWithTag("settings-connections").performClick()
            onNodeWithTag("automatic-refresh").performClick()
            assertEquals(emptyList(), calls, "Opening the explanation is not provider consent")
            onNodeWithTag("automatic-refresh-confirm").performClick()
            onNodeWithTag("settings-back").performClick()
            onNodeWithTag("settings-portfolio").performClick()
            onNodeWithTag("settings-hide-empty").performClick()
            onNodeWithTag("settings-back").performClick()
            onNodeWithTag("settings-connections").performClick()
            onNodeWithTag("settings-add-connection").performClick()
            onNodeWithTag("settings-back").performClick()
            onNodeWithTag("settings-data").performClick()
            onNodeWithText("THIS DEVICE").assertExists()
            onNodeWithText("BACKUP AND RESTORE").assertExists()
            onNodeWithText("HISTORY AND FILES").assertExists()
            onNodeWithText("Transfer Data").assertDoesNotExist()
            onNodeWithText("Sync Data").assertDoesNotExist()
            onNodeWithTag("settings-csv-history").performClick()
            onNodeWithTag("settings-export").assertDoesNotExist()
            onNodeWithTag("settings-back").performClick()
            onNodeWithTag("settings-export").performClick()
            onNodeWithTag("settings-back").performClick()
            onNodeWithTag("settings-security").performClick()
            onNodeWithTag("settings-lock-now").assertIsNotEnabled()
            onNodeWithText("Password Lock").assertExists()
            onNodeWithTag("settings-biometric").assertDoesNotExist()
            assertEquals(listOf("automatic:true", "hide-empty:false", "connect", "export"), calls)
        }
    }

    @Test fun themeIsOnTheMainListAndGeneralRowsSaveTheirChoice() {
        val calls = mutableListOf<String>()
        val saved = mutableListOf<GeneralPreferences>()
        var general by mutableStateOf(GeneralPreferences())
        val actions =
            SettingsActions(
                onAutomatic = {},
                onWifi = {},
                onCurrency = {},
                onAppearance = { calls += "appearance:${it.key}" },
                onAssetPreference = {},
                onDialog = {},
                onExportCsv = {},
                onConnect = {},
                onLockNow = {},
                onRemoveLock = {},
                onSetup = {},
                onGeneral = {
                    saved += it
                    general = it
                },
                onBiometric = { calls += "biometric:$it" },
                onCoingeckoKey = { calls += "coingecko:$it" },
                onLockDelay = { calls += "lock-delay:$it" },
            )
        runDesktopComposeUiTest(width = 390, height = 1600) {
            setContent {
                ValrootTheme(AppearanceTheme.DARK) {
                    Column {
                        ProductSettings(
                            null,
                            RefreshPreferences(),
                            false,
                            AppearanceTheme.DARK,
                            AssetListPreference(),
                            true,
                            {},
                            actions,
                            general = general,
                            device = SettingsDevice("Pixel", BiometricUnlock.OFF),
                        )
                    }
                }
            }
            onNodeWithTag("appearance-light").performClick()
            onNodeWithText("View Options").assertDoesNotExist()
            onNodeWithTag("settings-general").performClick()
            onNodeWithText("Language").assertDoesNotExist()
            onNodeWithTag("settings-secondary-currency").performClick()
            // Other currencies are planned: shown, but not selectable while prices are in US dollars only.
            onNodeWithTag("currency-EUR").assertIsNotEnabled()
            onNodeWithText("Euro (EUR) · planned").assertExists()
            onNodeWithTag("currency-USD").performClick()
            onNodeWithText("US dollar (USD)").assertExists()
            onNodeWithTag("settings-back").performClick()
            onNodeWithTag("settings-navigation").performClick()
            onNodeWithTag("settings-landing").performClick()
            onNodeWithTag("settings-landing-portfolio").performClick()
            onNodeWithTag("settings-back").performClick()
            onNodeWithTag("settings-portfolio").performClick()
            onNodeWithTag("settings-show-chart").performClick()
            onNodeWithTag("settings-zero-basis").performClick()
            onNodeWithText("FIFO").assertExists()
            onNodeWithTag("settings-cost-basis").performClick()
            onNodeWithTag("settings-cost-basis-average").performClick()
            onNodeWithText("Average cost").assertExists()
            onNodeWithTag("settings-back").performClick()
            onNodeWithTag("settings-data").performClick()
            onNodeWithText("Pixel").assertExists()
            onNodeWithTag("settings-device-name").performClick()
            onNodeWithTag("settings-device-name-field").performTextReplacement("Work phone")
            onNodeWithTag("settings-device-name-save").performClick()
            onNodeWithText("Work phone").assertExists()
            onNodeWithTag("settings-back").performClick()
            onNodeWithTag("settings-security").performClick()
            onNodeWithTag("settings-biometric").performClick()
            onNodeWithText("After 5 minutes").assertExists()
            onNodeWithTag("settings-lock-delay").performClick()
            onNodeWithTag("settings-lock-delay-900000").performClick()
            onNodeWithTag("settings-back").performClick()
            onNodeWithTag("settings-keys").performClick()
            onNodeWithText("EXCHANGE ACCOUNTS").assertExists()
            onNodeWithText("MARKET DATA").assertExists()
            onNodeWithText("EVM NETWORKS").assertExists()
            onNodeWithText("SOLANA").assertExists()
            onNodeWithText("Not set · public request limit").assertExists()
            onNodeWithTag("settings-coingecko-key").performClick()
            onNodeWithTag("settings-coingecko-key-field").performTextReplacement("bad key")
            onNodeWithTag("settings-coingecko-key-save").assertIsNotEnabled()
            onNodeWithTag("settings-coingecko-key-field").performTextReplacement("CG-abcdefghijklmnop")
            onNodeWithTag("settings-coingecko-key-save").performClick()
            onNodeWithTag("settings-back").performClick()
            onNodeWithTag("settings-support").performClick()
            onNodeWithTag("settings-help").performClick()
            onNodeWithTag("help-markets").assertExists()
            onNodeWithTag("help-wallets").assertExists()
            onNodeWithTag("help-backups").assertExists()
            assertEquals(listOf("appearance:light", "biometric:true", "lock-delay:900000", "coingecko:CG-abcdefghijklmnop"), calls)
            assertEquals(
                GeneralPreferences(
                    LandingPage.PORTFOLIO,
                    AssetId("USD"),
                    false,
                    true,
                    "Work phone",
                    costBasisMethod = CostBasisMethod.AVERAGE,
                ),
                saved.last(),
            )
        }
    }

    @Test fun disablingAppLockRequiresASeparateDeliberateAction() {
        val state = mutableStateOf("security")
        var removed = 0
        val actions =
            SettingsActions(
                onAutomatic = {},
                onWifi = {},
                onCurrency = {},
                onAppearance = {},
                onAssetPreference = {},
                onDialog = {},
                onExportCsv = {},
                onConnect = {},
                onLockNow = {},
                onRemoveLock = { removed++ },
                onSetup = {},
            )
        runDesktopComposeUiTest(width = 390, height = 900) {
            setContent {
                ValrootTheme(AppearanceTheme.DARK) {
                    Column {
                        ProductSettings(
                            null,
                            RefreshPreferences(),
                            false,
                            AppearanceTheme.DARK,
                            AssetListPreference(),
                            true,
                            {},
                            actions,
                            sectionState = state,
                        )
                    }
                }
            }
            onNodeWithTag("settings-lock").performClick()
            assertEquals(0, removed)
            onNodeWithText("Cancel").performClick()
            assertEquals(0, removed)
            onNodeWithTag("settings-lock").performClick()
            onNodeWithTag("settings-remove-lock-confirm").performClick()
            assertEquals(1, removed)
        }
    }

    @Test fun queuedPriceRefreshAndLastFailureAreVisibleWithoutStartingARefresh() {
        val state = mutableStateOf("general")
        val actions =
            SettingsActions(
                onAutomatic = { error("Opening status must not enable refresh") },
                onWifi = {},
                onCurrency = {},
                onAppearance = {},
                onAssetPreference = {},
                onDialog = { error("Opening status must not show a modal") },
                onExportCsv = {},
                onConnect = {},
                onLockNow = {},
                onRemoveLock = {},
                onSetup = {},
                onLoadPriceStatus = { "Some price requests failed. Saved prices retained." },
            )
        runDesktopComposeUiTest(width = 390, height = 900) {
            setContent {
                ValrootTheme(AppearanceTheme.DARK) {
                    Column {
                        ProductSettings(
                            null,
                            RefreshPreferences(),
                            false,
                            AppearanceTheme.DARK,
                            AssetListPreference(),
                            false,
                            {},
                            actions,
                            device = SettingsDevice(priceRefreshPhase = PriceRefreshPhase.QUEUED),
                            sectionState = state,
                        )
                    }
                }
            }
            onNodeWithTag("settings-price-status").performClick()
            onNodeWithText("Update queued. Saved prices stay available.").assertExists()
            onNodeWithText("Some price requests failed. Saved prices retained.").assertExists()
        }
    }

    @Test fun shellTitleMapsOpenSettingsSections() {
        assertEquals("Provider access", settingsSectionTitle("keys"))
        assertEquals("CSV Import History", settingsSectionTitle("csv"))
        assertEquals(null, settingsSectionTitle(""))
        assertEquals(null, settingsSectionTitle("unknown"))
    }
}
