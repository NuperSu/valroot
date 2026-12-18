package io.valroot.core.backup

import io.valroot.core.application.AppContext
import io.valroot.core.application.AppService
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.storage.SqliteDatabase
import io.valroot.core.storage.StorageCheck

/** Encrypted backup export, restore into staging, and erasing all data. */
class BackupService internal constructor(
    ctx: AppContext,
) : AppService(ctx) {
    /** Streams an encrypted backup of every durable table into [output]. */
    fun export(
        password: CharArray,
        output: ByteSink,
        allowedOmissions: Set<String> = emptySet(),
    ) {
        val encrypted = BackupEncryption.encrypt(output, password)
        PortableBackup
            .discover(
                db,
            ).export(db, encrypted, deviceSync = false, credentials = BackupCredentials(), allowedOmissions = allowedOmissions)
        encrypted.close()
    }

    /** In-memory form of [export], for small data and tests. */
    fun export(password: CharArray): ByteArray = ByteArraySink().also { export(password, it) }.toByteArray()

    /** Provider names for credentials that this device cannot export. */
    fun unreadableCredentials(): Set<String> = BackupCredentials().unreadable(db)

    /** Streams the transferable rows into a fingerprint and, optionally, an encrypted snapshot. */
    fun deviceSnapshot(
        fingerprint: ByteSink,
        password: CharArray? = null,
        output: ByteSink? = null,
    ) {
        app.assets.ensureDefaults()
        val encrypted = output?.let { BackupEncryption.encrypt(it, requireNotNull(password)) }
        PortableBackup.discover(db).export(db, { bytes, offset, length ->
            fingerprint.write(bytes, offset, length)
            encrypted?.write(bytes, offset, length)
        }, deviceSync = true)
        encrypted?.close()
    }

    /** Joining a populated endpoint is reserved for a device without local portfolio records. */
    fun canJoinDeviceSync(): Boolean =
        db.readTransaction {
            val portfolioTables =
                listOf(
                    "accounts",
                    "owners",
                    "portfolios",
                    "targets",
                    "ledger_activities",
                    "classification_rules",
                    "market_prices",
                    "price_alerts",
                )
            portfolioTables.none { db.query("SELECT 1 FROM $it LIMIT 1").isNotEmpty() } && app.market.favorites().isEmpty()
        }

    fun deviceSyncState(key: String): String? = marketFeeds.deviceSetting(key)

    fun saveDeviceSyncState(
        key: String,
        value: String,
    ) = marketFeeds.putDeviceSetting(key, value)

    /** Records the baseline and all its metadata together. */
    fun saveDeviceSyncStates(values: Map<String, String>) =
        db.transaction {
            values.forEach { (key, value) -> marketFeeds.putDeviceSetting(key, value) }
        }

    /** Carries device-only settings, including encrypted provider credentials, across a local snapshot replacement. */
    fun carryDeviceSettings(
        staging: SqliteDatabase,
        syncStates: Map<String, String>,
    ) = staging.transaction {
        db.query("SELECT key, value FROM device_settings").forEach { row ->
            staging.execute("INSERT OR REPLACE INTO device_settings VALUES (?, ?)", row)
        }
        val localSettings = PortableBackup.deviceSyncLocalSettings
        staging.execute("DELETE FROM application_settings WHERE $localSettings")
        db.query("SELECT key, value FROM application_settings WHERE $localSettings").forEach { row ->
            staging.execute("INSERT INTO application_settings VALUES (?, ?)", row)
        }
        syncStates.forEach { (key, value) -> staging.execute("INSERT OR REPLACE INTO device_settings VALUES (?, ?)", listOf(key, value)) }
    }

    /** Decrypts [input] and restores it into the empty [staging] database; the live database is untouched. */
    fun restoreToStaging(
        staging: SqliteDatabase,
        input: ByteSource,
        password: CharArray,
        allowCredentials: Boolean = true,
    ) {
        val replacement = PortfolioApplication(staging, now)
        PortableBackup.discover(db).restoreToStaging(
            staging,
            BackupEncryption.decrypt(input, password),
            credentials = if (allowCredentials) BackupCredentials() else null,
        )
        app.settings.lockDelayMillis()?.let(replacement.settings::setLockDelay)
    }

    /** In-memory form of [restoreToStaging], for small data and tests. */
    fun restoreToStaging(
        staging: SqliteDatabase,
        archive: ByteArray,
        password: CharArray,
    ) = restoreToStaging(staging, ByteArraySource(archive), password)

    /** Erases application rows and purges deleted content from active SQLite files. */
    fun wipe() {
        db.query("PRAGMA secure_delete = ON")
        db.query("PRAGMA journal_size_limit = 0")
        db.transaction {
            val tables = db.query("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'").map { it.single()!! }
            require(tables.all { it.matches(Regex("[a-z][a-z0-9_]*")) })
            db.execute("PRAGMA defer_foreign_keys = ON")
            tables
                .filterNot {
                    it.endsWith("_schema") || it == "android_metadata" || it in io.valroot.core.application.LedgerRevision.LOCAL_TABLES
                }.forEach { db.execute("DELETE FROM $it") }
            check(db.query("PRAGMA foreign_key_check").isEmpty())
            invalidate()
        }
        // Rebuild free pages containing data deleted before secure deletion was enabled.
        db.execute("VACUUM")
        val checkpoint = db.query("PRAGMA wal_checkpoint(TRUNCATE)").single()
        check(checkpoint[0] == "0") { "Database cleanup is busy; retry erasure" }
    }

    /** Fingerprints the validated staging database after applying initialization that runs on reopen. */
    fun fingerprintStagedDeviceSnapshot(
        staging: SqliteDatabase,
        fingerprint: ByteSink,
    ) {
        PortfolioApplication(staging, now, StorageCheck.NONE).backup.deviceSnapshot(fingerprint)
    }

    companion object {
        /** Authenticate a remote snapshot and fingerprint its plaintext without retaining it. */
        fun authenticateDeviceSnapshot(
            input: ByteSource,
            password: CharArray,
            fingerprint: ByteSink,
        ) {
            val plain = BackupEncryption.decrypt(input, password)
            val buffer = ByteArray(64 * 1024)
            try {
                while (true) {
                    val size = plain.read(buffer, 0, buffer.size)
                    if (size < 0) break
                    fingerprint.write(buffer, 0, size)
                }
            } finally {
                buffer.fill(0)
            }
        }
    }
}
