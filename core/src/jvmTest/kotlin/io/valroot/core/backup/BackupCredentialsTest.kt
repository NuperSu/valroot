package io.valroot.core.backup

import io.valroot.core.application.PortfolioApplication
import io.valroot.core.storage.BundledSqliteDatabase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BackupCredentialsTest {
    @Test fun portableCredentialsAreResealedForReceivingDevice() {
        BundledSqliteDatabase(":memory:").use { source ->
            PortfolioApplication(source, { 1L })
            val entries =
                listOf(
                    "alchemy_api_key" to "provider-password",
                    "etherscan_api_key" to "etherscan-password",
                    "helius_api_key" to "helius-password",
                    "oneinch_api_key" to "oneinch-password",
                    "coingecko_api_key" to "coingecko-password",
                    "binance_key:account" to "binance-key",
                    "binance_secret:account" to "binance-secret",
                    "mexc_key:account" to "mexc-key",
                    "mexc_secret:account" to "mexc-secret",
                    "bybit_key:account" to "exchange-api-key",
                    "bybit_secret:account" to "exchange-api-secret",
                    "webdav_password" to "sync-password",
                    "unknown_api_key" to "unknown-password",
                )
            entries.forEach { (key, value) ->
                source.execute("INSERT INTO device_settings (key, value) VALUES (?, ?)", listOf(key, "sealed1:sender:$value"))
            }
            val backup = PortableBackup.discover(source)
            val archive = ByteArraySink()
            BackupEncryption.encrypt(archive, "password".toCharArray()).also { encrypted ->
                backup.export(source, encrypted, false, BackupCredentials(open = { it.removePrefix("sealed1:sender:") }))
                encrypted.close()
            }
            assertFalse(archive.toByteArray().decodeToString().contains("exchange-api-secret"))
            BundledSqliteDatabase(":memory:").use { target ->
                PortfolioApplication(target, { 1L })
                backup.restoreToStaging(
                    target,
                    BackupEncryption.decrypt(ByteArraySource(archive.toByteArray()), "password".toCharArray()),
                    BackupCredentials(seal = { "sealed1:receiver:$it" }),
                )
                val restored = target.query("SELECT key, value FROM device_settings ORDER BY key")
                assertEquals(11, restored.size)
                assertTrue(restored.all { it[1]!!.startsWith("sealed1:receiver:") })
                assertEquals("sealed1:receiver:exchange-api-secret", restored.single { it[0] == "bybit_secret:account" }[1])
            }
            BundledSqliteDatabase(":memory:").use { target ->
                PortfolioApplication(target, { 1L })
                assertFailsWith<IllegalArgumentException> {
                    backup.restoreToStaging(
                        target,
                        BackupEncryption.decrypt(ByteArraySource(archive.toByteArray()), "password".toCharArray()),
                    )
                }
            }
        }
    }

    @Test fun portableBackupRequiresExplicitPermissionToOmitUnreadableCredentials() {
        BundledSqliteDatabase(":memory:").use { source ->
            PortfolioApplication(source, { 1L })
            source.execute("INSERT INTO device_settings (key, value) VALUES (?, ?)", listOf("helius_api_key", "sealed1:lost-key"))
            val backup = PortableBackup.discover(source)
            source.execute("INSERT INTO device_settings (key, value) VALUES ('alchemy_api_key', 'sealed1:readable-fixture')")
            val credentials = BackupCredentials(open = { value -> "readable-fixture".takeIf { value == "sealed1:readable-fixture" } })
            val sink = ByteArraySink()
            val failure = assertFailsWith<UnreadableBackupCredentials> { backup.export(source, sink, false, credentials) }
            assertEquals(setOf("Helius"), failure.providers)
            assertTrue(sink.toByteArray().isEmpty())
            backup.export(source, sink, false, credentials, allowedOmissions = failure.providers)
            BundledSqliteDatabase(":memory:").use { target ->
                PortfolioApplication(target, { 1L })
                backup.restoreToStaging(target, ByteArraySource(sink.toByteArray()), BackupCredentials(seal = { "sealed1:target:$it" }))
                assertEquals(
                    listOf(listOf("alchemy_api_key", "sealed1:target:readable-fixture")),
                    target.query("SELECT * FROM device_settings"),
                )
            }
        }
    }

    @Test fun legacyAndDeviceSnapshotsHaveNoCredentials() {
        BundledSqliteDatabase(":memory:").use { source ->
            PortfolioApplication(source, { 1L })
            source.execute("INSERT INTO device_settings (key, value) VALUES (?, ?)", listOf("helius_api_key", "sealed1:sender:private"))
            val backup = PortableBackup.discover(source)
            listOf(false, true).forEach { deviceSync ->
                val body = ByteArraySink().also { backup.export(source, it, deviceSync) }.toByteArray()
                assertFalse(body.decodeToString().contains("private"))
                BundledSqliteDatabase(":memory:").use { target ->
                    PortfolioApplication(target, { 1L })
                    backup.restoreToStaging(
                        target,
                        ByteArraySource(body),
                        BackupCredentials(seal = { error("Legacy backup has credentials") }),
                    )
                    assertTrue(target.query("SELECT * FROM device_settings").isEmpty())
                }
            }
        }
    }
}
