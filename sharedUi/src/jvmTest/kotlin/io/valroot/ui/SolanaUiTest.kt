package io.valroot.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

@OptIn(ExperimentalTestApi::class)
class SolanaUiTest {
    @Test
    fun addressValidationAcceptsPublicAddressesAndRejectsSecretsAndHex() {
        assertNull(solanaAddressProblem("So11111111111111111111111111111111111111112"))
        assertNull(solanaAddressProblem(""))
        assertNotNull(solanaAddressProblem("0x1111111111111111111111111111111111111111"))
        assertNotNull(solanaAddressProblem("word ".repeat(12)))
        assertNotNull(solanaAddressProblem("0".repeat(44)))
    }

    @Test
    fun walletChooserOpensSolana() {
        var selected = false
        runDesktopComposeUiTest(width = 800, height = 1000) {
            setContent { WalletKindDialog({}, {}, {}, onSolana = { selected = true }) }
            onNodeWithTag("connect-kind-solana").assertIsDisplayed().performClick()
            runOnIdle { assertEquals(true, selected) }
        }
    }

    @Test
    fun heliusEditorSavesAndRemovesThroughMaskedProviderEditor() {
        var saved: String? = "existing"
        runDesktopComposeUiTest(width = 800, height = 1000) {
            setContent {
                ProviderKeyEditor(
                    name = "Helius",
                    tag = "helius",
                    hasKey = true,
                    help = HELIUS_KEY_HELP,
                    valid = { it.isNotBlank() },
                    save = {
                        saved = it
                        null
                    },
                    close = {},
                )
            }
            onNodeWithTag("helius-key-field").performTextInput("test-helius-key-123456789")
            onNodeWithTag("helius-key-save").performClick()
            waitUntil { saved == "test-helius-key-123456789" }
            onNodeWithTag("helius-key-remove").performClick()
            waitUntil { saved == null }
        }
    }
}
