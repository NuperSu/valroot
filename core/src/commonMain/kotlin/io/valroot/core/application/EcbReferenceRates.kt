package io.valroot.core.application

import io.valroot.core.market.ECB_REFERENCE
import io.valroot.core.market.PriceObservation
import io.valroot.core.market.REPORTING_EUR
import io.valroot.core.market.REPORTING_GBP
import io.valroot.core.market.REPORTING_USD
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.Price
import kotlin.time.Instant

/** ECB's wide historical CSV, one row per business day and units of each foreign currency per one euro. */
internal object EcbReferenceRates {
    private const val DAY = 86_400_000L
    private val datePattern = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")
    private val minimum = ExactDecimal.parse("0.01")
    private val maximum = ExactDecimal.parse("100")
    private val ratePattern = Regex("[0-9]{1,8}(\\.[0-9]{1,12})?")

    fun parse(
        text: String,
        importedAt: Long,
    ): List<PriceObservation> {
        val rows = CsvImport.read(text)
        val header = rows.firstOrNull()?.map(String::trim).orEmpty()
        val dateIndex = header.indexOf("Date")
        val usd = header.indexOf("USD")
        val gbp = header.indexOf("GBP")
        require(
            dateIndex >= 0 && usd >= 0 && gbp >= 0 && header.filter(String::isNotBlank).distinct().size == header.count(String::isNotBlank),
        ) {
            "Choose the ECB historical CSV containing Date, USD and GBP columns."
        }
        val seen = mutableSetOf<Long>()
        val earliest = Instant.parse("1999-01-04T00:00:00Z").toEpochMilliseconds()
        val rates =
            rows.drop(1).flatMapIndexed { index, row ->
                val label = "ECB row ${index + 2}"
                val date = row.getOrNull(dateIndex)?.trim().orEmpty()
                require(date.matches(datePattern)) { "$label: invalid date." }
                val recorded = runCatching { Instant.parse("${date}T00:00:00Z").toEpochMilliseconds() }.getOrNull()
                require(recorded != null && recorded in earliest..importedAt) { "$label: invalid or future reference date." }
                require(seen.add(recorded)) { "$label: duplicate reference date." }
                listOf(usd to REPORTING_USD, gbp to REPORTING_GBP).mapNotNull { (column, quote) ->
                    val cell = row.getOrNull(column)?.trim()
                    require(cell != null) { "$label: missing rate column." }
                    if (cell.isEmpty() || cell == "N/A") return@mapNotNull null
                    require(cell.matches(ratePattern)) { "$label: invalid ${quote.value} reference rate." }
                    val price = ExactDecimal.parse(cell)
                    require(price >= minimum && price <= maximum) { "$label: reference rate outside 0.01–100." }
                    // Only the date is recorded by this source. Use the following UTC midnight, conservatively after
                    // publication, rather than making the afternoon rate available in the morning of the same day.
                    PriceObservation(
                        "ecb:$date:${quote.value}",
                        Price(REPORTING_EUR, quote, price),
                        ECB_REFERENCE,
                        recorded + DAY,
                        importedAt,
                    )
                }
            }
        require(rates.isNotEmpty()) { "No USD or GBP reference rates found in this file." }
        return rates
    }
}
