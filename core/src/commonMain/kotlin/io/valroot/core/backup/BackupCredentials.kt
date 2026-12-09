package io.valroot.core.backup

import io.valroot.core.exchange.ExchangeCredentials
import io.valroot.core.exchange.ExchangeKind
import io.valroot.core.storage.DeviceSecrets
import io.valroot.core.storage.SEALED_SECRET
import io.valroot.core.storage.SqliteDatabase

/** Plain credentials exist only in memory and in the password-encrypted portable backup stream. */
internal class BackupCredentials(
    private val open: (String) -> String? = DeviceSecrets::open,
    private val seal: (String) -> String = DeviceSecrets::seal,
) {
    private fun allowed(key: String): Boolean =
        key in providerKeys ||
            ExchangeKind.entries.any { kind ->
                kind.credentials == ExchangeCredentials.API_KEY &&
                    listOf("${kind.id}_key:", "${kind.id}_secret:").any { prefix ->
                        key.startsWith(prefix) && key.length > prefix.length
                    }
            }

    fun write(
        db: SqliteDatabase,
        output: FieldWriter,
    ) {
        output.field("CREDENTIALS")
        db.query("SELECT key, value FROM device_settings ORDER BY key").forEach { row ->
            val key = requireNotNull(row[0])
            val stored = row[1]
            if (allowed(key) && stored != null && stored.startsWith(SEALED_SECRET)) {
                val plain = open(stored)
                if (plain != null) {
                    output.field("C")
                    output.field(key)
                    output.field(plain)
                }
            }
        }
        output.field("E")
    }

    fun read(
        db: SqliteDatabase,
        input: FieldReader,
    ) {
        require(input.required() == "CREDENTIALS") { "Malformed backup" }
        val seen = mutableSetOf<String>()
        while (true) {
            when (input.required()) {
                "C" -> {
                    val key = input.required()
                    require(allowed(key) && seen.add(key) && seen.size <= 10_000) { "Invalid backup credential" }
                    val value = seal(input.required())
                    require(value.startsWith(SEALED_SECRET)) { "Credential encryption failed" }
                    db.execute("INSERT OR REPLACE INTO device_settings (key, value) VALUES (?, ?)", listOf(key, value))
                }
                "E" -> return
                else -> throw IllegalArgumentException("Malformed backup")
            }
        }
    }

    companion object {
        private val providerKeys = setOf("alchemy_api_key", "etherscan_api_key", "helius_api_key", "oneinch_api_key", "coingecko_api_key")
    }
}
