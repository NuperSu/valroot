package io.valroot.ui

import androidx.compose.material3.Text
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import io.valroot.core.model.AssetId
import io.valroot.core.model.ExactInteger
import io.valroot.core.model.Rational
import kotlin.test.Test
import kotlin.test.assertEquals

class AccountingPresentationTest {
    @OptIn(ExperimentalTestApi::class)
    @Test
    fun technicalEvidenceIsCollapsedUntilRequested() {
        runDesktopComposeUiTest {
            setContent {
                ValrootTheme(AppearanceTheme.LIGHT) {
                    AccountingEvidence { Text("Exact basis 1/3 · lot internal-id") }
                }
            }
            onNodeWithText("Exact basis 1/3 · lot internal-id").assertDoesNotExist()
            onNodeWithText("Technical evidence").performClick()
            onNodeWithText("Exact basis 1/3 · lot internal-id").assertIsDisplayed()
            onNodeWithText("Hide technical evidence").performClick()
            onNodeWithText("Exact basis 1/3 · lot internal-id").assertDoesNotExist()
        }
    }

    @Test
    fun wholeCoinsAndCurrencyLeadWithReadableAmounts() {
        assertEquals("1.25 BTC", accountingQuantity(AssetId("bitcoin:btc"), ExactInteger.parse("125000000"), 8, "BTC", false))
        assertEquals("$12,000.00", accountingMoney(Rational.of("12000"), AssetId("USD"), false))
        assertEquals("unknown", accountingMoney(null, AssetId("USD"), false))
    }

    @Test
    fun editableValuesPreserveExactPrecision() {
        assertEquals("81250", Rational.of("81250").accountingExactInput())
        assertEquals("0.125", Rational(ExactInteger.parse("1"), ExactInteger.parse("8")).accountingExactInput())
        assertEquals("1/3", Rational(ExactInteger.parse("1"), ExactInteger.parse("3")).accountingExactInput())
        assertEquals("-1.25", Rational(ExactInteger.parse("-5"), ExactInteger.parse("4")).accountingExactInput())
    }

    @Test
    fun privacyHidesQuantitiesAndKnownMoneyWithoutHidingUnknowns() {
        assertEquals("$HIDDEN_AMOUNT BTC", accountingQuantity(AssetId("bitcoin:btc"), ExactInteger.parse("125000000"), 8, "BTC", true))
        assertEquals(HIDDEN_AMOUNT, accountingMoney(Rational.of("12000"), AssetId("USD"), true))
        assertEquals("unknown", accountingMoney(null, AssetId("USD"), true))
        assertEquals("Quantity unknown TOKEN", accountingQuantity(AssetId("token"), ExactInteger.parse("125"), null, "TOKEN", false))
    }
}
