package io.valroot.core.fuzz

import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.random.Random
import kotlin.test.fail

/**
 * A small deterministic mutation fuzzer for parsers of files and provider answers. Each target starts from valid
 * [seeds] and runs [iterations] mutated inputs (`VALROOT_FUZZ_ITERATIONS` overrides the count for longer runs; the
 * seed is fixed, so a failure reproduces). An input passes when the parser returns or throws an exception [allowed]
 * accepts, within [timeoutMillis]; anything else, including an [Error] such as a stack overflow, is reported with the
 * input that caused it.
 */
internal object Fuzzer {
    private val iterationsOverride = System.getenv("VALROOT_FUZZ_ITERATIONS")?.toIntOrNull()

    /** Strings that often break parsers of numbers, dates, symbols and quoting. */
    val interesting =
        listOf(
            "",
            " ",
            "-",
            "+",
            "0",
            "-0",
            "-1",
            "1e5",
            "1E-7",
            "1e999999",
            "NaN",
            "Infinity",
            "-Infinity",
            "0x1F",
            "1,000.5",
            "1.000,5",
            ".",
            "..",
            "1..2",
            "9".repeat(80),
            "0." + "0".repeat(60) + "1",
            "-" + "9".repeat(40),
            "١٢٣",
            "１２",
            "2026-13-45 99:99:99",
            "2026-02-30 12:00:00",
            "0000-00-00 00:00:00",
            "2026-01-01T00:00:00Z",
            "1767254400000",
            "-1767254400000",
            "45000.5",
            "BTC",
            "USDT",
            "BTCUSDT",
            "BUY",
            "SELL",
            "Deposit",
            "\"",
            "\"\"",
            ",",
            ";",
            "\t",
            "\n",
            "\r\n",
            "\u0000",
            "",
            "\uD800",
            "null",
            "true",
            "[]",
            "{}",
            "  1  ",
            "1 ",
            " BTC",
        )

    fun iterations(default: Int) = iterationsOverride ?: default

    /** Runs [target] on [count] inputs made by [mutate] from [seeds]; fails listing every rejected input (up to five). */
    fun <T> run(
        name: String,
        seeds: List<T>,
        count: Int,
        mutate: (T, Random) -> T,
        describe: (T) -> String,
        allowed: (Throwable) -> Boolean,
        timeoutMillis: Long = 5_000,
        target: (T) -> Unit,
    ) {
        require(seeds.isNotEmpty())
        val random = Random(name.hashCode())
        val failures = mutableListOf<String>()
        val outcomes = mutableMapOf<String, Int>()
        val executor = Executors.newSingleThreadExecutor { Thread(null, it, "fuzz-$name", 1024L * 1024).apply { isDaemon = true } }
        try {
            seeds.forEach { check(name, it, executor, timeoutMillis, allowed, describe, target, outcomes)?.let(failures::add) }
            for (iteration in 0 until iterations(count)) {
                if (failures.size >= 5) break
                var input = seeds[random.nextInt(seeds.size)]
                repeat(1 + random.nextInt(4)) { input = mutate(input, random) }
                check(name, input, executor, timeoutMillis, allowed, describe, target, outcomes)?.let { failures += "#$iteration $it" }
            }
        } finally {
            executor.shutdownNow()
        }
        // Which outcomes the inputs reached, so a run that only ever hits the first check shows.
        println("fuzz $name: " + outcomes.entries.sortedByDescending { it.value }.joinToString { "${it.key} ${it.value}" })
        if (failures.isNotEmpty()) fail("$name: ${failures.size} rejected inputs\n" + failures.joinToString("\n\n"))
    }

    private fun <T> check(
        name: String,
        input: T,
        executor: java.util.concurrent.ExecutorService,
        timeoutMillis: Long,
        allowed: (Throwable) -> Boolean,
        describe: (T) -> String,
        target: (T) -> Unit,
        outcomes: MutableMap<String, Int>,
    ): String? {
        val future = executor.submit<Throwable?> { runCatching { target(input) }.exceptionOrNull() }
        val thrown =
            try {
                future.get(timeoutMillis, TimeUnit.MILLISECONDS)
            } catch (_: TimeoutException) {
                future.cancel(true)
                return "$name: no result within $timeoutMillis ms for ${describe(input)}"
            }
        val outcome = thrown?.let { "${it::class.simpleName}: ${it.message?.take(60)}" } ?: "ok"
        outcomes[outcome] = (outcomes[outcome] ?: 0) + 1
        if (thrown == null || allowed(thrown)) return null
        return "$name: ${thrown::class.qualifiedName}: ${thrown.message?.take(200)}\n  at " +
            thrown.stackTrace.take(4).joinToString("\n  at ") + "\n  input: " + describe(input)
    }

