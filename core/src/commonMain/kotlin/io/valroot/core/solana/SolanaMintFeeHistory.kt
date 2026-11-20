package io.valroot.core.solana

import io.valroot.core.model.ExactInteger
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The finalized cluster epoch schedule, including the genesis warmup schedule. */
data class SolanaEpochSchedule(
    val slotsPerEpoch: Long,
    val firstNormalEpoch: Long,
    val firstNormalSlot: Long,
) {
    init {
        require(slotsPerEpoch > 0 && firstNormalEpoch in 0..57 && firstNormalSlot >= 0)
        require(firstNormalSlot == 32L * ((1L shl firstNormalEpoch.toInt()) - 1))
    }

    fun epochAt(slot: Long): Long {
        require(slot >= 0)
        if (slot >= firstNormalSlot) return firstNormalEpoch + (slot - firstNormalSlot) / slotsPerEpoch
        return (63 - (slot / 32 + 1).countLeadingZeroBits()).toLong()
    }

    fun firstSlotOf(epoch: Long): Long {
        require(epoch >= 0)
        if (epoch < firstNormalEpoch) return 32L * ((1L shl epoch.toInt()) - 1)
        val offset = epoch - firstNormalEpoch
        return if (offset > (Long.MAX_VALUE - firstNormalSlot) / slotsPerEpoch) {
            Long.MAX_VALUE
        } else {
            firstNormalSlot + offset * slotsPerEpoch
        }
    }
}

/**
 * Token-2022 transfer fees reconstructed from the mint's own ordered, fully scanned history.
 * Configuration only proves amounts at or below its certified watermark and after a known initialization.
 */
class SolanaMintFeeHistory private constructor(
    private val certifiedThrough: Map<String, Long>,
    private val schedule: SolanaEpochSchedule?,
    private val changes: Map<String, List<Change>>,
) {
    private data class Rate(
        val basisPoints: Int,
        val maximum: ExactInteger,
    ) {
        fun fee(amount: ExactInteger): ExactInteger {
            val product = amount * ExactInteger.parse(basisPoints.toString())
            val rounded = (product + ExactInteger.parse("9999")).canonical.dropLast(4).ifEmpty { "0" }
            return minOf(maximum, ExactInteger.parse(rounded))
        }
    }

    private data class Config(
        val current: Rate,
        val scheduled: Rate,
        val activation: Long,
    ) {
        fun at(epoch: Long): Rate = if (epoch >= activation) scheduled else current
    }

    private data class Change(
        val position: SolanaPosition,
        val instruction: Int,
        val config: Config?,
    )

    fun fee(
        mint: String,
        transaction: SolanaTransaction,
        transfer: SolanaInstruction,
    ): ExactInteger? {
        if (transaction.slot > (certifiedThrough[mint] ?: return null)) return null
        val epoch = schedule?.epochAt(transaction.slot) ?: return null
        val transferIndex = transaction.instructions.indexOfFirst { it === transfer }.takeIf { it >= 0 } ?: return null
        val candidates = changes[mint].orEmpty().filter { it.position.slot <= transaction.slot }
        if (candidates.any {
                it.position.slot == transaction.slot &&
                    it.position.signature != transaction.signature &&
                    (it.position.index == null || transaction.index == null || it.position.index == transaction.index)
            }
        ) {
            return null
        }
        val change =
            candidates.lastOrNull {
                it.position.slot < transaction.slot ||
                    (it.position.signature == transaction.signature && it.instruction < transferIndex) ||
                    (
                        it.position.slot == transaction.slot &&
                            it.position.index != null &&
                            transaction.index != null &&
                            it.position.index < transaction.index
                    )
            }
        val amount =
            (amountOf(transfer.info, "tokenAmount") ?: amountOf(transfer.info, "amount"))
                ?.takeIf { it.sign >= 0 } ?: return null
        return change?.config?.at(epoch)?.fee(amount)
    }

    companion object {
        private const val TOKEN_2022 = "TokenzQdBNbLqP5VEhdkAS6EPFLC1PHnBqCXEpPxuEb"
        private const val INITIALIZE = "initializeTransferFeeConfig"
        private const val SET_FEE = "setTransferFee"

        fun isEvidence(
            mint: String,
            transaction: SolanaTransaction,
        ): Boolean = !transaction.failed && transaction.instructions.any { evidence(mint, it) }

        private fun evidence(
            mint: String,
            instruction: SolanaInstruction,
        ): Boolean =
            (instruction.program == "spl-token-2022" || instruction.programId == TOKEN_2022) &&
                (
                    instruction.type in setOf(INITIALIZE, SET_FEE, "closeAccount") &&
                        (instruction.text("mint") == mint || instruction.text("account") == mint) ||
                        instruction.type == null &&
                        mint in instruction.accountKeys
                )

        fun build(
            transactions: List<SolanaTransaction>,
            certifiedThrough: Map<String, Long>,
            schedule: SolanaEpochSchedule?,
        ): SolanaMintFeeHistory {
            if (schedule == null || certifiedThrough.isEmpty()) return SolanaMintFeeHistory(emptyMap(), schedule, emptyMap())
            val byOrder = transactions.distinctBy { it.signature }.sortedWith(SolanaDecoder.CHAIN_ORDER)
            val changes =
                certifiedThrough.mapValues { (mint, watermark) ->
                    val relevant = byOrder.filter { it.slot <= watermark && isEvidence(mint, it) }
                    val unordered =
                        relevant
                            .groupBy { it.slot }
                            .filterValues { group ->
                                group.size > 1 && (group.any { it.index == null } || group.map { it.index }.distinct().size != group.size)
                            }.keys
                    var config: Config? = null
                    buildList {
                        relevant.forEach { tx ->
                            val epoch = schedule.epochAt(tx.slot)
                            tx.instructions.forEachIndexed { index, instruction ->
                                if (!evidence(mint, instruction)) return@forEachIndexed
                                val basis = instruction.text("transferFeeBasisPoints")?.toIntOrNull()?.takeIf { it in 0..10_000 }
                                val max = amountOf(instruction.info, "maximumFee")?.takeIf { it.sign >= 0 }
                                val rate = if (basis != null && max != null) Rate(basis, max) else null
                                config =
                                    when {
                                        tx.slot in unordered || rate == null -> null
                                        instruction.type == INITIALIZE -> Config(rate, rate, epoch)
                                        instruction.type == SET_FEE -> config?.let { Config(it.at(epoch), rate, epoch + 2) }
                                        else -> null
                                    }
                                add(Change(SolanaPosition(tx.signature, tx.slot, tx.index), index, config))
                            }
                        }
                    }
                }
            return SolanaMintFeeHistory(certifiedThrough.toMap(), schedule, changes)
        }

        private fun amountOf(
            info: JsonObject,
            key: String,
        ): ExactInteger? {
            val value = info[key]
            val amount = (if (value is JsonObject) value["amount"] else value) as? JsonPrimitive
            return amount?.content?.let { runCatching { ExactInteger.parse(it) }.getOrNull() }
        }
    }
}
