package io.valroot.ui

import io.valroot.core.application.displayCurrencyLabel
import io.valroot.core.market.PriceObservation
import io.valroot.core.model.AssetId
import io.valroot.core.model.ExactDecimal

/** Display rounding does not modify the persisted observation or calculation inputs. */
internal fun quotePrice(
    value: ExactDecimal,
    quote: AssetId,
): String = if (quote.value == "USD") money(value, quote) else "$value ${displayCurrencyLabel(quote)}"

internal fun PriceObservation.displayQuote(amountsHidden: Boolean): String =
    if (amountsHidden && manual) HIDDEN_AMOUNT else quotePrice(price.value, price.quoteAssetId)
