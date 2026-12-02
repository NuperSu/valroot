package io.valroot.core.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/**
 * How deeply arrays and objects may nest in JSON Valroot reads. Provider answers and saved payloads nest a few levels;
 * the JSON reader recurses once per level, so a deeper (damaged or hostile) answer is refused before it is read instead
 * of exhausting the thread's stack.
 */
const val MAX_JSON_DEPTH = 128

/** Parses [text] like [Json.parseToJsonElement], refusing nesting deeper than [MAX_JSON_DEPTH] with an [IllegalArgumentException]. */
fun Json.parseBounded(text: String): JsonElement {
    require(jsonDepth(text) <= MAX_JSON_DEPTH) { "The JSON nests deeper than $MAX_JSON_DEPTH levels" }
    return parseToJsonElement(text)
}

/** The deepest nesting of arrays and objects in [text], ignoring brackets inside strings. */
fun jsonDepth(text: String): Int {
    var depth = 0
    var deepest = 0
    var inString = false
    var escaped = false
    for (c in text) {
        when {
            escaped -> escaped = false
            inString && c == '\\' -> escaped = true
            c == '"' -> inString = !inString
            inString -> Unit
            c == '[' || c == '{' -> {
                depth++
                if (depth > deepest) deepest = depth
            }
            c == ']' || c == '}' -> depth--
        }
    }
    return deepest
}
