package io.valroot.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import io.valroot.core.application.AssetListPreference
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class SettingsSearchTest {
    @Test fun matchesSettingNamesAndAliasesWithoutSearchingUserData() {
        assertEquals(listOf("keys"), searchSettings("  API   KEYS ").map { it.route })
        assertEquals(listOf("portfolio"), searchSettings("FIFO basis").map { it.route })
        assertEquals(listOf("data"), searchSettings("encrypted backup").map { it.route })
        assertEquals(listOf("data"), searchSettings("Import exchange exports").map { it.route })
        assertEquals(listOf("notifications"), searchSettings("daily portfolio update").map { it.route })
        assertEquals(emptyList(), searchSettings("rpc bitcoin server"))
        assertEquals(listOf("connections"), searchSettings("wi-fi refresh").map { it.route })
        assertEquals(emptyList(), searchSettings("  "))
        assertEquals(emptyList(), searchSettings(".!?"))
        assertEquals(emptyList(), searchSettings("zztopunknown"))
    }

    @Test fun opensExistingSectionWithoutRunningTheSettingAndClearsSearchWhenClosed() {
        val actions =
            SettingsActions(
                onAutomatic = {},
                onWifi = {},
                onCurrency = {},
                onAppearance = {},
                onAssetPreference = {},
                onDialog = { error("Search must not start the $it action") },
                onExportCsv = {},
                onConnect = {},
                onLockNow = {},
                onRemoveLock = {},
                onSetup = {},
            )
        runDesktopComposeUiTest(width = 390, height = 800) {
            setContent {
                ValrootTheme(AppearanceTheme.DARK) {
                    Column {
                        ProductSettings(null, RefreshPreferences(), false, AppearanceTheme.DARK, AssetListPreference(), false, {}, actions)
                    }
                }
            }
            onNodeWithTag("settings-search").performClick()
            onNodeWithTag("settings-search-query").performTextReplacement("xyzxyz")
            onNodeWithText("No matching sections. Try a shorter search.").assertExists()

            onNodeWithTag("settings-search-query").performTextReplacement("Theme")
            onNodeWithText("Theme is at the top of Settings, outside the sections.").assertExists()

            onNodeWithTag("settings-search-query").performTextReplacement("Import exchange exports")
            onNodeWithTag("settings-match-data").performClick()
            onNodeWithTag("settings-search-query").assertDoesNotExist()
            onNodeWithTag("settings-exchange-import").assertExists()

            onNodeWithTag("settings-back").performClick()
            onNodeWithTag("settings-search").performClick()
            onNodeWithTag("settings-match-data").assertDoesNotExist()
            onNodeWithTag("settings-search-close").performClick()
            onNodeWithTag("settings-search-query").assertDoesNotExist()
            onNodeWithTag("settings-data").assertExists()
        }
    }
}
