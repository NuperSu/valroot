package io.valroot.core.evm

import io.valroot.core.application.PortfolioApplication
import io.valroot.core.model.AccountId
import io.valroot.core.model.ExactInteger

/**
 * Refreshes one address on HyperEVM (chain 999) through Alchemy's per-network API.
 *
 * - **Streams:** transfers to and from the address are read in fixed block ranges ([HyperEvm.RANGE_BLOCKS]) up to the
 *   block that is newest when the refresh starts. Each range's transfers are saved with the stream's progress in one
 *   transaction; a refresh that runs out of requests continues from there next time.
 * - **Block identity:** each stream's last block is saved with its hash. A hash that no longer matches means the chain
 *   changed under the saved history, so everything is read again.
 * - **History:** every saved transfer up to the block both streams have reached is decoded again, with receipts for
 *   what the address sent (fee once, status, position) and sent transactions found by nonce search (approvals, failed
 *   calls) as on other chains.
 * - **HyperCore credits** (transfers from system addresses) are looked up among their block's system transactions on
 *   HyperEVM's own RPC; ones not found there are reported, never dropped.
 * - **Contract-made HYPE payments** are not listed by Alchemy. With an Etherscan key, its internal transactions are
 *   read on a cursor of their own in the same block ranges (a full answer splits its range) and saved; reverted calls
 *   and top-level calls Alchemy already lists are left out. A missing key, a refusal or an outage leaves the rest of
 *   the refresh as it is, with the payments reported as possibly missing.
 * - **Balances** of HYPE, every token the history moves and every token Alchemy lists as held are read at that same
 *   block. They are compared with the ledger, and recorded as the address's current holdings on the chain, so the
 *   portfolio shows what the chain holds even where history misses a payment. A difference is reported; nothing is
 *   added to the history to make it match. A balance read that fails leaves the check pending.
 */