    /** Byte-level mutations: flips, deletions, duplications, insertions of [interesting] text, truncation, splices. */
    fun mutateBytes(
        bytes: ByteArray,
        random: Random,
    ): ByteArray {
        if (bytes.isEmpty()) return interesting[random.nextInt(interesting.size)].encodeToByteArray()
        val data = bytes.toMutableList()
        val at = random.nextInt(data.size)
        when (random.nextInt(7)) {
            0 -> data[at] = (data[at].toInt() xor (1 shl random.nextInt(8))).toByte()
            1 -> repeat(minOf(data.size - at, 1 + random.nextInt(16))) { data.removeAt(at) }
            2 -> data.addAll(at, data.subList(at, minOf(data.size, at + 1 + random.nextInt(64))).toList())
            3 -> data.addAll(at, interesting[random.nextInt(interesting.size)].encodeToByteArray().toList())
            4 -> return data.subList(0, at).toByteArray()
            5 -> data[at] = random.nextInt(256).toByte()
            else -> {
                val end = minOf(data.size, at + 1 + random.nextInt(32))
                val replacement = interesting[random.nextInt(interesting.size)].encodeToByteArray().toList()
                repeat(end - at) { data.removeAt(at) }
                data.addAll(at, replacement)
            }
        }
        return data.toByteArray()
    }

    /** Text mutations on whole fields: a field between delimiters is replaced, removed, doubled or split. */
    fun mutateText(
        text: String,
        random: Random,
    ): String {
        if (random.nextInt(3) == 0) return mutateBytes(text.encodeToByteArray(), random).decodeToString()
        val fields = Regex("[^,;\\t\\n]*").findAll(text).filter { it.value.isNotEmpty() }.toList()
        if (fields.isEmpty()) return text + interesting[random.nextInt(interesting.size)]
        val field = fields[random.nextInt(fields.size)]
        val replacement =
            when (random.nextInt(4)) {
                0 -> ""
                1 -> field.value + field.value
                2 -> field.value + "," + interesting[random.nextInt(interesting.size)]
                else -> interesting[random.nextInt(interesting.size)]
            }
        return text.replaceRange(field.range, replacement)
    }
}

/** Structure-aware mutations of JSON: a value changes type, a key disappears, numbers go extreme, nesting deepens. */
internal object JsonMutations {
    private val replacements: List<kotlinx.serialization.json.JsonElement> =
        Fuzzer.interesting.map { kotlinx.serialization.json.JsonPrimitive(it) } +
            listOf(
                kotlinx.serialization.json.JsonNull,
                kotlinx.serialization.json.JsonPrimitive(0),
                kotlinx.serialization.json.JsonPrimitive(-1),
                kotlinx.serialization.json.JsonPrimitive(Long.MAX_VALUE),
                kotlinx.serialization.json.JsonPrimitive(1.5e300),
                kotlinx.serialization.json.JsonPrimitive(true),
                kotlinx.serialization.json.JsonObject(emptyMap()),
                kotlinx.serialization.json.JsonArray(emptyList()),
            )

    fun mutate(
        text: String,
        random: Random,
    ): String {
        val root =
            if (io.valroot.core.model
                    .jsonDepth(text) >
                100
            ) {
                null
            } else {
                runCatching {
                    kotlinx.serialization.json.Json
                        .parseToJsonElement(text)
                }.getOrNull()
            }
        if (root == null || random.nextInt(8) == 0) return Fuzzer.mutateBytes(text.encodeToByteArray(), random).decodeToString()
        if (random.nextInt(40) == 0) return "[".repeat(3000) + "]".repeat(3000)
        val nodes = mutableListOf<kotlinx.serialization.json.JsonElement>()

        fun collect(node: kotlinx.serialization.json.JsonElement) {
            nodes += node
            when (node) {
                is kotlinx.serialization.json.JsonObject -> node.values.forEach(::collect)
                is kotlinx.serialization.json.JsonArray -> node.forEach(::collect)
                else -> Unit
            }
        }
        collect(root)
        val target = nodes[random.nextInt(nodes.size)]
        val action = random.nextInt(4)

        fun rebuild(node: kotlinx.serialization.json.JsonElement): kotlinx.serialization.json.JsonElement {
            if (node === target) {
                return when {
                    action == 0 && node is kotlinx.serialization.json.JsonObject && node.isNotEmpty() ->
                        kotlinx.serialization.json.JsonObject(node - node.keys.elementAt(random.nextInt(node.size)))
                    action == 1 && node is kotlinx.serialization.json.JsonArray && node.isNotEmpty() ->
                        kotlinx.serialization.json.JsonArray(node + node[random.nextInt(node.size)])
                    else -> replacements[random.nextInt(replacements.size)]
                }
            }
            return when (node) {
                is kotlinx.serialization.json.JsonObject -> kotlinx.serialization.json.JsonObject(node.mapValues { rebuild(it.value) })
                is kotlinx.serialization.json.JsonArray -> kotlinx.serialization.json.JsonArray(node.map(::rebuild))
                else -> node
            }
        }
        return rebuild(root).toString()
    }
}
