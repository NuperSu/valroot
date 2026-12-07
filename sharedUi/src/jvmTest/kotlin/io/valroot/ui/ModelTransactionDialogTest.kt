package io.valroot.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import io.valroot.ui.model.ModelAssetOption
import io.valroot.ui.model.ModelDraftField
import io.valroot.ui.model.ModelTransactionDialog
import io.valroot.ui.model.ModelTransactionDialogActions
import io.valroot.ui.model.ModelTransactionDialogState
import io.valroot.ui.model.ModelTransactionType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class ModelTransactionDialogTest {
    @Test
    fun escapeClosesDialogFromFocusedField() {
        var closed = 0
        val state =
            ModelTransactionDialogState(
                manual = true,
                assets = listOf(ModelAssetOption("btc", "BTC", "Bitcoin")),
                selectedAsset = "btc",
                type = ModelTransactionType.BUY,
                exchange = "Venue",
                pair = "BTC/USD",
                dateMillis = 0L,
                price = "",
                amount = "",
                fee = "",
                notes = "",
            )
        runDesktopComposeUiTest(width = 600, height = 900) {
            setContent {
                ModelTransactionDialog(
                    state,
                    ModelTransactionDialogActions(
                        onClose = { closed++ },
                        onWallet = {},
                        onManual = {},
                        onImport = {},
                        onAsset = {},
                        onType = {},
                        onField = { _, _ -> },
                        onSave = {},
                    ),
                )
            }
            onNodeWithText("Price per coin").performScrollTo().performClick().performKeyInput {
                keyDown(Key.Escape)
                keyUp(Key.Escape)
            }
            runOnIdle { assertEquals(1, closed) }
        }
    }

    @Test
    fun theCoinPickerFiltersKnownCoinsAndOffersSearchResults() {
        val picked = mutableListOf<String>()
        val queries = mutableListOf<String>()
        runDesktopComposeUiTest(width = 600, height = 900) {
            setContent {
                ModelTransactionDialog(
                    ModelTransactionDialogState(
                        manual = true,
                        assets = listOf(ModelAssetOption("btc", "BTC", "Bitcoin"), ModelAssetOption("eth", "ETH", "Ethereum")),
                        selectedAsset = "btc",
                        type = ModelTransactionType.BUY,
                        exchange = "Venue",
                        pair = "BTC/USD",
                        dateMillis = 0L,
                        price = "",
                        amount = "",
                        fee = "",
                        notes = "",
                    ),
                    ModelTransactionDialogActions(
                        onClose = {},
                        onWallet = {},
                        onManual = {},
                        onImport = {},
                        onAsset = { picked += it },
                        onType = {},
                        onField = { _, _ -> },
                        onSave = {},
                        searchAssets = { query ->
                            queries += query
                            listOf(ModelAssetOption("coingecko:jito-staked-sol", "JITOSOL", "Jito Staked SOL"))
                        },
                    ),
                )
            }
            onNodeWithText("Asset: BTC", substring = true).performClick()
            onNodeWithTag("asset-search").performTextInput("jito")
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithTag("asset-option-coingecko:jito-staked-sol").fetchSemanticsNodes().isNotEmpty()
            }
            // Known coins that do not match the text are filtered out.
            assertTrue(onAllNodesWithTag("asset-option-eth").fetchSemanticsNodes().isEmpty())
            onNodeWithTag("asset-option-coingecko:jito-staked-sol").performClick()
            runOnIdle {
                assertEquals(listOf("coingecko:jito-staked-sol"), picked)
                assertEquals(listOf("jito"), queries)
            }
        }
    }

    @Test
    fun tabLeavesTheNotesFieldInsteadOfTypingATab() {
        val typed = mutableListOf<String>()
        var notes by mutableStateOf("")
        runDesktopComposeUiTest(width = 600, height = 900) {
            setContent {
                ModelTransactionDialog(
                    ModelTransactionDialogState(
                        manual = true,
                        assets = listOf(ModelAssetOption("btc", "BTC", "Bitcoin")),
                        selectedAsset = "btc",
                        type = ModelTransactionType.BUY,
                        exchange = "Venue",
                        pair = "BTC/USD",
                        dateMillis = 0L,
                        price = "",
                        amount = "",
                        fee = "",
                        notes = notes,
                    ),
                    ModelTransactionDialogActions(
                        onClose = {},
                        onWallet = {},
                        onManual = {},
                        onImport = {},
                        onAsset = {},
                        onType = {},
                        onField = { field, value ->
                            if (field == ModelDraftField.NOTES) {
                                typed += value
                                notes = value
                            }
                        },
                        onSave = {},
                    ),
                )
            }
            onNodeWithText("New BTC buy").assertIsDisplayed()
            onNodeWithText("Notes").assertDoesNotExist()
            onNodeWithTag("transaction-details").performScrollTo().performClick()
            onNodeWithText("Notes").performScrollTo().performClick().performKeyInput {
                keyDown(Key.Tab)
                keyUp(Key.Tab)
            }
            runOnIdle {
                assertTrue(typed.none { '\t' in it }, typed.toString())
                assertEquals("", notes)
            }
            onNodeWithText("Notes").assertIsNotFocused()
        }
    }

    @Test
    fun methodAndDraftControlsSendTypedActionsAndRespectAvailability() {
        var state by mutableStateOf(
            ModelTransactionDialogState(
                manual = false,
                assets = listOf(ModelAssetOption("btc", "BTC", "Bitcoin"), ModelAssetOption("eth", "ETH", "Ether")),
                selectedAsset = "btc",
                type = ModelTransactionType.BUY,
                exchange = "Venue",
                pair = "BTC/USD",
                dateMillis = 0L,
                price = "",
                amount = "",
                fee = "",
                notes = "",
                canImport = true,
                canSave = false,
            ),
        )
        val events = mutableListOf<String>()
        runDesktopComposeUiTest(width = 600, height = 900) {
            setContent {
                ModelTransactionDialog(
                    state,
                    ModelTransactionDialogActions(
                        onClose = { events += "close" },
                        onWallet = { events += "wallet" },
                        onManual = { state = state.copy(manual = true) },
                        onImport = { events += "import" },
                        onExchangeImport = { events += "exchange-export" },
                        onAsset = {
                            events += "asset:$it"
                            state = state.copy(selectedAsset = it)
                        },
                        onType = {
                            events += "type:$it"
                            state = state.copy(type = it)
                        },
                        onField = { field, value ->
                            events += "field:$field:$value"
                            if (field == ModelDraftField.AMOUNT) state = state.copy(amount = value)
                        },
                        onSave = { events += "save" },
                    ),
                )
            }
            onNodeWithTag("choose-exchange-import").assertIsEnabled().performClick()
            onNodeWithTag("choose-csv").assertIsEnabled().performClick()
            onNodeWithTag("choose-exchange").assertIsNotEnabled()
            onNodeWithTag("choose-manual").performClick()
            onNodeWithText("Asset: BTC", substring = true).performClick()
            onNodeWithText("ETH").performClick()
            onNodeWithText("Sell").performClick()
            onNodeWithText("Amount (Sell)").performScrollTo().performTextInput("1.25")
            onNodeWithTag("preview-save-transaction").assertIsNotEnabled()
            runOnIdle { state = state.copy(canSave = true) }
            onNodeWithTag("preview-save-transaction").performClick()
            onNodeWithContentDescription("Close").performClick()
            runOnIdle {
                assertEquals(listOf("exchange-export", "import", "asset:eth", "type:SELL", "field:AMOUNT:1.25", "save", "close"), events)
            }
        }
    }
}
