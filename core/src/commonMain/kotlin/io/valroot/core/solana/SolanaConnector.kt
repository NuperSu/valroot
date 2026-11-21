package io.valroot.core.solana

import io.valroot.core.application.PortfolioApplication
import io.valroot.core.application.RefreshCancelled
import io.valroot.core.application.SourceConnector
import io.valroot.core.application.SourceRefreshOptions
import io.valroot.core.application.SourceRefreshOutcome
import io.valroot.core.connectors.Capability
import io.valroot.core.connectors.Coverage
import io.valroot.core.connectors.IntegrationManifest
import io.valroot.core.model.AccountId
import io.valroot.core.sync.JobState
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Solana mainnet addresses through Helius: history with decoding and balance checks. */
val SOLANA_MANIFEST =
    IntegrationManifest(
        "solana-helius",
        setOf(SolanaIds.NETWORK_ID),
        setOf("address"),
        setOf(Capability.DISCOVERY, Capability.HISTORY, Capability.DECODING, Capability.BALANCE),
        requiresAuthentication = true,
        coverage = Coverage.PARTIAL,
    )

/**
 * Refreshes every tracked Solana address through Helius, at most [maxRequests] requests per address and refresh; a
 * longer history continues on the next refresh.
 *
 * 1. **Snapshot first:** when none is saved, the address's token accounts (found by owner, plus those open in stored
 *    history) and the address itself are read in batches of at most [Helius.ACCOUNT_BATCH], each at its own slot, and
 *    saved. It stays the comparison target until history has been read through every batch's slot.
 * 2. **History:** pages continue from the stream's cursor, oldest first. Each page is stored raw and projected in one
 *    database transaction. When a scan reaches the end, the stream is read through the finalized slot taken before it.
 *    Mints are classified by their metadata before their page is projected, so NFTs are left out from the start.
 * 3. **Block times:** a transaction the node returned without one keeps its activity waiting; its block's time is
 *    asked for, at most [MAX_BLOCK_TIMES] per refresh, slots that failed before last.
 * 4. **Balance check** ([SolanaService.checkBalances]): pending until history is read and projected through the
 *    snapshot, then account by account.
 *
 * [post] sends a JSON-RPC body built by [Helius] and returns the response.
 */
