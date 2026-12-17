package io.valroot.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onAllNodesWithTag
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
    fun failedSyncKeepsConflictChoicesVisibleAndEditableForRetry() {
        TestHost().use { platform ->
            val submitted = mutableListOf<Map<String, Boolean>>()
            val conflict =
                DeviceSyncConflict(
                    "fixture",
                    "Transaction correction",
                    listOf("Amount" to "1 BTC"),
                    listOf("Amount" to "2 BTC"),
                )
            val retryError = "Device sync could not finish. Check the connection and try again."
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
                        submitted += resolutions
                        onResult(
                            when (submitted.size) {
                                1 -> DeviceSyncResult("Review transaction", listOf(conflict))
                                2 -> DeviceSyncResult(retryError)
                                else -> DeviceSyncResult("Device sync complete. Reconciled this device with the server.")
                            },
                        )
                    }
                }
            runDesktopComposeUiTest(width = 360, height = 720) {
                setContent { DeviceSyncDialog(host, {}, {}) }
                onNodeWithTag("device-sync-url").performTextInput("https://sync.example/portfolio.valroot")
                onNodeWithTag("device-sync-encryption-password").performScrollTo().performTextInput("fixture passphrase")
                onNodeWithTag("device-sync-submit").performClick()
                onNodeWithTag("sync-use-server").performScrollTo().performClick()
                onNodeWithTag("device-sync-submit").performClick()

                onNodeWithText(retryError).performScrollTo().assertExists()
                onNodeWithText("Apply choices").assertExists()
                onNodeWithTag("sync-use-server").performScrollTo().assertIsSelected()
                onNodeWithTag("sync-use-local").performScrollTo().performClick()
                onNodeWithTag("device-sync-submit").performClick()
                runOnIdle { assertEquals(listOf(emptyMap(), mapOf("fixture" to true), mapOf("fixture" to false)), submitted) }
            }
        }
    }

    @Test
    fun lockingRemovesProductDialogsAndRestoresNavigation() {
        BundledSqliteDatabase(":memory:").use { db ->
            ModelWorkspaceRestorationTest.RestorationHost().use { platform ->
                val app = PortfolioApplication(db) { 1_800_000_000_000L }
                app.settings.updateOnboarding(OnboardingAction.Skip)
                var syncs = 0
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
                            syncs++
                        }
                    }
                runDesktopComposeUiTest(width = 600, height = 900) {
                    val locked = androidx.compose.runtime.mutableStateOf(false)
                    setContent { ValrootApp(app, host, locked.value) }
                    openSettings()
                    openSettingsRow("settings-data")
                    openSettingsRow("settings-device-sync")
                    onNodeWithTag("device-sync-url").performTextInput("https://sync.example/portfolio.valroot")
                    onNodeWithTag("device-sync-encryption-password").performTextInput("long test passphrase")
                    runOnIdle { locked.value = true }
                    onNodeWithTag("lock-forgot").assertExists()
                    onNodeWithTag("device-sync-submit").assertDoesNotExist()
                    onNodeWithTag("device-sync-encryption-password").assertDoesNotExist()
                    runOnIdle {
                        assertEquals(0, syncs)
                        locked.value = false
                    }
                    onNodeWithTag("lock-forgot").assertDoesNotExist()
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("device-sync-submit").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithTag("device-sync-submit").assertIsNotEnabled()
                }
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