internal class HyperEvmSync(
    private val connector: EvmConnector,
    private val post: (url: String, body: String) -> String,
    private val system: ((body: String) -> String)?,
    private val etherscan: ((query: String) -> String)? = null,
    private val maxRequests: Int = MAX_REQUESTS,
) {
    fun refresh(
        app: PortfolioApplication,
        account: AccountId,
        address: String,
        force: Boolean,
    ) {
        val chain = HyperEvm.CHAIN
        val rpc = Alchemy.rpcUrl(chain)
        val recovered = app.evm.recovered()
        // Until this read and its balance check finish, the chain has no accepted head.
        app.evm.clearChainHead(address, chain)
        if (force) recovered.forgetKinds(address, chain, RESET_KINDS)
        val target = Alchemy.parseQuantity(post(rpc, Alchemy.blockNumberBody()))

        var marks = marks(recovered.items(address, chain, PROGRESS))
        if (marks.isNotEmpty()) {
            val current = blocks(rpc, marks.values.map { it.first }.distinct())
            if (marks.values.any { (block, hash) -> current[block]?.hash != hash }) {
                // The chain changed under the saved history: everything derived from it is read again, including
                // Etherscan's payments and cursor and the sent transactions found by nonce.
                recovered.forgetKinds(address, chain, RESET_KINDS)
                marks = emptyMap()
            }
        }
        var requests = 0
        var unread = false
        STREAMS.forEach { stream ->
            var from = (marks[stream]?.first ?: -1L) + 1
            while (from <= target) {
                val to = minOf(from + HyperEvm.RANGE_BLOCKS - 1, target)
                var key: String? = null
                // Pages are oldest first: after a page, every block before its last one is complete. Each page is saved
                // with that progress, so an interrupted range resumes from there and no page is read twice.
                do {
                    if (requests >= maxRequests) {
                        unread = true
                        return@forEach
                    }
                    val (page, next) = HyperEvm.parseTransfers(post(rpc, HyperEvm.transfersBody(address, stream == OUT, from, to, key)))
                    requests++
                    key = next
                    val reached = if (key == null) to else (page.maxOfOrNull { it.blockNumber } ?: from) - 1
                    val found = page.associate { it.uniqueId to it.raw }
                    if (reached > (marks[stream]?.first ?: -1L)) {
                        val end = blocks(rpc, listOf(reached)).getValue(reached)
                        requests++
                        recovered.saveItems(address, chain, TRANSFER, found, mapOf(stream to "$reached|${end.hash}"), PROGRESS)
                        marks = marks + (stream to (reached to end.hash))
                    } else {
                        recovered.saveItems(address, chain, TRANSFER, found)
                    }
                } while (key != null)
                from = to + 1
            }
        }
        // History is applied, and balances compared, at the block both streams have reached.
        val through = STREAMS.minOf { marks[it]?.first ?: -1L }
        if (through < 0) {
            app.evm.recordCoverage(address, chain, STILL_READING)
            return
        }
        val transfers =
            recovered
                .items(address, chain, TRANSFER)
                .values
                .mapNotNull(HyperEvm::parseTransfer)
                .filter { it.blockNumber <= through }
        val saved =
            recovered.items(address, chain, BLOCK).mapNotNull { (number, payload) ->
                payload.split('|').takeIf { it.size == 2 }?.let { HyperEvmBlock(number.toLong(), it[0].toLong(), it[1]) }
            }
        val known = saved.associateBy { it.number }
        val missing = transfers.map { it.blockNumber }.distinct().filter { it !in known }
        val fetched = missing.chunked(HyperEvm.BATCH).flatMap { blocks(rpc, it).values }
        recovered.saveItems(address, chain, BLOCK, fetched.associate { it.number.toString() to "${it.timestampMillis}|${it.hash}" })
        val (coins, tokens) = HyperEvm.toLists(transfers, known + fetched.associateBy { it.number })

        val candidates =
            (coins.filter { it.from == address }.map { it.hash } + tokens.filter { it.from == address }.map { it.transactionHash })
                .distinct()
        val receipts =
            candidates
                .chunked(Alchemy.RECEIPT_BATCH)
                .flatMap { batch ->
                    Alchemy
                        .parseReceiptsByHash(post(rpc, Alchemy.receiptsBody(batch)), batch)
                        .values
                        .map { requireNotNull(it) { "Sent transaction receipt not available" } }
                }.filter { it.from == address }
                .associateBy { it.hash }
        val sent = Alchemy.parseQuantity(post(rpc, Alchemy.nonceAtBody(address, through)))
        val listed = coins.associateBy { it.hash }
        val found =
            connector
                .recoverSentTransactions(app, address, chain, sent, receipts.keys)
                .filter { it.hash !in listed && it.hash !in receipts && (it.blockNumber ?: Long.MAX_VALUE) <= through }
        val withFees =
            coins.map { tx -> receipts[tx.hash]?.let { tx.copy(fee = it.fee, success = it.success, position = it.position) } ?: tx } +
                receipts.values.filter { it.hash !in listed }.map { receipt ->
                    // A sent transaction listed only through its token transfers: zero HYPE moved, fee from the receipt.
                    val token = tokens.first { it.transactionHash == receipt.hash }
                    EvmTransaction(
                        receipt.hash,
                        receipt.blockNumber,
                        receipt.position,
                        token.timestampMillis,
                        address,
                        token.contract,
                        ExactInteger.ZERO,
                        receipt.fee,
                        receipt.success,
                    )
                } + found
        val internalNote = readInternal(app, address, through)
        val internalThrough = recovered.items(address, chain, INTERNAL_PROGRESS)[INTERNAL_STREAM]?.toLongOrNull() ?: -1L
        val internal =
            Etherscan.transfers(
                recovered
                    .items(address, chain, INTERNAL)
                    .values
                    .map(Etherscan::parseSaved)
                    .filter { it.blockNumber <= minOf(through, internalThrough) },
                listed,
            )
        val positions = connector.positions(app, address, chain, withFees, internal, tokens)
        app.evm.applyChainHistory(account, address, chain, EvmDecoder.group(chain, withFees, internal, tokens, positions), head = null)

        val credits = transfers.filter { HyperEvm.isSystem(it.from) && it.to == address }
        val checkedBefore = recovered.items(address, chain, CREDIT)
        val due = credits.filter { it.uniqueId !in checkedBefore }
        if (system != null) {
            due
                .map { it.blockNumber }
                .distinct()
                .take(MAX_CREDIT_BLOCKS)
                .chunked(HyperEvm.BATCH)
                .forEach { blocks ->
                    val listedThere = HyperEvm.parseSystem(system.invoke(HyperEvm.systemBody(blocks)), blocks)
                    recovered.saveItems(
                        address,
                        chain,
                        CREDIT,
                        due.filter { it.blockNumber in listedThere }.associate { credit ->
                            credit.uniqueId to
                                if (HyperEvm.confirms(credit, address, listedThere.getValue(credit.blockNumber))) "1" else "0"
                        },
                    )
                }
        }
        val checked = recovered.items(address, chain, CREDIT)
        val unconfirmed = credits.count { checked[it.uniqueId] == "0" }
        val unchecked = credits.count { it.uniqueId !in checked }

        val balancePending =
            try {
                readBalances(app, account, address, rpc, tokens, through)
                false
            } catch (cancelled: io.valroot.core.application.RefreshCancelled) {
                throw cancelled
            } catch (_: IllegalArgumentException) {
                true
            } catch (_: IllegalStateException) {
                true
            }
        if (balancePending) app.evm.recordBalancePending(address, chain, "HyperEVM did not report balances at block $through")

        val searched = recovered.nonces(address, chain)
        val unresolved = searched.count { it.value == null }
        val pending = (sent - receipts.size - found.size - unresolved).coerceAtLeast(0)

        fun count(
            n: Int,
            noun: String,
        ) = "$n $noun${if (n == 1) "" else "s"}"
        app.evm.recordCoverage(
            address,
            chain,
            listOfNotNull(
                internalNote,
                if (pending >
                    0
                ) {
                    "${count(
                        pending.toInt(),
                        "sent transaction",
                    )} ${EvmConnector.UNLISTED_NOTE} and still to be searched for; their fees are not counted yet"
                } else {
                    null
                },
                if (unresolved >
                    0
                ) {
                    "${count(unresolved, "sent transaction")} could not be found on the chain; their fees are not counted"
                } else {
                    null
                },
                if (unconfirmed > 0) {
                    "${count(unconfirmed, "transfer")} from HyperCore ${if (unconfirmed == 1) "was" else "were"} not found among " +
                        "${if (unconfirmed == 1) "its" else "their"} block's system transactions"
                } else {
                    null
                },
                if (unchecked >
                    0
                ) {
                    "${count(unchecked, "transfer")} from HyperCore ${if (unchecked == 1) "is" else "are"} not confirmed yet"
                } else {
                    null
                },
                if (unread) STILL_READING else null,
            ).joinToString(". "),
        )
        app.evm.recordChainSuccess(address, chain, "b$through")
    }

    /**
     * Reads Etherscan's internal transactions of [address] forward from their own cursor up to [through]. Windows start at
     * [HyperEvm.RANGE_BLOCKS] blocks, halve while an answer is full and grow again after; each window's entries are saved
     * with the cursor. A single block whose answer is full is saved as read and recorded as a gap, which stays until
     * a reset. Returns the coverage note, or null when every contract-made payment up to [through] has been read.
     */
    private fun readInternal(
        app: PortfolioApplication,
        address: String,
        through: Long,
    ): String? {
        val fetch = etherscan ?: return CONTRACT_NOTE
        val recovered = app.evm.recovered()
        var from = (recovered.items(address, HyperEvm.CHAIN, INTERNAL_PROGRESS)[INTERNAL_STREAM]?.toLongOrNull() ?: -1L) + 1
        var size = HyperEvm.RANGE_BLOCKS
        var budget = MAX_ETHERSCAN_REQUESTS
        var failure: String? = null
        while (from <= through && budget > 0) {
            val to = minOf(from + size - 1, through)
            budget--
            val answer =
                try {
                    Etherscan.parseInternal(fetch(Etherscan.internalQuery(address, from, to)))
                } catch (cancelled: io.valroot.core.application.RefreshCancelled) {
                    throw cancelled
                } catch (outage: IllegalStateException) {
                    EtherscanAnswer.Refused(outage.message ?: "Etherscan is unavailable")
                }
            if (answer is EtherscanAnswer.Refused) {
                failure = answer.reason
                break
            }
            val entries = (answer as EtherscanAnswer.Entries).entries
            val full = entries.size >= Etherscan.MAX_RESULTS
            if (full && to > from) {
                size = maxOf(1L, (to - from + 1) / 2)
                continue
            }
            recovered.saveItems(
                address,
                HyperEvm.CHAIN,
                INTERNAL,
                entries.associate { (entry, raw) -> entry.key to raw },
                mapOf(INTERNAL_STREAM to to.toString()) + if (full) mapOf("$INTERNAL_GAP$from" to "1") else emptyMap(),
                INTERNAL_PROGRESS,
            )
            from = to + 1
            size = minOf(size * 2, HyperEvm.RANGE_BLOCKS)
        }
        val gaps = recovered.items(address, HyperEvm.CHAIN, INTERNAL_PROGRESS).keys.count { it.startsWith(INTERNAL_GAP) }
        return listOfNotNull(
            when {
                failure != null -> "$CONTRACT_NOTE: $failure"
                from <= through -> "$CONTRACT_NOTE until Etherscan's history is read; it continues with the next refresh"
                else -> null
            },
            if (gaps > 0) {
                "Contract-made HYPE payments in $gaps block${if (gaps == 1) "" else "s"} could not all be read from Etherscan"
            } else {
                null
            },
        ).joinToString(". ").ifEmpty { null }
    }

    /**
     * Reads HYPE and token balances at [block]: every token the history moves and every token Alchemy lists as held, so
     * a token that arrived without a listed transfer is not left out. They are compared with the ledger, which holds
     * nothing after that block, and recorded as the address's current holdings on the chain. A token whose balance
     * cannot be read is left out rather than counted as zero.
     */
    private fun readBalances(
        app: PortfolioApplication,
        account: AccountId,
        address: String,
        rpc: String,
        history: List<EvmTokenTransfer>,
        block: Long,
    ) {
        val held = HyperEvm.parseHeldTokens(post(Alchemy.tokensUrl(), Alchemy.tokensBody(address, listOf(HyperEvm.CHAIN))))
        val labels = held + history.associate { it.contract to Triple(it.symbol, it.name, it.decimals) }
        val contracts = (history.map { it.contract } + held.keys).distinct()
        var native = ExactInteger.ZERO
        val tokens = mutableListOf<EvmTokenBalance>()
        contracts.chunked(HyperEvm.BATCH - 1).ifEmpty { listOf(emptyList()) }.forEachIndexed { index, group ->
            val values = HyperEvm.parseBalances(post(rpc, HyperEvm.balancesBody(address, group, block)))
            require(values.size == group.size + 1) { "Balance at this block is not available" }
            if (index == 0) native = values.first()!!
            group.zip(values.drop(1)).forEach { (contract, value) ->
                if (value != null) tokens += EvmTokenBalance(contract, EvmTokenStandard.ERC20, null, value)
            }
        }
        val at = blocks(rpc, listOf(block)).getValue(block).timestampMillis
        app.evm.checkBalances(account, address, HyperEvm.CHAIN, native, tokens)
        app.evm.recordReportedBalances(
            account,
            address,
            HyperEvm.CHAIN,
            at,
            native,
            tokens.map { token ->
                val (symbol, name, decimals) = labels.getValue(token.contract)
                ReportedToken(token.contract, token.value, symbol, name, decimals)
            },
        )
    }

    private fun blocks(
        rpc: String,
        numbers: List<Long>,
    ): Map<Long, HyperEvmBlock> = HyperEvm.parseBlocks(post(rpc, HyperEvm.blocksBody(numbers))).associateBy { it.number }

    private fun marks(progress: Map<String, String>): Map<String, Pair<Long, String>> =
        progress
            .mapNotNull { (stream, payload) ->
                payload.split('|').takeIf { it.size == 2 }?.let { stream to (it[0].toLong() to it[1]) }
            }.toMap()

    companion object {
        const val TRANSFER = "hyperevm-transfer"
        const val BLOCK = "hyperevm-block"
        const val PROGRESS = "hyperevm-progress"
        const val CREDIT = "hyperevm-credit"
        const val INTERNAL = "hyperevm-internal"
        const val INTERNAL_PROGRESS = "hyperevm-internal-progress"
        const val INTERNAL_STREAM = "internal"
        const val NONCE = "nonce"
        const val POSITION = "position"

        /** Everything saved for the chain that a reorganisation or a forced recovery makes stale. */
        val RESET_KINDS = setOf(TRANSFER, BLOCK, PROGRESS, CREDIT, INTERNAL, INTERNAL_PROGRESS, NONCE, POSITION)

        /** Item of [INTERNAL_PROGRESS] marking a block whose internal transactions Etherscan could not list in full. */
        const val INTERNAL_GAP = "gap:"

        /** Etherscan requests per refresh; the rest continues next refresh. */
        const val MAX_ETHERSCAN_REQUESTS = 60
        const val IN = "in"
        const val OUT = "out"
        val STREAMS = listOf(IN, OUT)

        /** Transfer and block requests per refresh; the rest continues next refresh. */
        const val MAX_REQUESTS = 300

        /** Blocks whose system transactions are read per refresh. */
        const val MAX_CREDIT_BLOCKS = 200

        const val CONTRACT_NOTE = "Contract-made HYPE payments may be missing"
        const val STILL_READING = "Older HyperEVM history is still being read; it continues with the next refresh"
    }
}
