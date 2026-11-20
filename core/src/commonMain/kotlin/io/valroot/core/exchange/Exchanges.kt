package io.valroot.core.exchange

import io.valroot.core.model.NetworkId

/**
 * Exchanges Valroot reads: through a read-only API key, or (Hyperliquid) through the account's public address alone.
 * Each tracks accounts by their ID there on its own network.
 */
enum class ExchangeKind(
    val id: String,
    val label: String,
) {
    BYBIT("bybit", "Bybit"),
    BINANCE("binance", "Binance"),
    MEXC("mexc", "MEXC"),
    HYPERLIQUID("hyperliquid", "Hyperliquid"),
    ;

    val network: NetworkId get() = NetworkId(id)

    /** Exchanges whose trades are read per trading pair, which the account screen lists. */
    val readsPerSymbol: Boolean get() = this == BINANCE || this == MEXC

    /** How an account is read: with an API key and secret, or by its public address alone. */
    val credentials: ExchangeCredentials get() = if (this == HYPERLIQUID) ExchangeCredentials.ADDRESS else ExchangeCredentials.API_KEY

    /**
     * Whether a coin symbol may be matched to a CoinGecko coin by the symbol alone. Hyperliquid names its tokens by
     * token ID, so its symbols are matched only through that identity.
     */
    val matchesBySymbol: Boolean get() = this != HYPERLIQUID

    /**
     * Whether [identity] is how this exchange names an account: a numeric user ID, MEXC's referral code, or a
     * lower-case Hyperliquid address.
     */
    fun validIdentity(identity: String): Boolean =
        when (this) {
            MEXC -> identity.length in 1..64 && identity.all { it.isLetterOrDigit() && it.code < 128 }
            HYPERLIQUID -> identity.length == 42 && identity.startsWith("0x") && identity.drop(2).all { it in '0'..'9' || it in 'a'..'f' }
            else -> identity.isNotEmpty() && identity.all(Char::isDigit)
        }

    companion object {
        fun ofNetwork(network: NetworkId): ExchangeKind? = entries.firstOrNull { it.network == network }
    }
}

/** What an exchange account is read with. */
enum class ExchangeCredentials {
    /** A read-only API key and its secret, kept on the device. */
    API_KEY,

    /** Nothing: the account's public address is enough, and requests carry no credential. */
    ADDRESS,
}

/** What an exchange API key may do and whose account it reads. */
data class ExchangeKeyInfo(
    val uid: String,
    val readOnly: Boolean,
    /** When the key stops working; null when it does not expire. */
    val expiresAtMillis: Long?,
)
