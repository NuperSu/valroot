package io.valroot.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import io.valroot.core.application.AssetValuation
import io.valroot.core.application.TimeMachineSnapshot
import io.valroot.core.bitcoin.BITCOIN_ASSET
import io.valroot.core.market.AssetMetadata
import io.valroot.core.market.PriceObservation
import io.valroot.core.market.PriceStatus
import io.valroot.core.model.AssetId
import io.valroot.core.model.AtomicAmount
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.ExactInteger
import io.valroot.core.model.Price
import io.valroot.core.model.ProviderId
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class)
class HistoricalQuotePrivacyTest {
    @Test
    fun hideAmountsMasksPrivateHistoricalPricesButNotPublicMarketQuotes() {
        val usd = AssetId("USD")
        val btc = BITCOIN_ASSET
        val mark = ExactDecimal.parse("98765.43")
        val position = ExactDecimal.parse("23456.78")
        val markLabel = historicalMoney(mark, usd)
        var hidden by mutableStateOf(true)
        var publicQuote by mutableStateOf(false)

        fun snapshot(isPublic: Boolean): TimeMachineSnapshot {
            val metadata = AssetMetadata("BTC", "Bitcoin", 8, 0)
            val observation =
                PriceObservation("quote", Price(btc, usd, mark), if (isPublic) ProviderId("market") else null, 0, 0, !isPublic)
            val holding =
                AssetValuation(btc, AtomicAmount(btc, ExactInteger.parse("1")), metadata, PriceStatus.FRESH, position, observation)
            return TimeMachineSnapshot(
                0,
                usd,
                emptyList(),
                listOf(holding),
                emptyMap(),
                mapOf(btc to metadata),
                emptyList(),
                0,
                0,
                false,
                false,
            )
        }

        runDesktopComposeUiTest(width = 480, height = 450) {
            setContent {
                Column { HistoricalHoldings(snapshot(publicQuote), null, btc, hidden) {} }
            }
            onNodeWithText("Unit price: $HIDDEN_AMOUNT", substring = true).assertIsDisplayed()
            onNodeWithText(markLabel, substring = true).assertDoesNotExist()
            onNodeWithText(historicalMoney(position, usd), substring = true).assertDoesNotExist()

            runOnIdle { publicQuote = true }
            onNodeWithText("Unit price: $markLabel", substring = true).assertIsDisplayed()
            onNodeWithText(historicalMoney(position, usd), substring = true).assertDoesNotExist()

            runOnIdle {
                publicQuote = false
                hidden = false
            }
            onNodeWithText("Unit price: $markLabel", substring = true).assertIsDisplayed()
            onNodeWithText(historicalMoney(position, usd), substring = true).assertIsDisplayed()
        }
    }
}
