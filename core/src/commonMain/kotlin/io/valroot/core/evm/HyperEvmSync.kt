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
 *   changed under the saved history, so everything is read again. Within a refresh, the target block's hash is read
 *   before the first page, and again in a request of its own after each page and its checkpoint header; a change means
 *   the chain moved while the page was read, so the page is not saved and the refresh fails, to be read again next
 *   time.
 * - **History:** every saved transfer up to the block both streams have reached is decoded again, with receipts for
 *   what the address sent (fee once, status, position) and sent transactions found by nonce search (approvals, failed
 *   calls) as on other chains.
 * - **HyperCore credits** (transfers from system addresses) are looked up among their block's system transactions on
 *   HyperEVM's own RPC; ones not found there are reported, never dropped.
 * - **Contract-made HYPE payments** are not listed by Alchemy. With an Etherscan key, its internal transactions are
 *   read on a cursor of their own in the same block ranges (a full answer splits its range) and saved; reverted calls
 *   and top-level calls Alchemy already lists are left out. A missing key, a refusal or an outage leaves the rest of
 *   the refresh as it is, with the payments reported as possibly missing.
 * - **Balances** of HYPE, every token the history moves and every token Alchemy lists as held are read at the newest
 *   block when the refresh started and recorded as the address's current holdings on the chain, so the portfolio shows
 *   what the chain holds even where history misses a payment or is still being read ([balances]). Once history has
 *   reached that block they are also compared with the ledger. A difference is reported; nothing is added to the
 *   history to make it match.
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
        // Current balances do not depend on history: they are read whether history is read in full, in part, or fails.
        val through =
            try {
                readHistory(app, account, address, rpc, target)
            } catch (cancelled: io.valroot.core.application.RefreshCancelled) {
                throw cancelled
            } catch (failure: Exception) {
                balances(app, account, address, rpc, target, compare = false)
                throw failure
            }
        balances(app, account, address, rpc, target, compare = through == target)
        if (through >= 0) app.evm.recordChainSuccess(address, chain, "b$through")
    }

    /**
     * Reads, saves and applies history up to [target] (see the class description) and records the chain's coverage.
     * Returns the block both streams have reached, or -1 when one has not finished its first range yet.
     */
    private fun readHistory(
        app: PortfolioApplication,
        account: AccountId,
        address: String,
        rpc: String,
        target: Long,
    ): Long {
        val chain = HyperEvm.CHAIN
        val recovered = app.evm.recovered()
        var marks = marks(recovered.items(address, chain, PROGRESS))
        // The target block's hash, read before any page: each page's checkpoint header is read together with it again,
        // and a different hash means the chain changed while the page was read, so the page is not saved.
        val pinned = blocks(rpc, listOf(target)).getValue(target).hash
        if (marks.isNotEmpty()) {
            val current = blocks(rpc, marks.values.map { it.first }.distinct())
            if (marks.values.any { (block, hash) -> current[block]?.hash != hash }) {
                // The chain changed under the saved history: everything derived from it is read again, including
                // Etherscan's payments and cursor and the sent transactions found by nonce.
                recovered.forgetKinds(address, chain, RESET_KINDS)
                marks = emptyMap()
            }
        }
        // A transfer saved beyond its stream's checkpoint (as an earlier version saved a page's unfinished last block)
        // is dropped: the block is read again from the checkpoint, so a reorganised block leaves nothing behind.
        val beyond =
            recovered
                .items(address, chain, TRANSFER)
                .filter { (_, raw) ->
                    val transfer = HyperEvm.parseTransfer(raw) ?: return@filter true
                    (transfer.to == address && transfer.blockNumber > (marks[IN]?.first ?: -1L)) ||
                        (transfer.from == address && transfer.blockNumber > (marks[OUT]?.first ?: -1L))
                }.keys
        if (beyond.isNotEmpty()) recovered.forgetItems(address, chain, TRANSFER, beyond)
        var requests = 0
        var unread = false
        STREAMS.forEach { stream ->
            var from = (marks[stream]?.first ?: -1L) + 1
            while (from <= target) {
                val to = minOf(from + HyperEvm.RANGE_BLOCKS - 1, target)
                var key: String? = null
                // Pages are oldest first, and a page may end inside a block. Transfers of every block before the page's
                // last one are saved with progress through that block (checked by its hash next time); the last block's
                // are held until a later page or the range's end completes it, so nothing is saved ahead of its
                // checkpoint, and an interrupted read resumes at the unfinished block.
                var held = emptyList<HyperEvmTransfer>()
                do {
                    // A page, the block header of its progress and the target's header.
                    if (requests + 3 > maxRequests) {
                        unread = true
                        return@forEach
                    }
                    val (page, next) = HyperEvm.parseTransfers(post(rpc, HyperEvm.transfersBody(address, stream == OUT, from, to, key)))
                    requests++
                    key = next
                    val all = held + page
                    val last = all.maxOfOrNull { it.blockNumber }
                    val reached = if (key == null) to else (last ?: from) - 1
                    val complete = if (key == null) all else all.filter { it.blockNumber <= reached }
                    held = all - complete.toSet()
                    if (reached > (marks[stream]?.first ?: -1L)) {
                        // The checkpoint header first, then the target's in a request of its own: the target still
                        // having the hash read before the page means no reorganisation happened before the later read,
                        // so neither the page nor the checkpoint came from an older fork.
                        val end = blocks(rpc, listOf(reached)).getValue(reached)
                        val now = blocks(rpc, listOf(target)).getValue(target)
                        requests += 2
                        check(now.hash == pinned) { REORGANISED }
                        recovered.saveItems(
                            address,
                            chain,
                            TRANSFER,
                            complete.associate { it.uniqueId to it.raw },
                            mapOf(stream to "$reached|${end.hash}"),
                            PROGRESS,
                        )
                        marks = marks + (stream to (reached to end.hash))
                    } else {
                        // Still inside the block the stream stopped at: nothing completes yet.
                        held = all
                    }
                } while (key != null)
                from = to + 1
            }
        }
        // History is applied up to the block both streams have reached.
        val through = STREAMS.minOf { marks[it]?.first ?: -1L }
        if (through < 0) {
            app.evm.recordCoverage(address, chain, STILL_READING)
            return through
        }
        val stored =
            recovered
                .items(address, chain, TRANSFER)
                .values
                .mapNotNull(HyperEvm::parseTransfer)
                .filter { it.blockNumber <= through }
        // Read missing precision before applying history. An unavailable decimals() answer is retried before anything is
        // applied; the transfers of a token whose contract states no decimals are left out until a later read gives them.
        val withoutDecimals = stored.filter { it.erc20 && it.decimals == null }.mapNotNull { it.contract }.distinct()
        val answers =
            withoutDecimals
                .chunked(HyperEvm.BATCH)
                .flatMap { group -> group.zip(HyperEvm.parseDecimalAnswers(post(rpc, HyperEvm.decimalsBody(group, through)), group.size)) }
                .toMap()
        check(TokenDecimals.Unavailable !in answers.values) { DECIMALS_UNREAD }
        val contractDecimals = answers.mapValues { (it.value as? TokenDecimals.Known)?.decimals }
        val withoutPrecision = answers.filterValues { it == TokenDecimals.Absent }.keys
        val transfers =
            stored.mapNotNull { transfer ->
                when {
                    !transfer.erc20 || transfer.decimals != null -> transfer
                    transfer.contract in withoutPrecision -> null
                    else -> transfer.copy(decimals = contractDecimals.getValue(transfer.contract!!))
                }
            }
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
        app.evm.repairHyperEvmTokenPrecision(contractDecimals)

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
                if (withoutPrecision.isNotEmpty()) {
                    "${count(
                        withoutPrecision.size,
                        "token",
                    )} without stated precision ${if (withoutPrecision.size == 1) "is" else "are"} " +
                        "left out of history"
                } else {
                    null
                },
                if (unread) STILL_READING else null,
            ).joinToString(". "),
        )
        return through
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
     * Reads HYPE and token balances at [block] (the newest when the refresh started) and records them as the address's
     * current holdings on the chain, whether or not history has reached that block. Tokens are every token the saved
     * history moves and every token Alchemy lists as held; decimals Alchemy does not know are read from the contract.
     *
     * Tokens recorded before are read again too, so a token leaves the holdings only when its balance is read as zero.
     *
     * When [compare], history has reached [block] and the balances are compared with the ledger, which holds nothing
     * after it. The check is pending instead when history has not reached it, when the held tokens cannot be listed,
     * when a balance cannot be read (an error or an empty answer), or when a token's decimals are unknown; such a token
     * keeps the amount last recorded for it rather than becoming zero.
     */
    private fun balances(
        app: PortfolioApplication,
        account: AccountId,
        address: String,
        rpc: String,
        block: Long,
        compare: Boolean,
    ) {
        val chain = HyperEvm.CHAIN
        val reason =
            try {
                val history =
                    app.evm
                        .recovered()
                        .items(address, chain, TRANSFER)
                        .values
                        .mapNotNull(HyperEvm::parseTransfer)
                        .filter { it.erc20 }
                // A failed listing does not stop HYPE and the tokens already known from being read.
                val held =
                    try {
                        HyperEvm.parseHeldTokens(post(Alchemy.tokensUrl(), Alchemy.tokensBody(address, listOf(chain))))
                    } catch (cancelled: io.valroot.core.application.RefreshCancelled) {
                        throw cancelled
                    } catch (_: IllegalArgumentException) {
                        null
                    } catch (_: IllegalStateException) {
                        null
                    }
                val labels = held.orEmpty() + history.associate { it.contract!! to Triple(it.symbol, it.symbol, it.decimals) }
                // Every token recorded before is read again, so one leaves the holdings only on a balance read as zero.
                val contracts =
                    (history.map { it.contract!! } + held.orEmpty().keys + app.evm.reportedTokens(account, chain)).distinct()
                val unknownDecimals = contracts.filter { labels[it]?.third == null && !app.evm.knowsToken(chain, it) }
                val readDecimals =
                    unknownDecimals
                        .chunked(HyperEvm.BATCH)
                        .flatMap { group ->
                            group.zip(HyperEvm.parseDecimals(post(rpc, HyperEvm.decimalsBody(group, block)), group.size))
                        }.toMap()
                var native = ExactInteger.ZERO
                val read = mutableListOf<EvmTokenBalance>()
                contracts.chunked(HyperEvm.BATCH - 1).ifEmpty { listOf(emptyList()) }.forEachIndexed { index, group ->
                    val values = HyperEvm.parseBalances(post(rpc, HyperEvm.balancesBody(address, group, block)), group.size + 1)
                    require(values.size == group.size + 1) { "Balance at this block is not available" }
                    if (index == 0) native = values.first() ?: throw IllegalStateException("Balance at this block is not available")
                    group.zip(values.drop(1)).forEach { (contract, value) ->
                        if (value != null) read += EvmTokenBalance(contract, EvmTokenStandard.ERC20, null, value)
                    }
                }
                val reported =
                    read.mapNotNull { token ->
                        val (symbol, name, decimals) = labels[token.contract] ?: Triple("?", "?", null)
                        val known = decimals ?: readDecimals[token.contract]
                        if (known == null && !app.evm.knowsToken(chain, token.contract)) {
                            null
                        } else {
                            ReportedToken(token.contract, token.value, symbol, name, known)
                        }
                    }
                val unread = contracts.toSet() - reported.map { it.contract }.toSet()
                val at = blocks(rpc, listOf(block)).getValue(block).timestampMillis
                app.evm.recordReportedBalances(account, address, chain, at, native, reported, unread)
                when {
                    held == null -> "Alchemy could not list the tokens this address holds"
                    !compare -> "history is still being read up to block $block"
                    unread.isNotEmpty() -> {
                        app.evm.checkBalances(account, address, chain, native, read, listingComplete = true, unread = unread)
                        "${unread.size} token balance${if (unread.size == 1) "" else "s"} could not be read at block $block"
                    }
                    else -> {
                        app.evm.checkBalances(account, address, chain, native, read, listingComplete = true, unread = unread)
                        null
                    }
                }
            } catch (cancelled: io.valroot.core.application.RefreshCancelled) {
                throw cancelled
            } catch (_: IllegalArgumentException) {
                "HyperEVM did not report balances at block $block"
            } catch (_: IllegalStateException) {
                "HyperEVM did not report balances at block $block"
            }
        if (reason != null) app.evm.recordBalancePending(address, chain, reason)
    }

    private fun blocks(
        rpc: String,
        numbers: List<Long>,
    ): Map<Long, HyperEvmBlock> = HyperEvm.parseBlocks(post(rpc, HyperEvm.blocksBody(numbers)), numbers.size).associateBy { it.number }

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

        const val CONTRACT_NOTE = "HYPE paid to this wallet by contracts, such as swap proceeds, may be missing"

        /** A token's decimals() answer could not be read; nothing is applied until a refresh reads it. */
        const val DECIMALS_UNREAD = "Some token amounts could not be read yet; history updates once a refresh reads them"
        const val REORGANISED = "HyperEVM changed while it was being read; it is read again next refresh"
        const val STILL_READING = "Older HyperEVM history is still being read; it continues with the next refresh"
    }
}
