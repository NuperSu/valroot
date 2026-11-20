package io.valroot.core.accounting

import io.valroot.core.model.ActivityId
import io.valroot.core.model.AssetId
import io.valroot.core.model.EventId
import io.valroot.core.model.Rational
import io.valroot.core.storage.BundledSqliteDatabase
import io.valroot.core.storage.Store
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TreatmentRepositoryTest {
    @Test fun scopedBatchSpansSqliteParameterChunksAndIsolatesInvalidRows() {
        BundledSqliteDatabase(":memory:").use { db ->
            Store(db)
            val repository = TreatmentRepository(db)
            val selected = (0..400).map { ActivityId("activity-$it") }.toSet()
            val decision = listOf(Treatment.Acquire(EventId("movement"), null))
            selected.forEach { repository.save(it, decision) }
            repository.save(ActivityId("outside"), decision)
            db.execute("UPDATE accounting_treatments SET kind='INVALID' WHERE activity_id IN ('activity-400', 'outside')")
            val loaded = repository.loadAll(selected)
            assertEquals(selected, loaded.keys)
            assertEquals(decision, loaded.getValue(ActivityId("activity-0")).getOrThrow())
            assertTrue(loaded.getValue(ActivityId("activity-400")).isFailure)
            assertTrue(repository.loadAll(emptySet()).isEmpty())
        }
    }

    @Test fun survivesReopen() {
        val path = Files.createTempFile("accounting", ".sqlite")
        try {
            val decisions =
                listOf(
                    Treatment.Acquire(EventId("a"), QuoteValue(AssetId("usd"), Rational.of("20"))),
                    Treatment.Dispose(EventId("b"), null, true),
                    Treatment.InternalTransfer(EventId("out"), EventId("in")),
                )
            BundledSqliteDatabase(path.toString()).use { db ->
                Store(db)
                TreatmentRepository(db).save(ActivityId("activity"), decisions)
            }
            BundledSqliteDatabase(path.toString()).use { db ->
                Store(db)
                assertEquals(decisions, TreatmentRepository(db).load(ActivityId("activity")))
            }
        } finally {
            Files.deleteIfExists(path)
        }
    }
}
