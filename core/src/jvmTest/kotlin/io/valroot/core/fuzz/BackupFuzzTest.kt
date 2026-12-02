package io.valroot.core.fuzz

import io.valroot.core.application.PortfolioApplication
import io.valroot.core.backup.PortableBackup
import io.valroot.core.onboarding.OnboardingAction
import io.valroot.core.storage.BundledSqliteDatabase
import kotlin.test.Test

/**
 * A backup file comes from outside the app: a damaged or hostile one must be refused with a message and leave the
 * staging database empty, so nothing of it can replace the user's data.
 */
class BackupFuzzTest {
    private val password = "fuzz-password".toCharArray()

    private fun source(block: (PortfolioApplication, BundledSqliteDatabase) -> Unit) =
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { 1_800_000_000_000L }
            app.settings.updateOnboarding(OnboardingAction.Skip)
            app.demo.seed()
            block(app, db)
        }

    /** Rows in the staging database's application tables; zero after any refused restore. */
    private fun rows(staging: BundledSqliteDatabase) =
        PortableBackup
            .discover(staging)
            .tables
            .filterNot { it.endsWith("_schema") }
            .sumOf {
                staging
                    .query("SELECT COUNT(*) FROM $it")
                    .single()
                    .single()!!
                    .toInt()
            }

    @Test fun aDamagedBackupBodyIsRefusedAndLeavesStagingEmpty() =
        source { _, db ->
            val body = PortableBackup.discover(db).export(db)
            Fuzzer.run(
                "backup body",
                listOf(body),
                300,
                Fuzzer::mutateBytes,
                { bytes -> "${bytes.size} bytes" },
                { it is IllegalArgumentException },
                timeoutMillis = 20_000,
            ) { bytes ->
                BundledSqliteDatabase(":memory:").use { staging ->
                    PortfolioApplication(staging) { 1_800_000_000_000L }
                    val refused = runCatching { PortableBackup.discover(staging).restoreToStaging(staging, bytes) }.exceptionOrNull()
                    if (refused != null) {
                        check(rows(staging) == 0) { "A refused restore left rows in staging" }
                        throw refused
                    }
                }
            }
        }

    @Test fun aDamagedEncryptedBackupIsRefusedAndLeavesStagingEmpty() =
        source { app, _ ->
            val archive = app.backup.export(password)
            // The header (format, key derivation, salt) and the first sealed chunk; later bytes only fail authentication.
            Fuzzer.run(
                "encrypted backup",
                listOf(archive),
                40,
                { bytes, random ->
                    if (bytes.isEmpty()) {
                        byteArrayOf(0)
                    } else {
                        val at = random.nextInt(minOf(bytes.size, 64))
                        val flipped = bytes.copyOf().also { it[at] = (it[at].toInt() xor (1 shl random.nextInt(8))).toByte() }
                        if (random.nextInt(4) == 0) flipped.copyOf(random.nextInt(flipped.size)) else flipped
                    }
                },
                { bytes -> bytes.take(48).joinToString("") { "%02x".format(it) } },
                { it is IllegalArgumentException },
                timeoutMillis = 60_000,
            ) { bytes ->
                BundledSqliteDatabase(":memory:").use { staging ->
                    val refused = runCatching { app.backup.restoreToStaging(staging, bytes, password) }.exceptionOrNull()
                    if (refused != null) {
                        check(rows(staging) == 0) { "A refused restore left rows in staging" }
                        throw refused
                    }
                }
            }
        }
}
