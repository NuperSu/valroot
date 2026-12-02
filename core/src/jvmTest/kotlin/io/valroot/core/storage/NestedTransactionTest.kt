package io.valroot.core.storage

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** A transaction begun inside another is part of it: it commits with the outer one and its failure undoes only itself. */
class NestedTransactionTest {
    private fun BundledSqliteDatabase.values() = query("SELECT v FROM t ORDER BY v").map { it.single() }

    @Test fun anInnerFailureUndoesOnlyTheInnerWrites() {
        BundledSqliteDatabase(":memory:").use { db ->
            db.execute("CREATE TABLE t (v TEXT)")
            db.transaction {
                db.execute("INSERT INTO t VALUES ('outer')")
                assertFailsWith<IllegalStateException> {
                    db.transaction {
                        db.execute("INSERT INTO t VALUES ('inner')")
                        error("inner fails")
                    }
                }
                db.readTransaction { assertEquals(listOf("outer"), db.values()) }
                db.transaction { db.execute("INSERT INTO t VALUES ('second')") }
            }
            assertEquals(listOf("outer", "second"), db.values())
        }
    }

    @Test fun anOuterFailureUndoesTheInnerWritesToo() {
        BundledSqliteDatabase(":memory:").use { db ->
            db.execute("CREATE TABLE t (v TEXT)")
            assertFailsWith<IllegalStateException> {
                db.readTransaction {
                    db.transaction { db.execute("INSERT INTO t VALUES ('inner')") }
                    error("outer fails")
                }
            }
            assertEquals(emptyList(), db.values())
            db.transaction { db.execute("INSERT INTO t VALUES ('after')") }
            assertEquals(listOf("after"), db.values())
        }
    }
}
