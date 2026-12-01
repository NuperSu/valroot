package io.valroot.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import io.valroot.core.application.ActivityFilter
import io.valroot.core.application.AssetValuation
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.ledger.ActivityKind
import io.valroot.core.ledger.MovementRole
import io.valroot.core.market.AssetMetadata
import io.valroot.core.market.PriceStatus
import io.valroot.core.model.AccountId
import io.valroot.core.model.AssetId
import io.valroot.core.model.AtomicAmount
import io.valroot.core.model.ExactInteger
import io.valroot.core.ownership.Account
import io.valroot.core.ownership.AccountKind
import io.valroot.core.storage.BundledSqliteDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class ManualEntryRestorationTest {
    @Test
    fun recreationPreservesAssetAccountClassificationAndAmountInRecordedActivity() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { 1_800_000_000_000L }
            app.demo.seed()
            val initial = app.snapshot()
            val secondAccount = AccountId("second-wallet")
            app.accounts.saveAccount(
                Account(
                    secondAccount,
                    initial.ownership.owners
                        .first()
                        .id,
                    "Second wallet",
                    AccountKind.WALLET,
                ),
            )
            val usd = AssetId("USD")
            val data =
                app.snapshot().let {
                    it.copy(
                        valuations =
                            it.valuations +
                                AssetValuation(
                                    usd,
                                    AtomicAmount(usd, ExactInteger.ZERO),
                                    AssetMetadata("USD", "US Dollar", 2, 0),
                                    PriceStatus.MISSING,
                                    null,
                                    null,
                                ),
                    )
                }
            val visible = mutableStateOf(true)
            var saved = emptyMap<String, List<Any?>>()
            var registry = SaveableStateRegistry(restoredValues = null, canBeSaved = { true })
            val host = manualHost()
            runDesktopComposeUiTest(width = 600, height = 900) {
                setContent {
                    if (visible.value) {
                        CompositionLocalProvider(LocalSaveableStateRegistry provides registry) {
                            WorkflowDialog("activity", data, app, host, {}, { _, operation -> operation() }, {}, { _, _ -> })
                        }
                    }
                }
                onNodeWithText("Example wallet").performClick()
                onNodeWithText("Second wallet").performClick()
                onNodeWithText("deposit").performClick()
                onNodeWithText("reward").performClick()
                onNodeWithText("Bitcoin").performClick()
                onNodeWithText("US Dollar").performClick()
                onNodeWithText("USD amount").performTextInput("12.34")
                runOnIdle {
                    saved = registry.performSave()
                    visible.value = false
                }
                onNodeWithText("Record locally").assertDoesNotExist()
                runOnIdle {
                    registry = SaveableStateRegistry(saved, canBeSaved = { true })
                    visible.value = true
                }
                onNodeWithText("Second wallet").assertIsDisplayed()
                onNodeWithText("reward").assertIsDisplayed()
                onNodeWithText("US Dollar").assertIsDisplayed()
                onNodeWithText("12.34").assertIsDisplayed()
                onNodeWithText("Record locally").performScrollTo().performClick()
                runOnIdle {
                    val recorded =
                        app
                            .snapshot(ActivityFilter(asset = usd))
                            .activities
                            .single()
                            .activity
                    assertEquals(ActivityKind.REWARD, recorded.kind)
                    assertEquals(secondAccount, recorded.movements.single().accountId)
                    assertEquals(
                        usd,
                        recorded.movements
                            .single()
                            .amount.assetId,
                    )
                    assertEquals(
                        ExactInteger.parse("1234"),
                        recorded.movements
                            .single()
                            .amount.atomicUnits,
                    )
                }
            }
        }
    }

    @Test
    fun manualFormRejectsEmptyAmountsAndInvalidFeesWithoutWritingActivity() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { 1_800_000_000_000L }
            app.demo.seed()
            val data = app.snapshot()
            val initialCount = data.activityTotal
            val host = manualHost()
            runDesktopComposeUiTest(width = 600, height = 900) {
                setContent { WorkflowDialog("activity", data, app, host, {}, { _, operation -> operation() }, {}, { _, _ -> }) }
                onNodeWithText("deposit").performClick()
                onNodeWithText("trade").assertDoesNotExist()
                onNodeWithText("transfer").assertDoesNotExist()
                onNodeWithText("payment").performClick()
                onNodeWithText("BTC amount").performScrollTo().performTextInput("0")
                onNodeWithText("Record locally").performScrollTo().performClick()
                onNodeWithText("Enter a BTC amount above zero with up to 8 decimal places.").performScrollTo().assertIsDisplayed()
                runOnIdle { assertEquals(initialCount, app.snapshot().activityTotal) }
                onNodeWithText("BTC amount").performScrollTo().performTextReplacement("0.1")
                listOf("0", "-0.0001", "not a fee", "0.000000001").forEach { invalidFee ->
                    onNodeWithText("Fee in BTC (optional)").performScrollTo().performTextReplacement(invalidFee)
                    onNodeWithText("Record locally").performScrollTo().performClick()
                    onNodeWithText("Enter a positive fee in BTC or leave the fee empty.").performScrollTo().assertIsDisplayed()
                    runOnIdle { assertEquals(initialCount, app.snapshot().activityTotal) }
                }
            }
        }
    }

    @Test
    fun manualPaymentRecordsExactPrincipalFeeAndPickedTime() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { 1_800_000_000_000L }
            app.demo.seed()
            val data = app.snapshot()
            val host = manualHost()
            var closed = false
            runDesktopComposeUiTest(width = 600, height = 900) {
                setContent {
                    WorkflowDialog(
                        "activity",
                        data,
                        app,
                        host,
                        { closed = true },
                        { _, operation -> operation() },
                        {},
                        { _, _ -> },
                    )
                }
                onNodeWithText("deposit").performClick()
                onNodeWithText("payment").performClick()
                // A payment's amount is entered as a size; the payment takes it out.
                onNodeWithText("BTC amount").performScrollTo().performTextInput("0.125")
                onNodeWithText("Fee in BTC (optional)").performScrollTo().performTextInput("0.00001001")
                val before =
                    kotlin.time.Clock.System
                        .now()
                        .toEpochMilliseconds()
                onNodeWithText("Now").assertIsDisplayed()
                onNodeWithTag("date-time-field").performScrollTo().performClick()
                onNodeWithText("Next").performClick()
                onNodeWithText("Done").performClick()
                onNodeWithText("Now").assertDoesNotExist()
                onNodeWithText("Label (optional)").performScrollTo().performTextInput("Test payment with fee")
                onNodeWithText("Record locally").performScrollTo().performClick()
                runOnIdle {
                    assertEquals(true, closed)
                    val recorded =
                        app
                            .snapshot(ActivityFilter(search = "Test payment with fee"))
                            .activities
                            .single()
                            .activity
                    assertEquals(ActivityKind.PAYMENT, recorded.kind)
                    // The pickers start at the current minute.
                    val after =
                        kotlin.time.Clock.System
                            .now()
                            .toEpochMilliseconds()
                    assertTrue(recorded.occurredAtEpochMillis in before - 60_000..after)
                    assertEquals(0L, recorded.occurredAtEpochMillis % 60_000)
                    assertEquals(2, recorded.movements.size)
                    assertEquals(
                        setOf(
                            data.ownership.accounts
                                .single()
                                .id,
                        ),
                        recorded.movements.map { it.accountId }.toSet(),
                    )
                    assertEquals(setOf(AssetId("bitcoin:btc")), recorded.movements.map { it.amount.assetId }.toSet())
                    val principal = recorded.movements.single { it.role == MovementRole.TRANSFER }
                    val fee = recorded.movements.single { it.role == MovementRole.FEE }
                    assertEquals(ExactInteger.parse("-12500000"), principal.amount.atomicUnits)
                    assertEquals(ExactInteger.parse("-1001"), fee.amount.atomicUnits)
                }
            }
        }
    }

    private fun manualHost(): PlatformActions {
        val revision = MutableStateFlow(0L)
        val sync = MutableStateFlow(SyncStatus())
        val prices = MutableStateFlow(PriceRefreshPhase.IDLE)
        return Proxy.newProxyInstance(
            PlatformActions::class.java.classLoader,
            arrayOf(PlatformActions::class.java),
        ) { proxy, method, arguments ->
            when (method.name) {
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === arguments?.firstOrNull()
                "toString" -> "Manual entry test host"
                "getDispatcher" -> Dispatchers.Unconfined
                "getDataRevision" -> revision
                "getSyncStatus" -> sync
                "getPriceRefreshStatus" -> prices
                "backgroundRefreshEnabled" -> false
                else -> error("Unexpected host call in manual-entry form: ${method.name}")
            }
        } as PlatformActions
    }
}
