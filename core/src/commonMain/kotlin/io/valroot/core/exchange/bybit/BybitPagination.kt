package io.valroot.core.exchange.bybit

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

/** A nonempty cursor is unfinished work and must advance to a page not already requested. */
internal class BybitPagination(
    initial: Set<String> = emptySet(),
) {
    private val visited = initial.toMutableSet()
    val seen: Set<String> get() = visited.toSet()

    fun advance(next: String?): Boolean = next == null || visited.add(next)

    companion object {
        fun encode(seen: Set<String>): String = JsonArray(seen.map(::JsonPrimitive)).toString()

        fun decode(value: String): Set<String> =
            runCatching {
                Json
                    .parseToJsonElement(value)
                    .jsonArray
                    .map { it.jsonPrimitive.content }
                    .toSet()
            }.getOrDefault(emptySet())
    }
}
