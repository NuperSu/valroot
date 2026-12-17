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
            // More activities than one read chunk, some with several revisions.
            (0 until 450).forEach { index ->
                repeat(if (index % 7 == 0) 3 else 1) { revision -> repository.save(activity(index, revision)) }
            }
            var statements = 0
            val measured =
                object : SqliteDatabase by db {
                    override fun query(
                        sql: String,
                        arguments: List<String?>,
                    ): List<List<String?>> = db.query(sql, arguments).also { statements++ }
                }
            val current = ActivityRepository(measured).current()
            assertEquals(450, current.size)
            assertEquals(current.map { it.id }, current.map { it.id }.sortedBy { it.value })
            assertEquals(current.map { requireNotNull(repository.currentById(it.id)) }, current)
            assertEquals(activity(7, 2), current[7])
            // One statement for the revisions and one per child table, however many activities there are.
            assertEquals(5, statements)
        }
    }

    @Test
    fun boundedReadsKeepExactRevisionsAndUseFiveSelectsPerPage() {
        BundledSqliteDatabase(":memory:").use { db ->
            Store(db)
            val repository = ActivityRepository(db)
            repeat(501) { repository.save(activity(it, 0)) }
            repeat(10) { repository.save(activity(3, it + 1)) }
            val expected = List(501) { activity(it, if (it == 3) 10 else 0) }
            val boundArguments = mutableListOf<Int>()
            val fetchedRows = mutableListOf<Int>()
            val measured =
                ActivityRepository(
                    object : SqliteDatabase by db {
                        override fun query(
                            sql: String,
                            arguments: List<String?>,
                        ): List<List<String?>> =
                            db.query(sql, arguments).also { rows ->
                                boundArguments += arguments.size
                                fetchedRows += rows.size
                            }
                    },
                )

            assertEquals(expected.take(128), measured.currentPage())
            assertEquals(listOf(2, 1, 1, 1, 1), boundArguments)
            // Header, movements, sources, fees, and candidates: no out-of-page or historical rows read into Kotlin.
            assertEquals(listOf(128, 256, 256, 86, 129), fetchedRows)
            boundArguments.clear()
            assertEquals(expected.take(500), measured.currentPage(limit = 500))
            assertEquals(listOf(2, 1, 1, 1, 1), boundArguments)
            assertEquals(expected.takeLast(1), measured.currentPage(expected[499].id))
            assertEquals(emptyList(), measured.currentPage(expected.last().id))

            val requested = listOf(expected.last(), expected[3], expected[0], expected[3])
            boundArguments.clear()
            assertEquals(requested, measured.currentByIds(requested.map { it.id }))
            assertEquals(List(5) { 1 }, boundArguments)
        }
    }

    private fun activity(
        index: Int,
        revision: Int,
    ): Activity {
        val a = AccountId("a")
        val b = AccountId("b")
        val asset = AssetId("asset")
        val id = "activity-${index.toString().padStart(4, '0')}" + if (index == 3) "\"\\é" else ""
        val received = if (index == 3 && revision == 10) "184467440737095516161234567890" else (index + revision + 1).toString()
        return Activity(
            ActivityId(id),
            1_000L * index + revision,
            "order-$index",
            if (revision == 0) ActivityKind.TRANSFER else ActivityKind.PAYMENT,
            if (revision == 10) ActivityStatus.REVERSED else ActivityStatus.CONFIRMED,
            // Movement order differs from event order, so position ordering is checked.
            listOf(
                Movement(EventId("z$index"), a, AtomicAmount(asset, ExactInteger.parse("-${index + 1}")), MovementRole.TRANSFER),
                Movement(
                    EventId("a$index"),
                    b,
                    AtomicAmount(asset, ExactInteger.parse(received)),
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
                            AtomicAmount(asset, ExactInteger.parse((revision + 2).toString())),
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
    }
}
