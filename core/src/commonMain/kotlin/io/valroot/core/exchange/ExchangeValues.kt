package io.valroot.core.exchange

import io.valroot.core.model.ExactDecimal
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal fun JsonObject.text(name: String): String =
    when (val value = this[name]) {
        null, is JsonNull -> ""
        is JsonPrimitive -> value.content
        else -> ""
    }

internal fun JsonObject.array(name: String): List<JsonElement> = (this[name] as? JsonArray).orEmpty()

internal fun decimal(text: String): ExactDecimal? =
    text
        .takeIf {
            it.isNotBlank()
        }?.let { runCatching { ExactDecimal.parse(it) }.getOrNull() }
