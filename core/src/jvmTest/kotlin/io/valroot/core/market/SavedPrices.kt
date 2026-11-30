package io.valroot.core.market

/**
 * Every saved price as one row per asset, for tests: provider points of each asset's series and manual prices, with
 * the columns `base_asset, quote_asset, provider, valid_at, observed_at, value, manual`. Use as `FROM $SAVED_PRICES`.
 */
const val SAVED_PRICES =
    "(SELECT m.asset AS base_asset, m.quote AS quote_asset, m.provider AS provider, " +
        "p.id & ${ProviderPriceStore.MAX_TIME - 1} AS valid_at, p.observed_at AS observed_at, p.value AS value, 0 AS manual " +
        "FROM price_series_assets m JOIN price_points p ON (p.id >> ${ProviderPriceStore.TIME_BITS}) = m.series " +
        "UNION ALL SELECT base_asset, quote_asset, provider, valid_at, observed_at, value, manual FROM market_prices)"

/** [observation] without its ID, which provider prices take from their series and time. */
fun PriceObservation?.withoutId(): PriceObservation? = this?.copy(id = "-")
