package io.valroot.ui.host

import io.valroot.core.bitcoin.BitcoinProviderException
import io.valroot.core.bitcoin.BlockstreamTransport
import io.valroot.core.bitcoin.requireMainnetEndpoint
import io.valroot.core.exchange.ExchangeKind
import io.valroot.core.exchange.JvmExchanges
import io.valroot.ui.PlatformActions

/** Actions with the same implementation on Android and desktop. */
interface JvmPlatformActions : PlatformActions {
    override fun exchangeKeyInfo(
        kind: ExchangeKind,
        key: String,
        secret: String,
    ) = JvmExchanges.of(kind).checkKey(key, secret)

    override fun exchangeAddressInfo(
        kind: ExchangeKind,
        address: String,
    ) = JvmExchanges.of(kind).checkAddress(address)

    override fun checkBitcoinEndpoint(endpoint: String): String? =
        try {
            requireMainnetEndpoint(BlockstreamTransport(endpoint))
            null
        } catch (failure: BitcoinProviderException) {
            failure.reason.userMessage
        } catch (_: Exception) {
            "Could not check this endpoint. Use an HTTPS Esplora API address."
        }

    override fun saveBackup(
        password: String,
        onResult: (String) -> Unit,
    ) = saveBackup(password, emptySet(), onResult)

    override fun saveBackup(
        password: String,
        allowedOmissions: Set<String>,
        onResult: (String) -> Unit,
    )
}
