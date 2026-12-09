package io.valroot.core.solana

import io.valroot.core.application.AppContext
import io.valroot.core.application.AppService
import io.valroot.core.ledger.Activity
import io.valroot.core.ledger.ActivityStatus
import io.valroot.core.market.AssetDefinition
import io.valroot.core.market.AssetIdentity
import io.valroot.core.market.AssetKind
import io.valroot.core.market.AssetMetadata
import io.valroot.core.model.AccountId
import io.valroot.core.model.ActivityId
import io.valroot.core.model.SourceRecordId
import io.valroot.core.storage.RawObservation
import io.valroot.core.storage.sha256
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.time.Instant

/**
 * Solana addresses: the Helius key and consent, raw-first history with ordered replay, mint classification, coverage
 * and balance checks.
 *
 * Every transaction is stored raw before anything is derived from it. Activities are a deterministic replay of a
 * wallet's stored transactions in chain order ([SolanaDecoder.replay]); a page's raw records, its stream cursor and the
 * activities it changes commit together, so an interrupted refresh resumes from the last committed page.
 */
class SolanaService internal constructor(
    ctx: AppContext,
) : AppService(ctx) {
    private val repository get() = solanaRepository

    /** The Helius API key for Solana history; a device setting, not part of backups. */
    fun heliusApiKey(): String? = secrets.get("helius_api_key")

    fun setHeliusApiKey(key: String?) {
        val trimmed = key?.trim()?.takeIf { it.isNotEmpty() }
        require(trimmed == null || trimmed.matches(Regex("[A-Za-z0-9-]{20,100}"))) { "That does not look like a Helius API key" }
        secrets.put("helius_api_key", trimmed)
    }

    /** Solana addresses are sent to Helius only after this consent. */
    fun consent(): Boolean = setting("solana_consent") == "true"

    fun setConsent(accepted: Boolean) = putSetting("solana_consent", accepted.toString())

    /** Enabled Solana address targets with their accounts. */
    fun targets(): List<Pair<AccountId, String>> =
        ownership
            .load()
            .targets
            .filter { it.enabled && it.identity.networkId == SolanaIds.NETWORK_ID && it.identity.kind == "address" }
            .map { it.accountId to it.identity.canonicalKey }

    fun state(address: String): SolanaWalletState = repository.state(address)

    fun stream(
        wallet: String,
        stream: String = wallet,
    ): SolanaStream = repository.stream(wallet, stream)

    fun scheduledStreams(wallet: String): List<SolanaStream> = repository.scheduledStreams(wallet)

    fun served(
        wallet: String,
        stream: String,
    ) = db.transaction { repository.served(wallet, stream) }

    fun streams(wallet: String): List<SolanaStream> = repository.streams(wallet)

    fun saveStream(stream: SolanaStream) = db.transaction { repository.saveStream(stream) }

    fun registerStreams(
        wallet: String,
        addresses: Collection<String>,
    ) = db.transaction {
        (listOf(wallet) + addresses).distinct().forEach { repository.saveStream(repository.stream(wallet, it)) }
    }

    fun pendingRewards(wallet: String): List<SolanaStakeReward> = repository.pendingRewards(wallet)

    fun rewards(wallet: String): List<SolanaStakeReward> = repository.rewards(wallet)

    fun saveReward(
        wallet: String,
        reward: SolanaStakeReward,
    ) = db.transaction {
        if (reward.state == SolanaRewardState.RECORDED) {
            val id = rewardSource(reward).value
            val payload =
                buildJsonObject {
                    put("stakeAccount", reward.stakeAccount)
                    put("epoch", reward.epoch)
                    put("amount", reward.amount.toString())
                    put("effectiveSlot", reward.effectiveSlot)
                    put("blockTimeMillis", reward.blockTimeMillis)
                }.toString()
            store.ingestInTransaction(
                RawObservation(
                    id,
                    SolanaIds.NETWORK_ID.value,
                    "${reward.stakeAccount}:${reward.epoch}",
                    SolanaIds.NETWORK_ID.value,
                    "helius",
                    Instant.fromEpochMilliseconds(now()).toString(),
                    payload,
                    "helius-reward-1",
                    sha256(payload),
                    "staking",
                ),
            )
        }
        repository.saveReward(wallet, reward)
    }

    private fun rewardSource(reward: SolanaStakeReward) = SourceRecordId("solana:reward:${reward.stakeAccount}:${reward.epoch}")

    fun epochSchedule(): SolanaEpochSchedule? = repository.epochSchedule()

    fun saveEpochSchedule(schedule: SolanaEpochSchedule) = db.transaction { repository.saveEpochSchedule(schedule) }

    fun snapshotTargets(wallet: String): List<String> = repository.snapshotTargets(wallet)

    fun saveSnapshotTargets(
        wallet: String,
        addresses: List<String>,
    ) = db.transaction { repository.saveSnapshotTargets(wallet, addresses) }

    fun stakeAccounts(wallet: String): Map<String, SolanaStakeAccount> =
        SolanaBalances.at(transactions(wallet), Long.MAX_VALUE).ownership.stakeAccounts +
            snapshot(wallet).flatMap { it.accounts.entries }.mapNotNull { (address, chain) -> chain?.stake?.let { address to it } }.toMap()

    /** Starts history again from the provider; stored transactions stay and are deduplicated by signature. */
    fun restartHistory(wallet: String) =
        db.transaction {
            repository.restartStreams(wallet)
            repository.clearSnapshot(wallet)
        }

    /** The stored transactions of [wallet], parsed, in chain order. */
    fun transactions(wallet: String): List<SolanaTransaction> =
        repository.payloads(wallet).map(SolanaTransaction::parse).sortedWith(SolanaDecoder.CHAIN_ORDER)

    /** Classified mints: NFTs are left out of activities, unknown mints are tracked as fungible and asked about again. */
    fun mints(): Map<String, SolanaMintInfo> = repository.mints()

    fun saveMints(infos: List<SolanaMintInfo>) = db.transaction { repository.saveMints(infos, now()) }

    /**
     * Stores one history page of [stream] raw, moves the stream's cursor (and watermark, when the page ends the scan),
     * and projects [wallet]'s activities, all in one database transaction. [stored] are the wallet's transactions
     * already stored, in chain order; [previous] is the replay of them, continued when the page only adds later ones.
     * Returns the wallet's transactions with the page's and the new replay.
     */
    fun applyPage(
        account: AccountId,
        wallet: String,
        stream: SolanaStream,
        entries: List<JsonObject>,
        stored: List<SolanaTransaction>,
        previous: SolanaDecoder.Replay?,
    ): Pair<List<SolanaTransaction>, SolanaDecoder.Replay> {
        requireTarget(account, wallet)
        val retrieved = Instant.fromEpochMilliseconds(now()).toString()
        val kept = stored.associateBy { it.signature }.toMutableMap()
        val added = mutableListOf<SolanaTransaction>()
        var replaced = false
        lateinit var replay: SolanaDecoder.Replay
        db.transaction {
            entries.forEach { entry ->
                val parsed =
                    try {
                        SolanaTransaction.parse(entry)
                    } catch (unsupported: UnsupportedSolanaTransaction) {
                        unsupported
                    }
                val transaction = parsed as? SolanaTransaction
                val position =
                    transaction?.let { SolanaPosition(it.signature, it.slot, it.index) }
                        ?: (parsed as UnsupportedSolanaTransaction).position
                val (record, checksum) = ingestRaw(entry, position.signature, retrieved)
                val mint = stream.stream.takeIf { it.startsWith(MINT_STREAM_PREFIX) }?.removePrefix(MINT_STREAM_PREFIX)
                val associate = mint == null || transaction == null || SolanaMintFeeHistory.isEvidence(mint, transaction)
                val better =
                    repository.index(
                        wallet,
                        position,
                        record.value,
                        checksum,
                        transaction?.quality ?: UNSUPPORTED_QUALITY,
                        (parsed as? UnsupportedSolanaTransaction)?.version,
                        associate = associate,
                    )
                if (transaction == null || !associate) return@forEach
                when {
                    position.signature !in kept -> {
                        val indexed = repository.payload(position.signature)?.let(SolanaTransaction::parse) ?: transaction
                        kept[position.signature] = indexed
                        added += indexed
                    }
                    better -> {
                        // A more complete response for a stored signature, such as one with its position: replay again.
                        kept[position.signature] = transaction
                        replaced = true
                    }
                }
            }
            repository.saveStream(stream)
            val all = kept.values.sortedWith(SolanaDecoder.CHAIN_ORDER)
            replay =
                projectInTransaction(
                    account,
                    wallet,
                    all,
                    if (replaced ||
                        stream.stream.startsWith(MINT_STREAM_PREFIX)
                    ) {
                        null
                    } else {
                        previous?.let { it to added }
                    },
                )
        }
        invalidate()
        return kept.values.sortedWith(SolanaDecoder.CHAIN_ORDER) to replay
    }

    /** Retains a finalized fallback response while its place in the block is still being recovered. */
    fun saveUnprojectedRaw(
        wallet: String,
        entry: JsonObject,
    ) {
        requireTarget(targets().first { it.second == wallet }.first, wallet)
        val signature = SolanaTransaction.positionOf(entry).signature
        db.transaction { ingestRaw(entry, signature, Instant.fromEpochMilliseconds(now()).toString()) }
    }

    private fun ingestRaw(
        entry: JsonObject,
        signature: String,
        retrieved: String,
    ): Pair<SourceRecordId, String> {
        val payload = entry.toString()
        val checksum = sha256(payload)
        val id = "${SolanaIds.TRANSACTION_PREFIX}$signature"
        val context =
            db
                .query(
                    "SELECT context FROM raw_observations WHERE record_id=? AND checksum=? AND source_id='helius' AND retrieved_at=?",
                    listOf(id, checksum, retrieved),
                ).singleOrNull()
                ?.single() ?: "finalized"
        val record =
            store.ingestInTransaction(
                RawObservation(
                    id,
                    SolanaIds.NETWORK_ID.value,
                    signature,
                    SolanaIds.NETWORK_ID.value,
                    "helius",
                    retrieved,
                    payload,
                    PAYLOAD_VERSION,
                    checksum,
                    context,
                ),
            )
        return record to checksum
    }

    /** Saves a block time recovered for a slot whose transactions had none; activities are re-projected next. */
    fun saveBlockTime(
        slot: Long,
        timeMillis: Long,
    ) = db.transaction { repository.saveBlockTime(slot, timeMillis) }

    /** Records a block-time lookup that failed or found no time, so the slot is asked after the others next time. */
    fun recordBlockTimeAttempt(slot: Long) = db.transaction { repository.recordBlockTimeAttempt(slot) }

    /** [slots] in the order to ask for their block times: fewest failed lookups first, then oldest. */
    fun blockTimeOrder(slots: Collection<Long>): List<Long> {
        val attempts = repository.blockTimeAttempts()
        return slots.sortedWith(compareBy({ attempts[it] ?: 0 }, { it }))
    }

    /** Replays every stored transaction of [wallet] and saves the activities that changed; obsolete ones are superseded. */
    fun project(
        account: AccountId,
        wallet: String,
        stored: List<SolanaTransaction> = transactions(wallet),
    ): SolanaDecoder.Replay {
        requireTarget(account, wallet)
        lateinit var replay: SolanaDecoder.Replay
        db.transaction { replay = projectInTransaction(account, wallet, stored, null) }
        invalidate()
        return replay
    }

    /** Rebuilds disputed wallet activities from accepted transactions and reward observations. */
    internal fun rebuildDeviceSyncHistory(ids: Set<ActivityId>): Set<ActivityId> =
        buildSet {
            val wallets = ownership.load().targets.filter { it.identity.networkId == SolanaIds.NETWORK_ID && it.identity.kind == "address" }
            wallets.forEach { target ->
                val wallet = target.identity.canonicalKey
                val wanted = ids.filterTo(mutableSetOf()) { it.value.endsWith(":$wallet") }
                if (wanted.isEmpty()) return@forEach
                val replay = db.transaction { projectInTransaction(target.accountId, wallet, transactions(wallet), null, wanted) }
                addAll(replay.activities.map { it.id }.filter { it in wanted })
            }
        }

    /**
     * Replays [all] for [wallet], continuing [resume] (a replay and the transactions added after it) when possible.
     * A full replay supersedes the wallet's transaction activities it no longer produces, except those at or after a
     * deferred slot, which are not projected yet.
     */
    private fun projectInTransaction(
        account: AccountId,
        wallet: String,
        all: List<SolanaTransaction>,
        resume: Pair<SolanaDecoder.Replay, List<SolanaTransaction>>?,
        syncActivities: Set<ActivityId>? = null,
    ): SolanaDecoder.Replay {
        val sources = mutableMapOf<String, SourceRecordId>()

        fun source(transaction: SolanaTransaction) =
            sources.getOrPut(transaction.signature) { SourceRecordId("${SolanaIds.TRANSACTION_PREFIX}${transaction.signature}") }
        val nfts = repository.mints().filterValues { it.kind == SolanaMintKind.NFT }.keys
        val times = repository.blockTimes()
        val streams = repository.streams(wallet)
        val certifiedMints =
            streams
                .mapNotNull { stream ->
                    if (!stream.stream.startsWith(MINT_STREAM_PREFIX)) return@mapNotNull null
                    stream.scannedThrough?.let { stream.stream.removePrefix(MINT_STREAM_PREFIX) to it }
                }.toMap()
        val schedule = epochSchedule()
        val fees = SolanaMintFeeHistory.build(all, certifiedMints, schedule)
        val unsupportedSlot = repository.firstUnsupportedSlot(wallet)
        val rewardsThrough =
            minOf(
                streams.filterNot { it.stream.startsWith(MINT_STREAM_PREFIX) }.minOfOrNull { it.scannedThrough ?: -1 } ?: -1,
                unsupportedSlot?.minus(1) ?: Long.MAX_VALUE,
            )
        val rewards = repository.rewards(wallet).filter { it.settled && (it.effectiveSlot ?: Long.MAX_VALUE) <= rewardsThrough }
        val evidence =
            SolanaReplayCheckpoints.Evidence(
                nfts,
                times,
                "$schedule:${certifiedMints.toList().sortedBy { it.first }}",
                rewards,
            )
        val available = if (unsupportedSlot == null) all else all.takeWhile { it.slot < unsupportedSlot }
        val memory =
            resume
                ?.takeIf { (replay, added) ->
                    unsupportedSlot == null &&
                        rewards.isEmpty() &&
                        certifiedMints.isEmpty() &&
                        SolanaDecoder.canContinue(replay, added, nfts, times)
                }
        val existing = if (memory == null && syncActivities == null) currentActivities(wallet) else emptyList()
        val checkpoint =
            if (memory == null && syncActivities == null) solanaCheckpoints.restore(wallet, available, evidence, existing) else null
        val prefix = memory?.first ?: checkpoint
        val suffix = memory?.second ?: available.filter { it.slot > (prefix?.last?.slot ?: -1) }
        val projected =
            SolanaDecoder.replay(
                wallet,
                account,
                suffix,
                nfts,
                prefix,
                times,
                fees,
                rewards = rewards.filter { (it.effectiveSlot ?: -1) > (prefix?.last?.slot ?: -1) },
                rewardSource = ::rewardSource,
                source = ::source,
            )
        val replay =
            if (unsupportedSlot != null && projected.deferredFromSlot == null) {
                projected.copy(deferredFromSlot = unsupportedSlot)
            } else {
                projected
            }
        if (syncActivities != null) {
            replay.activities.filter { it.id in syncActivities }.forEach { activity ->
                if (activities.currentById(activity.id) != activity) activities.saveInTransaction(activity)
            }
            return replay
        }
        val fresh = replay.activities.drop(prefix?.activities?.size ?: 0)
        registerAssets(all, replay)
        fresh.forEach { activity -> if (activities.currentById(activity.id) != activity) activities.saveInTransaction(activity) }
        if (memory == null) {
            val ids = replay.activities.mapTo(mutableSetOf()) { it.id }
            val deferred = replay.deferredFromSlot
            existing
                .filter { it.id !in ids }
                .filter { it.status == ActivityStatus.CONFIRMED || it.status == ActivityStatus.PENDING }
                .filter { deferred == null || slotOf(it.orderingKey) < deferred }
                .filter { slotOf(it.orderingKey) !in replay.undatedSlots }
                .forEach { activities.saveInTransaction(it.copy(status = ActivityStatus.SUPERSEDED)) }
        }
        if (memory == null || suffix.isNotEmpty()) solanaCheckpoints.save(wallet, available, replay, evidence)
        recordValuationCoverage(account, wallet, all, replay, times)
        return replay
    }

    private fun currentActivities(wallet: String): List<Activity> =
        db
            .query(
                "SELECT DISTINCT id FROM ledger_activities WHERE id LIKE 'solana:mainnet:%' AND substr(id,-length(?))=?",
                listOf(":$wallet", ":$wallet"),
            ).mapNotNull {
                activities.currentById(
                    io.valroot.core.model
                        .ActivityId(requireNotNull(it.single())),
                )
            }.filter { it.status == ActivityStatus.CONFIRMED || it.status == ActivityStatus.PENDING }

    private fun recordValuationCoverage(
        account: AccountId,
        wallet: String,
        transactions: List<SolanaTransaction>,
        replay: SolanaDecoder.Replay,
        times: Map<Long, Long>,
    ) {
        val bySignature = transactions.associateBy { it.signature }
        val bySlot = transactions.groupBy { it.slot }
        val gaps =
            buildList {
                replay.gaps.forEach { gap ->
                    val tx = bySignature[gap.signature]
                    add(SolanaCoverageGap(gap.asset, tx?.blockTimeMillis ?: tx?.let { times[it.slot] }, tokensOnly = true))
                }
                val unknownSlots = replay.undatedSlots + listOfNotNull(replay.deferredFromSlot)
                unknownSlots.forEach { slot ->
                    add(SolanaCoverageGap(null, times[slot] ?: bySlot[slot]?.firstNotNullOfOrNull { it.blockTimeMillis }))
                }
                unresolvedRewards(wallet, transactions, observedThrough(wallet, transactions)).forEach { reward ->
                    val slot = reward.effectiveSlot ?: epochSchedule()?.firstSlotOf(reward.epoch + 1)
                    val before =
                        slot?.let { boundary ->
                            times[boundary] ?: transactions.asReversed().firstNotNullOfOrNull { tx ->
                                tx.blockTimeMillis?.takeIf { tx.slot <= boundary }
                            }
                        }
                    add(SolanaCoverageGap(SolanaIds.NATIVE, reward.blockTimeMillis ?: before))
                }
            }
        solanaCoverage.replaceInTransaction(account, gaps)
    }

    private fun slotOf(orderingKey: String): Long = orderingKey.split(':').getOrNull(1)?.toLongOrNull() ?: Long.MAX_VALUE

    /** Registers SOL and every token the replay moves, with decimals from the node and names from mint metadata. */
    private fun registerAssets(
        transactions: List<SolanaTransaction>,
        replay: SolanaDecoder.Replay,
    ) {
        val known = market.assetIds().toSet()
        val used =
            replay.activities
                .flatMap { it.movements }
                .map { it.amount.assetId }
                .toSet()
        if (SolanaIds.NATIVE in used && SolanaIds.NATIVE !in known) {
            market.registerAssetInTransaction(
                AssetDefinition(SolanaIds.NATIVE, AssetIdentity(AssetKind.NATIVE, SolanaIds.NETWORK_ID, "native")),
                AssetMetadata("SOL", "Solana", SolanaIds.NATIVE_DECIMALS, 0),
            )
        }
        if (SolanaIds.NATIVE in used && assetLinks.coinOf(SolanaIds.NATIVE) == null) assetLinks.link(SolanaIds.NATIVE, "solana")
        val missing = used.filter { it !in known }.mapNotNull { asset -> SolanaIds.mintOf(asset)?.let { asset to it } }
        if (missing.isEmpty()) return
        val decimals =
            transactions
                .flatMap { it.preTokens + it.postTokens }
                .associate { it.mint to it.decimals }
        val infos = repository.mints()
        missing.forEach { (asset, mint) ->
            val info = infos[mint]
            val short = "${mint.take(4)}…${mint.takeLast(4)}"
            market.registerAssetInTransaction(
                AssetDefinition(asset, AssetIdentity(AssetKind.TOKEN, SolanaIds.NETWORK_ID, mint)),
                AssetMetadata(info?.symbol ?: short, info?.name ?: "Solana token $short", decimals[mint] ?: 0, 0),
            )
        }
    }

    /** Every account ever identified as owned, including accounts closed or re-authorized later. */
    fun historyAccounts(
        wallet: String,
        stored: List<SolanaTransaction>,
    ): Set<String> {
        val addresses = mutableSetOf<String>()
        var ownership = SolanaOwnership()
        stored.sortedWith(SolanaDecoder.CHAIN_ORDER).forEach { transaction ->
            (transaction.preTokens + transaction.postTokens).filter { it.owner == wallet }.forEach {
                addresses +=
                    transaction.accounts[it.accountIndex]
            }
            ownership = ownership.after(transaction)
            addresses += ownership.tokenAccounts.filterValues { it.owner == wallet }.keys
            addresses += ownership.stakeAccounts.filterValues { it.withdrawer == wallet || it.staker == wallet }.keys
        }
        return addresses
    }

    /** The account of every open token account [wallet] owns as of the latest stored history. */
    fun openAccounts(
        wallet: String,
        stored: List<SolanaTransaction>,
    ): List<String> = SolanaBalances.openAccounts(wallet, SolanaBalances.at(stored, Long.MAX_VALUE, repository.rewards(wallet)))

    fun saveSnapshot(
        wallet: String,
        batches: List<SolanaAccountBatch>,
    ) = db.transaction { repository.saveSnapshot(wallet, batches) }

    fun snapshot(wallet: String): List<SolanaAccountBatch> = repository.snapshot(wallet)

    /**
     * Compares the saved snapshot with stored history, each batch at its own slot, and the replayed activities with the
     * accounts they come from at the latest batch's slot. The check stays pending while any
     * stream has not been read through a batch's slot; a finished check clears the snapshot so the next refresh takes
     * a new one. Returns the recorded state.
     */
    fun checkBalances(
        wallet: String,
        stored: List<SolanaTransaction>,
        replay: SolanaDecoder.Replay,
        streams: List<SolanaStream> = repository.streams(wallet),
    ): SolanaWalletState {
        val batches = repository.snapshot(wallet)
        val current = repository.state(wallet)
        if (batches.isEmpty()) return current
        val accountStreams = streams.filterNot { it.stream.startsWith(MINT_STREAM_PREFIX) }
        val readThrough = accountStreams.minOfOrNull { it.scannedThrough ?: -1 } ?: -1
        val latest = batches.maxOf { it.slot }
        // History must be both read and projected through the snapshot: a replay stopped at an unordered slot, an
        // activity waiting for its block time, or a stored transaction this parser cannot read would compare a partial
        // ledger. The snapshot is kept until they are resolved.
        val captured = batches.flatMap { it.accounts.keys }.toSet().containsAll(repository.snapshotTargets(wallet))
        val untracedStake =
            batches.any { batch ->
                val owned = batch.accounts.filterValues { it?.stake?.withdrawer == wallet }.keys
                owned.isNotEmpty() &&
                    !SolanaBalances
                        .at(stored, batch.slot)
                        .ownership.stakeAccounts.keys
                        .containsAll(owned)
            }
        val rewards = repository.rewards(wallet)
        val rewardsSettled = !needsRewardSchedule(wallet, stored, latest) && unresolvedRewards(wallet, stored, latest).isEmpty()
        val projected =
            (replay.deferredFromSlot?.let { it > latest } ?: true) &&
                replay.undatedSlots.none { it <= latest } &&
                (repository.firstUnsupportedSlot(wallet)?.let { it > latest } ?: true)
        var balanceGaps: List<SolanaCoverageGap>? = null
        val state =
            if (accountStreams.isEmpty() || latest > readThrough || !projected || !captured || untracedStake || !rewardsSettled) {
                current.copy(balanceState = PENDING)
            } else {
                // Each batch against history at its own slot, then the ledger against the accounts at the latest one.
                val differences =
                    batches.flatMap {
                        SolanaBalances.differences(wallet, it, SolanaBalances.at(stored, it.slot, rewards), replay.ignoredMints)
                    } +
                        SolanaBalances.unexplained(
                            wallet,
                            SolanaBalances.at(stored, latest, rewards),
                            replay.activities.filter { slotOf(it.orderingKey) <= latest },
                            replay.ignoredMints,
                        )
                balanceGaps = differences.map { SolanaCoverageGap(it.asset, null) }.distinct()
                current.copy(
                    balanceState =
                        when {
                            differences.isNotEmpty() -> DIFFERENT
                            replay.gaps.isNotEmpty() -> INCOMPLETE
                            else -> MATCHED
                        },
                    balanceDifference = differences.take(MAX_DIFFERENCES).joinToString("; ") { it.detail }.ifEmpty { null },
                )
            }
        val account = targets().firstOrNull { it.second == wallet }?.first
        db.transaction {
            repository.saveState(state)
            if (account != null) balanceGaps?.let { solanaCoverage.replaceInTransaction(account, it, balanceCheck = true) }
            if (state.balanceState != PENDING) repository.clearSnapshot(wallet)
        }
        return state
    }

    private fun needsRewardSchedule(
        wallet: String,
        transactions: List<SolanaTransaction>,
        through: Long,
    ): Boolean {
        if (epochSchedule() != null) return false
        var stakes = emptyMap<String, SolanaStakeAccount>()
        for (transaction in transactions) {
            if (transaction.slot > through) break
            stakes = SolanaStakes.after(stakes, transaction)
            if (stakes.values.any { it.withdrawer == wallet }) return true
        }
        return false
    }

    private fun observedThrough(
        wallet: String,
        stored: List<SolanaTransaction>,
    ): Long =
        maxOf(
            stored.lastOrNull()?.slot ?: -1,
            repository.snapshot(wallet).maxOfOrNull { it.slot } ?: -1,
            repository
                .streams(wallet)
                .filterNot { it.stream.startsWith(MINT_STREAM_PREFIX) }
                .mapNotNull { it.scannedThrough }
                .maxOrNull()
                ?: -1,
        )

    private fun unresolvedRewards(
        wallet: String,
        stored: List<SolanaTransaction>,
        through: Long,
    ): List<SolanaStakeReward> {
        val schedule = epochSchedule() ?: return emptyList()
        val known = repository.rewards(wallet).associateBy { it.stakeAccount to it.epoch }
        return SolanaStakeRewards.ownedEpochs(wallet, stored, schedule, through).mapNotNull { key ->
            val reward = known[key] ?: SolanaStakeReward(key.first, key.second, SolanaRewardState.TEMPORARILY_UNAVAILABLE)
            reward.takeUnless { it.settled || (it.effectiveSlot ?: -1) > through }
        }
    }

    /** Records a finished refresh of [wallet] with what its replay could not determine. */
    fun recordSuccess(
        wallet: String,
        stored: List<SolanaTransaction>,
        replay: SolanaDecoder.Replay,
    ) {
        val mints = repository.mints()
        val held =
            replay.activities
                .flatMap { it.movements }
                .mapNotNull { SolanaIds.mintOf(it.amount.assetId) }
                .toSet()
        val touched = stored.flatMap { it.preTokens + it.postTokens }.filter { it.owner == wallet }.mapTo(mutableSetOf()) { it.mint }
        val gaps = replay.gaps.groupBy { it.reason }
        val pendingRewards = unresolvedRewards(wallet, stored, observedThrough(wallet, stored))

        fun tokens(reason: SolanaGapReason) =
            gaps[reason]
                .orEmpty()
                .mapNotNull { it.asset }
                .distinct()
                .size

        fun plural(
            count: Int,
            noun: String,
        ) = "$count $noun${if (count == 1) "" else "s"}"
        val notes =
            listOfNotNull(
                gaps[SolanaGapReason.TOKEN_BALANCES_UNAVAILABLE]?.let {
                    "${plural(it.size, "transaction")} without recorded token balances; their token changes are not counted"
                },
                tokens(SolanaGapReason.TRANSFER_FEE_UNKNOWN).takeIf { it > 0 }?.let {
                    "${plural(it, "token")} with transfer fees that could not be determined"
                },
                tokens(SolanaGapReason.UNSUPPORTED_EXTENSION).takeIf { it > 0 }?.let {
                    "${plural(it, "token")} using features Valroot does not interpret"
                },
                touched.count { mints[it]?.kind == SolanaMintKind.NFT }.takeIf { it > 0 }?.let {
                    "${plural(it, "NFT")} not tracked"
                },
                held.count { it !in mints }.takeIf { it > 0 }?.let { "${plural(it, "token")} not yet classified" },
                replay.deferredFromSlot?.let { "History from slot $it waits until its transaction order is known" },
                replay.undatedSlots.size
                    .takeIf { it > 0 }
                    ?.let { "${plural(it, "transaction")} waiting for its block time" },
                repository.unsupportedCount(wallet).takeIf { it > 0 }?.let {
                    "${plural(it, "transaction")} in a format Valroot cannot read yet; their changes are not counted"
                },
                pendingRewards.count { it.state == SolanaRewardState.HISTORY_UNAVAILABLE }.takeIf { it > 0 }?.let {
                    "Staking reward history is unavailable for $it stake-account epochs"
                },
                pendingRewards
                    .count { it.state != SolanaRewardState.HISTORY_UNAVAILABLE }
                    .takeIf { it > 0 }
                    ?.let {
                        "Waiting for staking reward evidence for $it stake-account epochs"
                    },
            )
        db.transaction {
            repository.saveState(
                repository
                    .state(
                        wallet,
                    ).copy(lastSuccessMillis = now(), error = null, coverage = notes.joinToString(". ").ifEmpty { null }),
            )
        }
    }

    fun recordError(
        wallet: String,
        message: String,
    ) = db.transaction { repository.saveState(repository.state(wallet).copy(error = message)) }

    private fun requireTarget(
        account: AccountId,
        wallet: String,
    ) {
        require(consent()) { "Solana consent required" }
        require(targets().any { it.first == account && it.second == wallet }) { "Unknown Solana address" }
    }

    companion object {
        const val PAYLOAD_VERSION = "helius-jsonParsed-1"
        internal const val MINT_STREAM_PREFIX = "mint:"
        private const val UNSUPPORTED_QUALITY = -1
        const val MATCHED = "matched"
        const val PENDING = "pending"
        const val DIFFERENT = "different"
        const val INCOMPLETE = "incomplete"
        private const val MAX_DIFFERENCES = 10
    }
}
