package io.valroot.core.futures

import io.valroot.core.exchange.ExchangeKind
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.parseBounded
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Futures records as saved JSON. Amounts are kept as exact decimal text; absent values stay absent. */
internal object FuturesCodec {
    private val json = Json { ignoreUnknownKeys = true }

    fun encode(record: FuturesRecord): String = obj(record).toString()

    fun decode(
        kind: FuturesRecordKind,
        payload: String,
    ): FuturesRecord = record(kind, json.parseBounded(payload).jsonObject)

    fun encode(snapshot: FuturesSnapshot): String =
        JsonObject(
            mapOf(
                "venue" to JsonPrimitive(snapshot.venue.id),
                "at" to JsonPrimitive(snapshot.takenAtMillis),
                "complete" to JsonPrimitive(snapshot.complete),
                "equity" to JsonObject(snapshot.equity.mapValues { JsonPrimitive(it.value.toString()) }),
                "positions" to JsonArray(snapshot.positions.map(::position)),
                "orders" to JsonArray(snapshot.orders.map(::obj)),
            ),
        ).toString()

    fun decodeSnapshot(payload: String): FuturesSnapshot {
        val o = json.parseBounded(payload).jsonObject
        return FuturesSnapshot(
            venue(o.text("venue")!!),
            o.text("at")!!.toLong(),
            o.text("complete") == "true",
            o["equity"]?.jsonObject.orEmpty().mapValues { ExactDecimal.parse(it.value.jsonPrimitive.content) },
            o["positions"]?.jsonArray.orEmpty().map { position(it.jsonObject) },
            o["orders"]?.jsonArray.orEmpty().map { record(FuturesRecordKind.ORDER, it.jsonObject) as FuturesOrder },
        )
    }

    private fun venue(id: String) = ExchangeKind.entries.first { it.id == id }

    private fun obj(record: FuturesRecord): JsonObject {
        val common =
            mapOf(
                "venue" to record.venue.id,
                "product" to record.product,
                "instrument" to record.instrument,
                "key" to record.key,
                "at" to record.atMillis.toString(),
                "raw" to record.raw,
            )
        val fields: Map<String, Any?> =
            when (record) {
                is FuturesFill ->
                    mapOf(
                        "direction" to record.direction,
                        "side" to record.side?.name,
                        "price" to record.price,
                        "size" to record.size,
                        "realized" to record.realized,
                        "fee" to record.fee,
                        "feeAsset" to record.feeAsset,
                        "orderId" to record.orderId,
                    )
                is FuturesOrder ->
                    mapOf(
                        "orderId" to record.orderId,
                        "direction" to record.direction,
                        "type" to record.type,
                        "status" to record.status,
                        "price" to record.price,
                        "size" to record.size,
                        "filled" to record.filled,
                        "working" to record.working.toString(),
                    )
                is FuturesCash ->
                    mapOf(
                        "cashKind" to record.cashKind.name,
                        "asset" to record.asset,
                        "amount" to record.amount,
                        "ledger" to record.ledger.toString(),
                        "label" to record.label,
                        "origin" to record.origin,
                    )
                is FuturesClosedPosition ->
                    mapOf(
                        "side" to record.side?.name,
                        "size" to record.size,
                        "entry" to record.entry,
                        "exit" to record.exit,
                        "realized" to record.realized,
                        "fee" to record.fee,
                        "asset" to record.asset,
                        "origin" to record.origin,
                    )
            }
        return JsonObject((common + fields).filterValues { it != null }.mapValues { JsonPrimitive(it.value.toString()) })
    }

    private fun record(
        kind: FuturesRecordKind,
        o: JsonObject,
    ): FuturesRecord {
        val venue = venue(o.text("venue")!!)
        val product = o.text("product")!!
        val instrument = o.text("instrument")!!
        val key = o.text("key")!!
        val at = o.text("at")!!.toLong()
        val raw = o.text("raw").orEmpty()
        return when (kind) {
            FuturesRecordKind.FILL ->
                FuturesFill(
                    venue,
                    product,
                    instrument,
                    key,
                    at,
                    o.text("direction").orEmpty(),
                    o.side("side"),
                    o.decimal("price"),
                    o.decimal("size"),
                    o.decimal("realized"),
                    o.decimal("fee"),
                    o.text("feeAsset"),
                    o.text("orderId"),
                    raw,
                )
            FuturesRecordKind.ORDER ->
                FuturesOrder(
                    venue,
                    product,
                    instrument,
                    key,
                    at,
                    o.text("orderId").orEmpty(),
                    o.text("direction").orEmpty(),
                    o.text("type").orEmpty(),
                    o.text("status").orEmpty(),
                    o.decimal("price"),
                    o.decimal("size"),
                    o.decimal("filled"),
                    o.text("working") == "true",
                    raw,
                )
            FuturesRecordKind.CASH ->
                FuturesCash(
                    venue,
                    product,
                    instrument,
                    key,
                    at,
                    FuturesCashKind.valueOf(o.text("cashKind")!!),
                    o.text("asset")!!,
                    o.decimal("amount")!!,
                    o.text("ledger") == "true",
                    o.text("label").orEmpty(),
                    raw,
                    o.text("origin").orEmpty(),
                )
            FuturesRecordKind.CLOSED ->
                FuturesClosedPosition(
                    venue,
                    product,
                    instrument,
                    key,
                    at,
                    o.side("side"),
                    o.decimal("size"),
                    o.decimal("entry"),
                    o.decimal("exit"),
                    o.decimal("realized"),
                    o.decimal("fee"),
                    o.text("asset"),
                    o.text("origin").orEmpty(),
                    raw,
                )
        }
    }

    private fun position(p: FuturesPosition): JsonObject =
        JsonObject(
            mapOf(
                "product" to p.product,
                "instrument" to p.instrument,
                "side" to p.side.name,
                "size" to p.size,
                "entry" to p.entry,
                "mark" to p.mark,
                "notional" to p.notional,
                "unrealized" to p.unrealized,
                "leverage" to p.leverage,
                "liquidation" to p.liquidation,
                "margin" to p.margin,
                "asset" to p.asset,
            ).filterValues { it != null }.mapValues { JsonPrimitive(it.value.toString()) },
        )

    private fun position(o: JsonObject) =
        FuturesPosition(
            o.text("product")!!,
            o.text("instrument")!!,
            FuturesSide.valueOf(o.text("side")!!),
            o.decimal("size")!!,
            o.decimal("entry"),
            o.decimal("mark"),
            o.decimal("notional"),
            o.decimal("unrealized"),
            o.text("leverage"),
            o.decimal("liquidation"),
            o.decimal("margin"),
            o.text("asset"),
        )

    private fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull

    private fun JsonObject.decimal(name: String): ExactDecimal? = text(name)?.let(ExactDecimal::parse)

    private fun JsonObject.side(name: String): FuturesSide? = text(name)?.let(FuturesSide::valueOf)
}
