package io.valroot.core.application

import io.valroot.core.holdings.BalanceKey
import io.valroot.core.ledger.Activity
import io.valroot.core.ledger.ActivityKind
import io.valroot.core.ledger.ActivityStatus
import io.valroot.core.ledger.Movement
import io.valroot.core.ledger.MovementRole
import io.valroot.core.model.AccountId
import io.valroot.core.model.ActivityId
import io.valroot.core.model.AssetId
import io.valroot.core.model.AtomicAmount
import io.valroot.core.model.EventId
import io.valroot.core.model.ExactInteger
import io.valroot.core.reconcile.ClassificationOrigin
import io.valroot.core.reconcile.EffectiveActivity
import io.valroot.core.reconcile.EffectiveLedger
import kotlin.random.Random
import kotlin.time.measureTimedValue

/** Isolates warm time-machine balance queries. This does not measure SQLite, market I/O, Compose, or lot replay. */
object HistoryIndexBenchmark {
    @JvmStatic
    fun main(args: Array<String>) {
        val sizes = args.map(String::toInt).ifEmpty { listOf(1_000, 10_000, 100_000) }
        val accounts = List(4) { AccountId("synthetic-$it") }.toSet()
        val accountIds = accounts.toList()
        val assets = List(8) { AssetId("asset-$it") }
        val one = ExactInteger.parse("1")
        val negative = -one
        val random = Random(125)
        println("history_index_benchmark queries=64 passes=5 jvm=${System.getProperty("java.version")}")
        println("events,index_construction_ms,full_scan_median_ms,indexed_median_ms")
        for (size in sizes) {
            require(size in 1..200_000)
            val activities =
                List(size) { n ->
                    val activity =
                        Activity(
                            ActivityId("activity-$n"),
                            n.toLong(),
                            "fixture-$n",
                            ActivityKind.OTHER,
                            ActivityStatus.CONFIRMED,
                            listOf(
                                Movement(
                                    EventId("movement-$n"),
                                    accountIds[random.nextInt(accountIds.size)],
                                    AtomicAmount(assets[random.nextInt(assets.size)], if (random.nextInt(8) == 0) negative else one),
                                    MovementRole.TRANSFER,
                                ),
                            ),
                            emptySet(),
                            null,
                            manual = true,
                        )
                    EffectiveActivity(activity, activity, null, null, ClassificationOrigin.ORIGINAL, null, null, null, emptySet())
                }
            val source = EffectiveLedger(activities, emptyList(), emptyList())
            val (index, construction) = measureTimedValue { HistoricalLedgerIndex(source) }
            val cuts = List(64) { random.nextLong(size.toLong()) }

            fun scan(at: Long): Map<BalanceKey, ExactInteger> {
                val totals = mutableMapOf<BalanceKey, ExactInteger>()
                for (row in activities) {
                    if (row.activity.occurredAtEpochMillis > at) break
                    for (movement in row.activity.movements) {
                        val key = BalanceKey(movement.accountId, movement.amount.assetId)
                        totals[key] = (totals[key] ?: ExactInteger.ZERO) + movement.amount.atomicUnits
                    }
                }
                return totals
            }

            fun indexed(at: Long) = index.balancesAt(at, accounts).mapValues { (_, totals) -> totals.quantity }
            val expected = cuts.map(::scan)
            check(cuts.map(::indexed) == expected)
            val scans = mutableListOf<Long>()
            val indexedScans = mutableListOf<Long>()
            repeat(5) { round ->
                fun measure(useIndex: Boolean) {
                    val (results, time) = measureTimedValue { cuts.map { if (useIndex) indexed(it) else scan(it) } }
                    check(results == expected)
                    (if (useIndex) indexedScans else scans).add(time.inWholeNanoseconds)
                }
                measure(round % 2 == 0)
                measure(round % 2 != 0)
            }
            println("$size,${construction.inWholeNanoseconds / 1e6},${scans.sorted()[2] / 1e6},${indexedScans.sorted()[2] / 1e6}")
        }
    }
}
