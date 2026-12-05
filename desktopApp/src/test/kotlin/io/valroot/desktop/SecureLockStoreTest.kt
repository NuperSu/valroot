package io.valroot.desktop

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SecureLockStoreTest {
    /** The demo keeps its lock with its temporary data, never in the system's secret store. */
    @Test
    fun theDemoLockLivesOnlyInItsOwnFolder() {
        val directory = Files.createTempDirectory("valroot-demo-lock-")
        val store = SecureLockStore(directory.resolve("lock-verifier"), MemoryVault())
        store.write("verifier")
        assertTrue(store.hasLock)
        assertEquals("verifier", store.read())
        store.remove()
        assertFalse(store.hasLock)
        directory.toFile().deleteRecursively()
    }

    @Test
    fun secureStorageAndUnavailableEntryRemainLocked() {
        val dir = Files.createTempDirectory("valroot-lock-test")
        val marker = dir.resolve("lock-verifier")
        var secret: String? = null
        val commands = mutableListOf<List<String>>()
        val store =
            SecureLockStore(marker) { args, input ->
                commands.add(args)
                when (args.first()) {
                    "store" -> {
                        secret = input
                        ""
                    }
                    "lookup" -> secret ?: error("unavailable")
                    "clear" -> {
                        secret = null
                        ""
                    }
                    else -> error("unexpected command")
                }
            }
        try {
            store.write("fixture-verifier")
            assertTrue(store.hasLock)
            assertEquals("fixture-verifier", store.read())
            assertFalse(Files.readString(marker).contains("fixture-verifier"))
            assertTrue(commands.all { "fixture-verifier" !in it && dir.toString() !in it })
            secret = null
            assertFails { store.read() }
            assertTrue(store.hasLock)
            store.remove()
            assertFalse(store.hasLock)
        } finally {
            Files.deleteIfExists(marker)
            Files.deleteIfExists(dir)
        }
    }
}