class SolanaConnector(
    private val post: (body: String) -> String,
    private val maxRequests: Int = MAX_REQUESTS,
) : SourceConnector {
    override val manifest = SOLANA_MANIFEST

    override fun refresh(
        app: PortfolioApplication,
        options: SourceRefreshOptions,
    ): SourceRefreshOutcome {
        val targets = app.solana.targets().filter { options.accounts == null || it.first in options.accounts }
        if (targets.isEmpty()) return SourceRefreshOutcome(manifest.id, emptyList())
        require(app.solana.consent()) { "Solana consent required" }
        val jobs = mutableListOf<JobState>()
        val notes = mutableListOf<String>()
        targets.forEachIndexed { index, (account, wallet) ->
            options.onProgress("Solana · ${index + 1}/${targets.size}")
            jobs +=
                try {
                    if (!refreshWallet(app, account, wallet, options.recoverHistory)) {
                        notes += "History of ${wallet.take(6)}… is still being read; it continues next refresh"
                    }
                    JobState.COMPLETED
                } catch (_: BudgetUsed) {
                    notes += "History of ${wallet.take(6)}… is still being read; it continues next refresh"
                    JobState.COMPLETED
                } catch (cancelled: RefreshCancelled) {
                    throw cancelled
                } catch (failure: Exception) {
                    app.solana.recordError(wallet, failure.message ?: "Could not refresh this address")
                    JobState.FAILED
                }
        }
        return SourceRefreshOutcome(manifest.id, jobs, notes)
    }

    /** Refreshes one address; false when the request budget ran out before history reached its end. */
    fun refreshWallet(
        app: PortfolioApplication,
        account: AccountId,
        wallet: String,
        recoverHistory: Boolean = false,
    ): Boolean {
        var requests = 0

        fun call(body: String): String {
            if (requests >= maxRequests) throw BudgetUsed()
            requests++
            return post(body)
        }
        if (recoverHistory) app.solana.restartHistory(wallet)
        val asked = mutableSetOf<String>()
        var stored = app.solana.transactions(wallet)
        classify(app, wallet, stored, asked, ::call)
        var replay = app.solana.project(account, wallet, stored)

        if (app.solana.snapshotTargets(wallet).isEmpty()) {
            val discovered =
                SolanaOwnership.TOKEN_PROGRAM_IDS.flatMap {
                    Helius.parseTokenAccounts(call(Helius.tokenAccountsBody(wallet, it))).keys
                }
            val stakes =
                listOf(false, true).flatMap {
                    Helius.parseStakeAccounts(call(Helius.stakeAccountsBody(wallet, it))).keys
                }
            app.solana.registerStreams(wallet, discovered + stakes)
            app.solana.saveSnapshotTargets(
                wallet,
                (listOf(wallet) + discovered + stakes + app.solana.openAccounts(wallet, stored)).distinct(),
            )
        }
        var batches = app.solana.snapshot(wallet)
        val captured = batches.flatMap { it.accounts.keys }.toSet()
        for (batch in app.solana
            .snapshotTargets(wallet)
            .filter { it !in captured }
            .chunked(Helius.ACCOUNT_BATCH)) {
            if (requests + 3 > maxRequests) break
            batches = batches + Helius.parseAccounts(call(Helius.accountsBody(batch)), batch)
            app.solana.saveSnapshot(wallet, batches)
        }

        app.solana.registerStreams(
            wallet,
            app.solana.openAccounts(wallet, stored) + app.solana.snapshot(wallet).flatMap { it.accounts.keys },
        )
        val target = Helius.parseSlot(call(Helius.slotBody()))
        app.solana.registerStreams(
            wallet,
            replay.gaps.filter { it.reason == SolanaGapReason.TRANSFER_FEE_UNKNOWN }.mapNotNull {
                it.asset?.let(SolanaIds::mintOf)?.let { mint ->
                    "mint:$mint"
                }
            },
        )
        if (app.solana.streams(wallet).any { it.stream.startsWith("mint:") } &&
            app.solana.epochSchedule() == null &&
            requests < maxRequests
        ) {
            val schedule = Helius.parseEpochSchedule(call(Helius.epochScheduleBody()))
            app.solana.saveEpochSchedule(schedule)
        }
        val completed = mutableSetOf<String>()
        var finished = false
        while (requests + 2 <= maxRequests - minOf(8, maxRequests / 5)) {
            val due = app.solana.scheduledStreams(wallet).filter { it.stream !in completed }
            if (due.isEmpty()) {
                finished = true
                break
            }
            var stream = due.first()
            if (stream.targetSlot == null) {
                stream =
                    stream.copy(targetSlot = target, fallbackUntil = if (stream.fallback) stream.newestSignature else stream.fallbackUntil)
                app.solana.saveStream(stream)
            }
            app.solana.served(wallet, stream.stream)
            if (stream.fallback && maxRequests - requests < 3) break
            val page =
                if (stream.fallback) {
                    fallbackPage(stream, maxRequests - requests, ::call) { app.solana.saveUnprojectedRaw(wallet, it) }
                } else {
                    try {
                        Helius.parseHistory(
                            call(
                                Helius.historyBody(
                                    stream.stream.removePrefix("mint:"),
                                    stream.cursor,
                                    stream.targetSlot,
                                    stream.scannedThrough,
                                ),
                            ),
                        )
                    } catch (failure: HeliusRpcException) {
                        if (!failure.historyRefused) throw failure
                        stream = stream.copy(fallback = true, cursor = null, fallbackUntil = null)
                        app.solana.saveStream(stream)
                        continue
                    }
                }
            val parsed =
                page.entries.mapNotNull {
                    try {
                        SolanaTransaction.parse(it)
                    } catch (_: UnsupportedSolanaTransaction) {
                        null
                    }
                }
            val positions = page.entries.map(SolanaTransaction::positionOf)
            require(
                positions.all { it.slot <= requireNotNull(stream.targetSlot) },
            ) { "Helius returned history outside the finalized range" }
            require(page.paginationToken == null || page.paginationToken != stream.cursor || page.blocked) {
                "Helius history stopped advancing"
            }
            classify(app, wallet, parsed, asked) { body -> if (requests < maxRequests) call(body) else throw BudgetUsed() }
            val terminal = page.paginationToken == null && !page.blocked
            stream =
                stream.copy(
                    cursor = page.paginationToken,
                    scannedThrough = if (terminal) stream.targetSlot else stream.scannedThrough,
                    targetSlot = if (terminal) null else stream.targetSlot,
                    newestSignature =
                        if (stream.fallback &&
                            stream.cursor == null
                        ) {
                            page.entries.firstOrNull()?.let { SolanaTransaction.positionOf(it).signature }
                                ?: stream.newestSignature
                        } else {
                            stream.newestSignature
                        },
                )
            val applied = app.solana.applyPage(account, wallet, stream, page.entries, stored, replay)
            stored = applied.first
            replay = applied.second
            app.solana.registerStreams(wallet, app.solana.historyAccounts(wallet, stored))
            if (terminal) completed += stream.stream
            if (page.blocked) break
        }
        finished = finished || app.solana.streams(wallet).all { it.stream in completed }
        app.solana.snapshot(wallet).maxOfOrNull { it.slot }?.let { snapshotSlot ->
            val open = SolanaBalances.openAccounts(wallet, SolanaBalances.at(stored, snapshotSlot, app.solana.rewards(wallet)))
            val targets = app.solana.snapshotTargets(wallet)
            if (!targets.containsAll(open)) app.solana.saveSnapshotTargets(wallet, (targets + open).distinct())
        }
        val hasStakes = stored.any { tx -> tx.instructions.any { it.program == "stake" } }
        if (hasStakes && requests + 2 <= maxRequests) {
            val epoch = Helius.parseEpoch(call(Helius.epochInfoBody()))
            val schedule = app.solana.epochSchedule() ?: Helius.parseEpochSchedule(call(Helius.epochScheduleBody()))
            app.solana.saveEpochSchedule(schedule)
            val required = SolanaStakeRewards.ownedEpochs(wallet, stored, schedule, target)
            val known = app.solana.rewards(wallet).associateBy { it.stakeAccount to it.epoch }
            for ((stake, e) in required - known.keys) {
                app.solana.saveReward(wallet, SolanaStakeReward(stake, e, SolanaRewardState.TEMPORARILY_UNAVAILABLE))
            }
            // One request reads every stake account's reward for an epoch, and rewards paid in the same block share
            // one block-time request. Keep the repository's least-attempted order so unavailable old epochs
            // do not prevent newer rewards from being read.
            val dueEpochs =
                app.solana
                    .pendingRewards(wallet)
                    .filter { it.stakeAccount to it.epoch in required }
                    .groupBy { it.epoch }
                    .entries
                    .take(MAX_REWARD_EPOCHS)
            val blockTimes = mutableMapOf<Long, Long?>()
            for ((rewardEpoch, rewards) in dueEpochs) {
                if (requests >= maxRequests) break
                val unread = rewards.filter { it.state != SolanaRewardState.RECORDED }
                val read =
                    unread.chunked(Helius.ACCOUNT_BATCH).flatMap { batch ->
                        if (requests >= maxRequests) return@flatMap batch
                        try {
                            Helius.parseRewards(
                                call(Helius.inflationRewardBody(batch.map { it.stakeAccount }, rewardEpoch)),
                                batch.map { it.stakeAccount },
                                rewardEpoch,
                                epoch,
                            )
                        } catch (cancelled: RefreshCancelled) {
                            throw cancelled
                        } catch (failure: HeliusRpcException) {
                            val state =
                                if (failure.code in setOf(-32001, -32004, -32007, -32009, -32011)) {
                                    SolanaRewardState.HISTORY_UNAVAILABLE
                                } else {
                                    SolanaRewardState.TEMPORARILY_UNAVAILABLE
                                }
                            batch.map { it.copy(state = state) }
                        } catch (_: Exception) {
                            batch.map { it.copy(state = SolanaRewardState.TEMPORARILY_UNAVAILABLE) }
                        }
                    }
                for (found in rewards.filter { it.state == SolanaRewardState.RECORDED } + read) {
                    var result = found
                    val effectiveSlot = result.effectiveSlot
                    if (result.state == SolanaRewardState.RECORDED && effectiveSlot != null) {
                        val time =
                            if (effectiveSlot in blockTimes) {
                                blockTimes[effectiveSlot]
                            } else if (requests < maxRequests) {
                                try {
                                    Helius.parseBlockTime(call(Helius.blockTimeBody(effectiveSlot)))
                                } catch (cancelled: RefreshCancelled) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    null
                                }.also { blockTimes[effectiveSlot] = it }
                            } else {
                                null
                            }
                        result = result.copy(blockTimeMillis = time)
                    }
                    app.solana.saveReward(wallet, result)
                }
            }
            replay = app.solana.project(account, wallet, stored)
        }
        // Activities without a block time wait for it; the block's time is asked for, a few slots per refresh.
        // Each lookup stands alone: a found time is saved at once, and a slot that fails or has no time yet is asked
        // after the others next refresh, so one bad slot cannot hold back the rest.
        val due = app.solana.blockTimeOrder(replay.undatedSlots).take(minOf(MAX_BLOCK_TIMES, maxRequests - requests))
        var recovered = false
        due.forEach { slot ->
            val time =
                try {
                    Helius.parseBlockTime(call(Helius.blockTimeBody(slot)))
                } catch (cancelled: RefreshCancelled) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
            if (time == null) {
                app.solana.recordBlockTimeAttempt(slot)
            } else {
                app.solana.saveBlockTime(slot, time)
                recovered = true
            }
        }
        if (recovered) replay = app.solana.project(account, wallet, stored)
        app.solana.checkBalances(wallet, stored, replay)
        app.solana.recordSuccess(wallet, stored, replay)
        return finished
    }

    private class BudgetUsed : IllegalStateException("Request budget used")

    /** Reverse signature pages use block signatures for authoritative intra-slot positions. */
    private fun fallbackPage(
        stream: SolanaStream,
        remaining: Int,
        call: (String) -> String,
        saveUnprojected: (JsonObject) -> Unit,
    ): SolanaHistoryPage {
        val signatures =
            Helius.parseSignatures(
                call(Helius.signaturesBody(stream.stream.removePrefix("mint:"), stream.cursor, stream.fallbackUntil)),
            )
        val entries = mutableListOf<JsonObject>()
        val orders = mutableMapOf<Long, List<String>>()
        var spent = 1
        var cursor = stream.cursor
        for ((signature, slot) in signatures) {
            if (slot > requireNotNull(stream.targetSlot)) {
                cursor = signature
                continue
            }
            if (spent + 2 > remaining) {
                if (cursor == null) throw BudgetUsed()
                return SolanaHistoryPage(entries, cursor)
            }
            val raw = Helius.parseTransaction(call(Helius.transactionBody(signature)))
            val position = SolanaTransaction.positionOf(raw)
            require(position.signature == signature && position.slot == slot) { "Helius returned a different transaction" }
            spent++
            if (slot !in orders) {
                orders[slot] =
                    try {
                        Helius.parseBlockSignatures(call(Helius.blockBody(slot)))
                    } catch (_: HeliusRpcException) {
                        emptyList()
                    }
                spent++
            }
            val index = orders.getValue(slot).indexOf(signature)
            if (index < 0) {
                saveUnprojected(raw)
                return SolanaHistoryPage(entries, cursor, blocked = true)
            }
            entries += JsonObject(raw + ("transactionIndex" to JsonPrimitive(index)))
            cursor = signature
        }
        return SolanaHistoryPage(entries, if (signatures.size < Helius.PAGE_SIZE) null else cursor)
    }

    /**
     * Classifies mints [wallet] holds in [transactions] that are not classified yet, each asked at most once per refresh.
     * Classification is best effort: without it a mint is tracked as fungible and asked about next refresh.
     */
    private fun classify(
        app: PortfolioApplication,
        wallet: String,
        transactions: List<SolanaTransaction>,
        asked: MutableSet<String>,
        call: (String) -> String,
    ) {
        val known = app.solana.mints().keys
        val mints =
            transactions
                .flatMap { it.preTokens + it.postTokens }
                .filter { (it.owner == null || it.owner == wallet) && it.mint !in SolanaIds.WRAPPED_SOL_MINTS }
                .map { it.mint }
                .distinct()
                .filter { it !in known && it !in asked }
        if (mints.isEmpty()) return
        mints.chunked(Helius.ASSET_BATCH).forEach { batch ->
            asked += batch
            try {
                app.solana.saveMints(Helius.parseAssets(call(Helius.assetsBody(batch)), batch))
            } catch (cancelled: RefreshCancelled) {
                throw cancelled
            } catch (_: Exception) {
                // Left unclassified; asked again next refresh.
            }
        }
    }

    companion object {
        /** Requests per address and refresh, about 1,000 Helius credits at most. */
        const val MAX_REQUESTS = 100

        /** Block times asked for per address and refresh. */
        const val MAX_BLOCK_TIMES = 20

        /** Epochs of staking rewards read per address and refresh, one request each plus block times. */
        const val MAX_REWARD_EPOCHS = 30
    }
}
