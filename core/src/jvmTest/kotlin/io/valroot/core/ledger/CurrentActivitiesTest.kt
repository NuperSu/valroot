package io.valroot.core.ledger

import io.valroot.core.model.AccountId
import io.valroot.core.model.ActivityId
import io.valroot.core.model.AssetId
import io.valroot.core.model.AtomicAmount
import io.valroot.core.model.EventId
import io.valroot.core.model.ExactInteger
import io.valroot.core.model.SourceRecordId
import io.valroot.core.storage.BundledSqliteDatabase
import io.valroot.core.storage.SqliteDatabase
import io.valroot.core.storage.Store
import kotlin.test.Test
import kotlin.test.assertEquals

/** [ActivityRepository.current] reads all activities at once with the same result as reading each one. */
class CurrentActivitiesTest {
    @Test fun bulkCurrentMatchesPerActivityReadsAcrossRevisionsFeesAndChunks() {
        BundledSqliteDatabase(":memory:").use { db ->
            Store(db)
            val repository = ActivityRepository(db)
            val a = AccountId("a")
            val b = AccountId("b")
            val asset = AssetId("asset")

            fun activity(
                index: Int,
                revision: Int,
            ) = Activity(
                ActivityId("activity-${index.toString().padStart(4, '0')}"),
                1_000L * index + revision,
                "order-$index",
                if (revision == 0) ActivityKind.TRANSFER else ActivityKind.PAYMENT,
                ActivityStatus.CONFIRMED,
                // Movement order differs from event order, so position ordering is checked.
                listOf(
                    Movement(EventId("z$index"), a, AtomicAmount(asset, ExactInteger.parse("-${index + 1}")), MovementRole.TRANSFER),
                    Movement(
                        EventId("a$index"),
                        b,
                        AtomicAmount(asset, ExactInteger.parse("${index + revision + 1}")),
                        MovementRole.TRANSFER,
                        "peer",
                    ),
                ),
                setOf(SourceRecordId("source-$index"), SourceRecordId("source-$index-$revision")),
                "decoder-1",
                unallocatedFees =
                    if (index % 3 == 0) {
                        listOf(
                            UnallocatedFee(
                                AtomicAmount(asset, ExactInteger.parse("${revision + 2}")),
                                FeeAllocationReason.MULTIPLE_TRACKED_PAYERS,
                                setOf(b, a),
                            ),
                            UnallocatedFee(
                                AtomicAmount(asset, ExactInteger.parse("1")),
                                FeeAllocationReason.MIXED_TRACKED_EXTERNAL_PAYERS,
                                setOf(a),
                            ),
                        )
                    } else {
                        emptyList()
                    },
            )
            // More activities than one read chunk, some with several revisions.
            (0 until 450).forEach { index ->
                repeat(if (index % 7 == 0) 3 else 1) { revision -> repository.save(activity(index, revision)) }
            }
            var childRows = 0
            val measured =
                object : SqliteDatabase by db {
                    override fun query(
                        sql: String,
                        arguments: List<String?>,
                    ): List<List<String?>> = db.query(sql, arguments).also { if (arguments.isNotEmpty()) childRows += it.size }
                }
            val current = ActivityRepository(measured).current()
            assertEquals(450, current.size)
            assertEquals(current.map { it.id }, current.map { it.id }.sortedBy { it.value })
            assertEquals(current.map { requireNotNull(repository.currentById(it.id)) }, current)
            assertEquals(activity(7, 2), current[7])
            assertEquals(
                current.sumOf { entry ->
                    entry.movements.size + entry.sources.size + entry.unallocatedFees.sumOf { 1 + it.candidateAccounts.size }
                },
                childRows,
            )
        }
    }
}
