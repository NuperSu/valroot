package io.valroot.core.prediction

import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.ExactInteger
import io.valroot.core.model.parseBounded
import io.valroot.core.model.textOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

enum class PredictionView { OPEN, CLOSED, ACTIVITY }

class PredictionRateLimited : IllegalStateException("Polymarket is rate-limiting requests. Try again later.")

data class PredictionPosition(
    val tokenId: String,
    val wallet: String,
    val title: String,
    val outcome: String,
    val currentSize: ExactDecimal?,
    val avgPrice: ExactDecimal?,
    val mark: ExactDecimal?,
    val value: ExactDecimal?,
    val realized: ExactDecimal?,
    val unrealized: ExactDecimal?,
    val status: String,
    val redeemable: Boolean,
)

data class PredictionActivity(
    val wallet: String,
    val timestamp: Long,
    val kind: String,
    val side: String?,
    val title: String,
    val outcome: String,
    val tokenId: String?,
    val price: ExactDecimal?,
    val shares: ExactDecimal?,
    val usdcSize: ExactDecimal?,
)

data class PredictionPage(
    val positions: List<PredictionPosition>,
    val activity: List<PredictionActivity>,
    val nextCursor: String?,
    val skipped: Int,
)

internal const val PREDICTION_PAGE_LIMIT = 50
private val WALLET = Regex("0x[0-9a-f]{40}")
private val TOKEN = Regex("[0-9]{1,78}")
private val CURSOR = Regex("[A-Za-z0-9_.~+/=-]{1,2048}")

/** Published market positions and activity, read-only. Never imported as ledger events or merged into net worth. */
class PolymarketReader(
    private val get: (String) -> String = ::polymarketGet,
) {
    fun load(
        wallet: String,
        view: PredictionView,
        cursor: String? = null,
    ): PredictionPage {
        val address = validateAddress(wallet) ?: throw IllegalArgumentException("Enter a valid public wallet address.")
        require(cursor == null || CURSOR.matches(cursor)) { "Invalid Polymarket page cursor." }
        val query =
            when {
                cursor != null -> "&cursor=" + cursor.replace("+", "%2B").replace("/", "%2F").replace("=", "%3D")
                else -> "&limit=$PREDICTION_PAGE_LIMIT"
            }
        val endpoint = if (view == PredictionView.ACTIVITY) "activity" else "positions"
        // These filters are not encoded in the service cursor and must remain on every page.
        val filter =
            when (view) {
                PredictionView.ACTIVITY -> "&exclude_deposits_withdrawals=false"
                PredictionView.OPEN -> "&status=OPEN&filter_amount=0&include_archived=true"
                PredictionView.CLOSED -> "&status=CLOSED"
            }
        val body = get("/v2/$endpoint?user=$address$query$filter")
        val root = Json.parseBounded(body) as? JsonObject ?: error("Invalid Polymarket response")
        val rows = root["data"] as? JsonArray ?: error("No Polymarket page data")
        val pagination = root["pagination"] as? JsonObject ?: error("No Polymarket pagination data")
        val more = (pagination["has_more"] as? JsonPrimitive)?.booleanOrNull ?: error("Invalid Polymarket page count")
        val next = pagination.textOrNull("next_cursor")
        check(rows.size <= PREDICTION_PAGE_LIMIT)
        check(if (more) next != null && CURSOR.matches(next) && next != cursor else next == null)
        val positions = if (view == PredictionView.ACTIVITY) emptyList() else rows.mapNotNull { (it as? JsonObject)?.position() }
        val events = if (view == PredictionView.ACTIVITY) rows.mapNotNull { (it as? JsonObject)?.event() } else emptyList()
        val visible = if (view == PredictionView.OPEN) positions.filter { it.wallet == address } else positions
        return PredictionPage(
            visible.distinctBy { it.wallet to it.tokenId },
            events,
            next,
            rows.size - visible.size - events.size,
        )
    }

    companion object {
        fun validateAddress(value: String): String? =
            value.trim().lowercase().takeIf { it.matches(WALLET) && it.drop(2).any { digit -> digit != '0' } }
    }
}

private fun JsonObject.label(key: String): String = textOrNull(key).orEmpty().take(300)

private fun JsonObject.position(): PredictionPosition? {
    val id = textOrNull("token_id")?.takeIf(TOKEN::matches) ?: return null
    val wallet = textOrNull("proxy_wallet")?.let(PolymarketReader::validateAddress) ?: return null
    return PredictionPosition(
        id,
        wallet,
        label("title"),
        label("outcome"),
        decimal("current_size")?.takeIf { it >= ExactDecimal.ZERO },
        unitMark("avg_price"),
        unitMark("current_price"),
        decimal("current_value"),
        decimal("realized_pnl"),
        decimal("unrealized_pnl"),
        label("status"),
        (this["redeemable"] as? JsonPrimitive)?.booleanOrNull == true,
    )
}

private fun JsonObject.event(): PredictionActivity? {
    val wallet = textOrNull("proxy_wallet")?.let(PolymarketReader::validateAddress) ?: return null
    val seconds = textOrNull("timestamp")?.toLongOrNull()?.takeIf { it in 1..253402300799L } ?: return null
    val kind = label("type").ifBlank { return null }
    return PredictionActivity(
        wallet,
        seconds * 1_000L,
        kind,
        label("side").ifBlank { null },
        label("title"),
        label("outcome"),
        textOrNull("token_id")?.takeIf(TOKEN::matches),
        unitMark("price").takeIf { kind == "TRADE" },
        decimal("size").takeIf { kind in setOf("TRADE", "SPLIT", "MERGE") || label("outcome").isNotBlank() },
        decimal("usdc_size"),
    )
}

private val JSON_DECIMAL = Regex("(-?)([0-9]{1,32})(?:\\.([0-9]{1,32}))?(?:[Ee]([+-]?[0-9]{1,2}))?")
private val ONE = ExactDecimal.parse("1")

private fun JsonObject.unitMark(key: String): ExactDecimal? = decimal(key)?.takeIf { it >= ExactDecimal.ZERO && it <= ONE }

private fun JsonObject.decimal(key: String): ExactDecimal? {
    val value = textOrNull(key) ?: return null
    val match = JSON_DECIMAL.matchEntire(value) ?: return null
    val (sign, whole, fraction, exponentText) = match.destructured
    val exponent = exponentText.toIntOrNull() ?: 0
    val scale = fraction.length - exponent
    if (scale !in -32..48) return null
    val units = ExactInteger.parse(sign + whole + fraction)
    return if (scale < 0) ExactDecimal(units.timesPowerOfTen(-scale), 0) else ExactDecimal(units, scale)
}

expect val predictionTransportAvailable: Boolean

internal expect fun polymarketGet(path: String): String
