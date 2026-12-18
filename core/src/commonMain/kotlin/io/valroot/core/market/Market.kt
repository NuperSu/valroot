package io.valroot.core.market

import io.valroot.core.model.AssetId
import io.valroot.core.model.AtomicAmount
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.NetworkId
import io.valroot.core.model.Price
import io.valroot.core.model.ProviderId
import io.valroot.core.model.Rational

/** Identity components must already use the canonical representation defined by their source. */
enum class AssetKind { NATIVE, TOKEN, NFT, CUSTOM, FIAT }

data class AssetIdentity(
    val kind: AssetKind,
    val network: NetworkId?,
    val reference: String,
    val tokenId: String? = null,
) {
    init {
        require(reference.isNotBlank() && reference == reference.trim())
        require(tokenId == null || tokenId.isNotBlank() && tokenId == tokenId.trim())
        require(
            when (kind) {
                AssetKind.NATIVE, AssetKind.TOKEN -> network != null && tokenId == null
                AssetKind.NFT -> network != null && tokenId != null
                AssetKind.CUSTOM, AssetKind.FIAT -> network == null && tokenId == null
            },
        ) { "Invalid asset identity components" }
    }
}

data class AssetDefinition(
    val id: AssetId,
    val identity: AssetIdentity,
)

data class AssetMetadata(
    val symbol: String,
    val name: String,
    val decimals: Int,
    val effectiveAtMillis: Long,
) {
    init {
        require(symbol.isNotBlank() && name.isNotBlank())
        require(decimals in 0..1000)
    }
}

/** validAt is market time; observedAt is when this record became available to the user. */
data class PriceObservation(
    val id: String,
    val price: Price,
    val providerId: ProviderId?,
    val validAtMillis: Long,
    val observedAtMillis: Long,
    val manual: Boolean = false,
    /** An in-memory conversion composed from stored observations, not a persisted override. */
    val derived: Boolean = false,
) {
    init {
        require(id.isNotBlank())
        require(manual == (providerId == null)) { "Manual observations must not claim a provider" }
    }
}

/** The oldest price, in milliseconds, a historical valuation accepts ([io.valroot.core.application.PriceService.policy]). */
const val HISTORY_PRICE_MAX_AGE_MILLIS = 86_400_000L

data class PricePolicy(
    val providerPriority: List<ProviderId>,
    val maxAgeMillis: Long,
    val preferFresh: Boolean = true,
    val preferLatest: Boolean = false,
    /**
     * Among provider prices, only the first provider in [providerPriority] with a price as fresh as any counts, so a
     * fallback source is used only when the preferred one has nothing as recent: no price that hour or the one before
     * (that day, for instants older than the hourly saved history). Manual prices still compete by time.
     */
    val preferSource: Boolean = false,
) {
    init {
        require(providerPriority.distinct().size == providerPriority.size)
        require(maxAgeMillis >= 0)
    }
}

enum class PriceStatus { FRESH, STALE, MISSING }

data class PriceResult(
    val status: PriceStatus,
    val observation: PriceObservation?,
    /** Exact combined rate of a conversion, if this is not a persisted direct observation. */
    val exactRate: Rational? = null,
) {
    init {
        require((status == PriceStatus.MISSING) == (observation == null))
    }

    /** Exact whole-unit rate: no conversion rounding before accounting multiplies a recorded quantity. */
    fun wholeUnitRate(): Rational? = exactRate ?: observation?.let { Rational.fromDecimal(it.price.value) }

    /** Unknown price returns null; a stale quote remains explicitly marked by status. */
    fun value(
        amount: AtomicAmount,
        decimals: Int,
    ): ExactDecimal? {
        val observed = observation ?: return null
        if (exactRate == null) return observed.price.valueOf(amount, decimals)
        require(amount.assetId == observed.price.baseAssetId)
        return (Rational.fromDecimal(amount.decimal(decimals)) * exactRate).reportingDecimal()
    }
}

/** Charts/rendered totals use decimals; preserve at least 24 decimal places and never round a nonzero price to zero. */
internal fun Rational.reportingDecimal(): ExactDecimal {
    val places = maxOf(24, denominator.canonical.length - numerator.canonical.removePrefix("-").length + 18)
    return truncatedDecimal(places)
}
