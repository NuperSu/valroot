package io.valroot.core.backup

import io.valroot.core.exchange.ExchangeCredentials
import io.valroot.core.exchange.ExchangeKind
import io.valroot.core.storage.DeviceSecrets
import io.valroot.core.storage.SEALED_SECRET
import io.valroot.core.storage.SqliteDatabase

class UnreadableBackupCredentials(
    val providers: Set<String>,
) : IllegalArgumentException(
        "Valroot could not read saved credentials for ${providers.sorted().joinToString()}. Check Provider access or the exchange connection.",
    )

/** Plain credentials exist only in memory and in the password-encrypted portable backup stream. */
internal class BackupCredentials(
    private val open: (String) -> String? = DeviceSecrets::open,
    private val seal: (String) -> String = DeviceSecrets::seal,
) {
    private fun provider(key: String): String? =
        providerKeys[key] ?: ExchangeKind.entries
            .firstOrNull { kind ->
                kind.credentials == ExchangeCredentials.API_KEY &&
                    listOf("${kind.id}_key:", "${kind.id}_secret:").any { prefix ->
                        key.startsWith(prefix) && key.length > prefix.length
                    }
            }?.label

    private data class Entry(
        val key: String,
        val provider: String,
        val plain: String?,
    )

    private fun entries(db: SqliteDatabase): List<Entry> =
        db.query("SELECT key, value FROM device_settings ORDER BY key").mapNotNull { (id, stored) ->
            val key = id ?: return@mapNotNull null
            val name = provider(key) ?: return@mapNotNull null
            if (stored.isNullOrEmpty()) return@mapNotNull null
            Entry(key, name, if (stored.startsWith(SEALED_SECRET)) open(stored) else null)
        }

    private fun unreadable(entries: List<Entry>): Set<String> = entries.filter { it.plain == null }.mapTo(linkedSetOf()) { it.provider }

    fun unreadable(db: SqliteDatabase): Set<String> = unreadable(entries(db))

    fun prepare(
        db: SqliteDatabase,
        allowedOmissions: Set<String>,
    ): (FieldWriter) -> Unit {
        val entries = entries(db)
        val unexpected = unreadable(entries) - allowedOmissions
        if (unexpected.isNotEmpty()) throw UnreadableBackupCredentials(unexpected)
        return { output ->
            output.field("CREDENTIALS")
            for (entry in entries) {
                entry.plain?.let {
                    output.field("C")
                    output.field(entry.key)
                    output.field(it)
                }
            }
            output.field("E")
        }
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
                    require(provider(key) != null && seen.add(key) && seen.size <= 10_000) { "Invalid backup credential" }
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
        private val providerKeys =
            mapOf(
                "alchemy_api_key" to "Alchemy",
                "etherscan_api_key" to "Etherscan",
                "helius_api_key" to "Helius",
                "oneinch_api_key" to "1inch",
                "coingecko_api_key" to "CoinGecko",
            )
    }
}
