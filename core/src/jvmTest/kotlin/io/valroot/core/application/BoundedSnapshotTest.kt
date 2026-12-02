package io.valroot.core.application

import io.valroot.core.bitcoin.BITCOIN_ASSET
import io.valroot.core.holdings.BalanceKey
import io.valroot.core.ledger.Activity
import io.valroot.core.ledger.ActivityKind
import io.valroot.core.ledger.ActivityStatus
import io.valroot.core.ledger.Movement
import io.valroot.core.ledger.MovementRole
import io.valroot.core.model.AccountId
import io.valroot.core.model.ActivityId
import io.valroot.core.model.AtomicAmount
import io.valroot.core.model.EventId
import io.valroot.core.model.ExactInteger
import io.valroot.core.reconcile.ActivityOverlay
import io.valroot.core.reconcile.LinkState
import io.valroot.core.storage.BundledSqliteDatabase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BoundedSnapshotTest {
    @Test
    fun boundedPageKeepsTotalsAndAcceptedOverlayCorrections() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { 1_800_000_000_000L }
            app.demo.seed()
            app.transactions.saveOverlay(
                ActivityOverlay(
                    ActivityId("demo-deposit"),
                    label = "Corrected 🪙 deposit",
                    amounts = mapOf(EventId("demo-movement") to AtomicAmount(BITCOIN_ASSET, ExactInteger.parse("100000000"))),
                ),
            )

            val complete = app.snapshot(ActivityFilter(limit = 500))
            val bounded = app.snapshot(ActivityFilter(limit = 1))
            assertEquals(complete.activityTotal, bounded.activityTotal)
            assertEquals(complete.pendingCount, bounded.pendingCount)
            assertEquals(complete.duplicateConflicts, bounded.duplicateConflicts)
            assertEquals(1, bounded.activities.size)
            assertEquals(
                "demo-pending",
                bounded.activities
                    .single()
                    .activity.id.value,
            )
            val corrected = app.snapshot(ActivityFilter(search = "🪙", limit = 1))
            assertEquals(1, corrected.activityTotal)
            assertEquals("Corrected 🪙 deposit", corrected.activities.single().label)
            assertEquals(
                "100000000",
                corrected.activities
                    .single()
                    .activity.movements
                    .single()
                    .amount.atomicUnits
                    .toString(),
            )
        }
    }

    @Test
    fun tiedActivityIdsUseUtf16OrderingAndUnicodeSearch() {
        val at = 1_800_000_000_000L
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { at }
            app.demo.seed()

            fun add(
                id: String,
                label: String,
            ) {
                app.transactions.saveManualActivity(
                    Activity(
                        ActivityId(id),
                        at - 2 * 86_400_000L,
                        label,
                        ActivityKind.DEPOSIT,
                        ActivityStatus.CONFIRMED,
                        listOf(
                            Movement(
                                EventId("$id-move"),
                                AccountId("demo-wallet"),
                                AtomicAmount(BITCOIN_ASSET, ExactInteger.parse("1")),
                                MovementRole.TRANSFER,
                            ),
                        ),
                        emptySet(),
                        null,
                        true,
                    ),
                )
                app.transactions.saveOverlay(ActivityOverlay(ActivityId(id), label = label))
            }
            // A supplementary character sorts before U+E000 by UTF-16 code units, but after it by Unicode code point.
            add("\uD800\uDC00", "Rocket 🧭")
            add("\uE000", "Private use")

            val full = app.snapshot(ActivityFilter(limit = 500))
            val tied = full.activities.filter { it.activity.occurredAtEpochMillis == at - 2 * 86_400_000L }
            assertEquals(listOf("\uD800\uDC00", "\uE000"), tied.map { it.activity.id.value })
            val page = app.snapshot(ActivityFilter(limit = 1, offset = full.activities.indexOf(tied.first())))
            assertEquals(
                tied.first().activity.id,
                page.activities
                    .single()
                    .activity.id,
            )
            val searched = app.snapshot(ActivityFilter(search = "🧭", limit = 1))
            assertEquals(1, searched.activityTotal)
            assertTrue(
                searched.activities
                    .single()
                    .label
                    .orEmpty()
                    .contains("🧭"),
            )
        }
    }

    @Test
    fun reconciliationRunsOutsideTheSelectedPageAndConflictsStayVisible() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { 1_800_000_000_000L }
            app.demo.seed()
            val before = app.snapshot()
            val canonical = before.activities.single { it.activity.id.value == "demo-deposit" }.activity
            val copy =
                canonical.copy(
                    id = ActivityId("copy"),
                    movements = canonical.movements.map { it.copy(id = EventId("copy-movement")) },
                )
            app.transactions.saveManualActivity(copy)
            app.transactions.setDuplicateDecision(copy.id, canonical.id, canonical.id, LinkState.ACCEPTED)
            val other =
                before.activities
                    .single { it.activity.id.value == "demo-payment" }
                    .activity.id
            app.transactions.setDuplicateDecision(other, canonical.id, canonical.id, LinkState.ACCEPTED)

            val filtered = app.snapshot(ActivityFilter(search = "copy", limit = 1))
            assertEquals(0, filtered.activityTotal)
            assertEquals(before.balances, filtered.balances)
            assertEquals(1, filtered.duplicateConflicts.size)
            assertEquals(before.activityTotal, app.snapshot().activityTotal)
            assertEquals(null, app.accounting.effectiveActivity(copy.id))
        }
    }

    @Test
    fun aSharedHoldingsProjectionTracksTheEvaluationTimeInEitherDirection() {
        BundledSqliteDatabase(":memory:").use { db ->
            val earlier = 1_800_000_000_000L
            var clock = earlier
            val screen = PortfolioApplication(db) { clock }
            screen.demo.seed()
            val original = screen.snapshot()
            val deposit = original.activities.single { it.activity.id.value == "demo-deposit" }.activity
            screen.transactions.saveManualActivity(deposit.copy(id = ActivityId("future"), occurredAtEpochMillis = earlier + 1))
            val key = BalanceKey(AccountId("demo-wallet"), BITCOIN_ASSET)
            val before = original.balances.quantities.getValue(key)
            assertEquals(before, screen.snapshot().balances.quantities[key])

            clock++
            val after =
                before +
                    deposit.movements
                        .single()
                        .amount.atomicUnits
            assertEquals(after, screen.snapshot().balances.quantities[key])
            val otherReader = PortfolioApplication(db) { earlier }
            assertEquals(before, otherReader.snapshot().balances.quantities[key])
            assertEquals(after, screen.snapshot().balances.quantities[key])
        }
    }
}
