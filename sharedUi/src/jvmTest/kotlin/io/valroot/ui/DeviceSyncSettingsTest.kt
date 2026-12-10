package io.valroot.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.backup.DeviceSyncConflict
import io.valroot.core.onboarding.OnboardingAction
import io.valroot.core.storage.BundledSqliteDatabase
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class DeviceSyncSettingsTest {
    @Test
    fun conflictShowsBothVersionsAndAnExplicitRemovalChoice() {
        TestHost().use { platform ->
            var submitted: Map<String, Boolean>? = null
            val host =
                object : PlatformActions by platform {
                    override fun syncDevices(
                        url: String,
                        username: String,
                        webDavPassword: String,
                        encryptionPassword: String,
                        resolutions: Map<String, Boolean>,
                        onResult: (DeviceSyncResult) -> Unit,
                    ) {
                        submitted = resolutions
                        onResult(
                            DeviceSyncResult(
                                "Review transaction",
                                listOf(
                                    DeviceSyncConflict(
                                        "fixture",
                                        "Transaction correction",
                                        listOf("Amount" to "1 BTC"),
                                        listOf(
                                            "Record" to "Removed",
                                        ),
                                    ),
                                ),
                            ),
                        )
                    }
                }
            runDesktopComposeUiTest(width = 360, height = 720) {
                setContent { DeviceSyncDialog(host, {}, {}) }
                onNodeWithTag("device-sync-url").performTextInput("https://sync.example/portfolio.valroot")
                onNodeWithTag("device-sync-encryption-password").performScrollTo().performTextInput("fixture passphrase")
                onNodeWithTag("device-sync-submit").performClick().assertIsNotEnabled()
                onNodeWithText("Amount · 1 BTC").performScrollTo().assertExists()
                onNodeWithText("Record · Removed").performScrollTo().assertExists()
                onNodeWithTag("sync-use-server").performScrollTo().performClick()
                onNodeWithTag("device-sync-submit").performClick()
                runOnIdle { assertEquals(mapOf("fixture" to true), submitted) }
            }
        }
    }

    @Test
    fun settingsStartsAnExplicitSyncAndKeepsErrorsVisible() {
        BundledSqliteDatabase(":memory:").use { db ->
            ModelWorkspaceRestorationTest.RestorationHost().use { platform ->
                val app = PortfolioApplication(db) { 1_800_000_000_000L }
                app.settings.updateOnboarding(OnboardingAction.Skip)
                val host =
                    object : PlatformActions by platform {
                        override val deviceSyncSupported = true

                        override fun syncDevices(
                            url: String,
                            username: String,
                            webDavPassword: String,
                            encryptionPassword: String,
                            resolutions: Map<String, Boolean>,
                            onResult: (DeviceSyncResult) -> Unit,
                        ) {
                            assertEquals("https://sync.example/portfolio.valroot", url)
                            assertEquals("", username)
                            assertEquals("", webDavPassword)
                            assertEquals("long test passphrase", encryptionPassword)
                            onResult(DeviceSyncResult("WebDAV authentication failed"))
                        }
                    }
                runDesktopComposeUiTest(width = 600, height = 900) {
                    setContent { ValrootApp(app, host) }
                    openSettings()
                    openSettingsRow("settings-data")
                    openSettingsRow("settings-device-sync")
                    onNodeWithTag("device-sync-submit").assertIsNotEnabled()
                    onNodeWithTag("device-sync-url").performTextInput("https://sync.example/portfolio.valroot")
                    onNodeWithTag("device-sync-encryption-password").performTextInput("long test passphrase")
                    onNodeWithTag("device-sync-submit").performClick()
                    onNodeWithText("WebDAV authentication failed").assertExists()
                }
            }
        }
    }
}
