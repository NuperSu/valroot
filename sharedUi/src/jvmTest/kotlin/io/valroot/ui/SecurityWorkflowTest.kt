package io.valroot.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class SecurityWorkflowTest {
    @Test
    fun restoreSelectsFileBeforeCredentialsAndAllowsRetry() {
        TestHost().use { base ->
            val selected = MutableStateFlow<BackupSelection?>(null)
            var selectionCount = 0
            var restores = 0
            val host =
                object : PlatformActions by base {
                    override val openedBackup = selected

                    override fun selectRestoreBackup(onResult: (String?) -> Unit) {
                        selected.value = BackupSelection("My exact backup.valroot", ++selectionCount)
                        onResult(null)
                    }

                    override fun forgetOpenedBackup() {
                        selected.value = null
                    }

                    override fun restoreBackup(
                        selection: BackupSelection,
                        password: String,
                        onResult: (String) -> Unit,
                    ) {
                        restores++
                        onResult("Could not restore backup")
                    }
                }
            val password = mutableStateOf("")
            val confirmation = mutableStateOf("")
            runDesktopComposeUiTest(width = 600, height = 800) {
                val error = mutableStateOf<String?>(null)
                setContent {
                    Column {
                        SecurityWorkflow("restore", host, password, confirmation, error, {}, {})
                    }
                }
                onNodeWithText("Password (at least 8 characters)").assertDoesNotExist()
                onNodeWithText("Choose backup file").performClick()
                onNodeWithText("Selected file · My exact backup.valroot").assertExists()
                onNodeWithText("Restore selected backup").assertIsNotEnabled()
                onNodeWithText("Password (at least 8 characters)").performTextInput("password")
                onNodeWithText("Replace the current local portfolio with My exact backup.valroot after validation").performClick()
                onNodeWithText("Restore selected backup").assertIsEnabled().performClick()
                runOnIdle { assertEquals(1, restores) }
                onNodeWithText("Restore selected backup").performClick()
                runOnIdle { assertEquals(2, restores) }
                onNodeWithText("Choose another file").performClick()
                onNodeWithText("Restore selected backup").assertIsNotEnabled()
                onNodeWithText("Clear selection").performClick()
                onNodeWithText("Password (at least 8 characters)").assertDoesNotExist()
            }
        }
    }

    @Test
    fun saveRequiresLongMatchingPasswords() {
        TestHost().use { host ->
            val password = mutableStateOf("")
            val confirmation = mutableStateOf("")
            runDesktopComposeUiTest(width = 600, height = 800) {
                setContent {
                    Column {
                        SecurityWorkflow("backup", host, password, confirmation, mutableStateOf(null), {}, {})
                    }
                }
                onNodeWithText("Save encrypted backup").assertIsNotEnabled()
                onNodeWithText("Password (at least 8 characters)").performTextInput("password")
                onNodeWithText("Confirm password").performTextInput("different")
                onNodeWithText("Save encrypted backup").assertIsNotEnabled()
                runOnIdle { confirmation.value = "password" }
                onNodeWithText("Save encrypted backup").assertIsEnabled()
            }
        }
    }
}
