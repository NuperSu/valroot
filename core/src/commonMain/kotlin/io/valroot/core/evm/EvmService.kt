package io.valroot.core.evm

import io.valroot.core.application.AppContext
import io.valroot.core.application.AppService
import io.valroot.core.holdings.BalanceCoverage
import io.valroot.core.ledger.Activity
import io.valroot.core.ledger.ActivityKind
import io.valroot.core.ledger.ActivityStatus
import io.valroot.core.market.CoingeckoCatalog
import io.valroot.core.model.AccountId
import io.valroot.core.model.ActivityId
import io.valroot.core.model.AtomicAmount
import io.valroot.core.model.ExactInteger
import io.valroot.core.storage.sha256
import kotlin.time.Instant

/** EVM addresses: provider keys and consent, tracked chains, decoded history, balance checks and the token catalog. */
class EvmService internal constructor(
    ctx: AppContext,
) : AppService(ctx) {
    /**
     * Refreshes the CoinGecko chain and contract catalog when it is older than a week (two keyless requests), then links
     * held EVM assets to their coins. Needs market data consent.
     */
    fun refreshCatalog(
        transport: (url: String, apiKey: String?) -> String,
        baseUrl: String = "https://api.coingecko.com/api/v3",
    ) {
        require(app.market.consent()) { "Market data consent required" }
        val cached = marketFeeds.catalog()
        if (cached == null ||
            now() - cached.first > 7 * 86_400_000L ||
            !cached.second.hasSymbols ||
            !cached.second.hasOtherPlatforms ||
            !cached.second.currentFormat
        ) {
            val key = app.market.coingeckoApiKey()
            val platforms = CoingeckoCatalog.parsePlatforms(transport(baseUrl + CoingeckoCatalog.PLATFORMS_PATH, key))
            require(platforms.isNotEmpty()) { "CoinGecko returned no chains" }
            val coins = transport(baseUrl + CoingeckoCatalog.COINS_PATH, key)
            val catalog =
                CoingeckoCatalog(
                    platforms,
                    CoingeckoCatalog.parseContracts(coins, platforms),
                    CoingeckoCatalog.parseNatives(coins, platforms),
                    CoingeckoCatalog.parseSymbols(coins),
                )
            marketFeeds.saveCatalog(catalog, now())
        }
        linkAssets()
    }

    /** Links registered EVM native and token assets to CoinGecko coins from the cached catalog. Links never change once set. */
    fun linkAssets(): Int {
        val catalog = marketFeeds.catalog()?.second ?: return 0
        val linked = assetLinks.links()
        var count = 0
        db.transaction {
            market.assetIds().filter { it.value.startsWith("eip155:") && it !in linked }.forEach { asset ->
                val chain =
                    io.valroot.core.evm.EvmAssets
                        .chainOf(asset) ?: return@forEach
                val coin =
                    when {
                        asset.value.endsWith("/native") -> catalog.nativeCoin(chain)
                        asset.value.contains("/erc20:") -> catalog.tokenCoin(chain, asset.value.substringAfter("/erc20:"))
                        else -> null
                    }
                if (coin != null) {
                    assetLinks.link(asset, coin)
                    count++
                }
            }
        }
        return count
    }

    /** The optional 1inch API key that recovers contract payments Alchemy does not list; a device setting, not part of backups. */
    fun oneInchApiKey(): String? = secrets.get("oneinch_api_key")

    fun setOneInchApiKey(key: String?) {
        val trimmed = key?.trim()?.takeIf { it.isNotEmpty() }
        require(trimmed == null || trimmed.matches(Regex("[A-Za-z0-9_-]{16,200}"))) { "That does not look like a 1inch API key" }
        secrets.put("oneinch_api_key", trimmed)
    }

    /**
     * The optional Etherscan API key that reads HYPE contracts pay HyperEVM addresses, which Alchemy does not list; a
     * device setting, not part of backups.
     */
    fun etherscanApiKey(): String? = secrets.get("etherscan_api_key")

    fun setEtherscanApiKey(key: String?) {
        val trimmed = key?.trim()?.takeIf { it.isNotEmpty() }
        require(trimmed == null || trimmed.matches(Regex("[A-Za-z0-9]{20,64}"))) { "That does not look like an Etherscan API key" }
        secrets.put("etherscan_api_key", trimmed)
    }

    /** The Alchemy API key for EVM history; a device setting, not part of backups. */
    fun alchemyApiKey(): String? = secrets.get("alchemy_api_key")

    fun setAlchemyApiKey(key: String?) {
        val trimmed = key?.trim()?.takeIf { it.isNotEmpty() }
        require(trimmed == null || trimmed.matches(Regex("[A-Za-z0-9_-]{16,100}"))) { "That does not look like an Alchemy API key" }
        secrets.put("alchemy_api_key", trimmed)
    }

    /** EVM chains whose history Alchemy serves, named from CoinGecko's catalog when it is cached. */
    fun chainChoices(): List<io.valroot.core.market.EvmPlatform> {
        val catalog = marketFeeds.catalog()?.second
        return io.valroot.core.evm.Alchemy.NETWORKS
            .map { network ->
                catalog?.platform(network.chainId) ?: io.valroot.core.market
                    .EvmPlatform(network.slug, network.chainId, network.name, null)
            }.sortedBy { it.name.lowercase() }
    }

    /** EVM addresses are sent to Alchemy only after this consent. */
    fun consent(): Boolean = setting("evm_consent") == "true"

    fun setConsent(accepted: Boolean) = putSetting("evm_consent", accepted.toString())

    /** Enabled EVM address targets with their accounts. */
    fun targets(): List<Pair<AccountId, String>> =
        ownership
            .load()
            .targets
            .filter { it.enabled && it.identity.networkId == io.valroot.core.evm.EVM_FAMILY && it.identity.kind == "address" }
            .map { it.accountId to it.identity.canonicalKey }

    /** Authorizes public Hyperliquid account checks and spot history for this connected EVM address. */
    fun enableHyperCore(address: String) {
        val canonical = evmAddress(address)
        require(targets().any { it.second == canonical }) { "Unknown EVM address" }
        putSetting("hypercore_enabled:$canonical", "true")
    }

    /**
     * Whether Hyperliquid is checked for [address]. Connecting a wallet authorizes it; a wallet connected before that
     * asks for it with [enableHyperCore].
     */
    fun hyperCoreAuthorized(address: String): Boolean {
        val canonical = evmAddress(address)
        return setting("hypercore_enabled:$canonical") == "true" || hasHyperCoreTarget(canonical)
    }

    /** Authorized addresses remain eligible after a negative result so new HyperCore use is found later. */
    fun hyperCoreTargets(): List<Pair<AccountId, String>> =
        targets().filter { (_, address) ->
            setting("hypercore_enabled:$address") == "true" && !hasHyperCoreTarget(address)
        }

    private fun hasHyperCoreTarget(address: String): Boolean =
        ownership.load().targets.any {
            it.identity.networkId == io.valroot.core.exchange.ExchangeKind.HYPERLIQUID.network &&
                it.identity.canonicalKey.equals(address, true)
        }

    /** The check is pending until a successful answer; negative answers are checked again after seven days. */
    fun hyperCoreDiscoveryDue(address: String): Boolean {
        val canonical = evmAddress(address)
        return setting("hypercore_checked:$canonical")?.toLongOrNull()?.let { now() - it >= 7 * 86_400_000L } ?: true
    }

    /** Checks roles only; the normal Hyperliquid connector owns balances, coverage and spot history. */
    fun discoverHyperCore(
        account: AccountId? = null,
        request: (io.valroot.core.exchange.hyperliquid.HyperliquidRequest) -> String,
    ) {
        hyperCoreTargets().filter { account == null || it.first == account }.forEach { (owner, address) ->
            if (!hyperCoreDiscoveryDue(address)) return@forEach
            try {
                val role =
                    io.valroot.core.exchange.hyperliquid.Hyperliquid.parseRole(
                        request(
                            io.valroot.core.exchange.hyperliquid.Hyperliquid
                                .role(address),
                        ),
                    )
                // Recheck authorization and the target after a network call that may outlive a user edit.
                if (hyperCoreTargets().none { it.first == owner && it.second == address }) return@forEach
                when (role) {
                    io.valroot.core.exchange.hyperliquid.HyperliquidRole.USER,
                    io.valroot.core.exchange.hyperliquid.HyperliquidRole.SUB_ACCOUNT,
                    -> app.accounts.attachHyperCore(owner, address)
                    io.valroot.core.exchange.hyperliquid.HyperliquidRole.UNKNOWN -> return@forEach
                    else -> Unit
                }
                putSetting("hypercore_checked:$address", now().toString())
            } catch (cancelled: io.valroot.core.application.RefreshCancelled) {
                throw cancelled
            } catch (_: Exception) {
                // Transient failures stay pending and retry on the next refresh.
            }
        }
    }

    fun chainStates(address: String? = null): List<io.valroot.core.evm.EvmChainState> = evmChains.states(address)

    fun addChains(
        address: String,
        chains: Collection<Long>,
    ) = evmChains.addChains(
        io.valroot.core.evm
            .evmAddress(address),
        chains,
    )

    /** Whether [address] should be checked for chains it has started to use: never checked yet, or not for a week. */
    fun discoveryDue(address: String): Boolean =
        setting("evm_discovered:$address")?.toLongOrNull()?.let { now() - it >= 7 * 86_400_000L } ?: true

    fun recordDiscovery(address: String) = putSetting("evm_discovered:$address", now().toString())

    fun recordCoverage(
        address: String,
        chainId: Long,
        coverage: String?,
    ) = evmChains.recordCoverage(address, chainId, coverage)

    fun recordChainError(
        address: String,
        chainId: Long,
        message: String,
    ) = evmChains.recordError(address, chainId, message)

    /**
     * Applies the complete history of [address] on one chain in one transaction: registers the assets it uses (native
     * coins named from CoinGecko's catalog), records each transaction group as a raw provider record, saves changed
     * activities, and supersedes activities the provider no longer reports (for example after a reorganisation).
     */
    fun applyChainHistory(
        account: AccountId,
        address: String,
        chainId: Long,
        groups: List<io.valroot.core.evm.EvmTransactionGroup>,
        head: String?,
        withdrawals: List<io.valroot.core.evm.EvmWithdrawal> = emptyList(),
    ): Int {
        require(consent()) { "EVM consent required" }
        require(targets().any { it.first == account && it.second == address }) { "Unknown EVM address" }
        val retrieved = now()
        val catalog = marketFeeds.catalog()?.second
        var saved = 0
        db.transaction {
            val known = market.assetIds().toSet()
            groups.flatMap(io.valroot.core.evm.EvmDecoder::assets).distinctBy { it.definition.id }.forEach { info ->
                if (info.definition.id !in known) {
                    val metadata =
                        if (info.definition.identity.kind == io.valroot.core.market.AssetKind.NATIVE) {
                            catalog?.nativeLabel(chainId)?.let { (symbol, name) -> info.metadata.copy(symbol = symbol, name = name) }
                                ?: info.metadata.copy(symbol = "COIN", name = "Native coin (chain $chainId)")
                        } else {
                            info.metadata
                        }
                    market.registerAssetInTransaction(info.definition, metadata)
                }
            }
            val ids = mutableSetOf<ActivityId>()
            // One transaction may be read for several watched addresses at the same moment: the record and its revision
            // are shared, and each address keeps its own observation of it.
            val observer = "alchemy:$address"
            groups.forEach { group ->
                val payload = group.canonical()
                val recordId = "eip155:$chainId:${group.hash}"
                val source =
                    store.ingestInTransaction(
                        io.valroot.core.storage.RawObservation(
                            recordId,
                            "eip155:$chainId",
                            group.hash,
                            "eip155:$chainId",
                            observer,
                            Instant.fromEpochMilliseconds(retrieved).toString(),
                            payload,
                            payloadVersion(recordId, payload),
                            sha256(payload),
                            "address=$address",
                        ),
                    )
                val activity =
                    io.valroot.core.evm.EvmDecoder
                        .decode(group, address, account, source) ?: return@forEach
                ids += activity.id
                if (activities.currentById(activity.id) != activity) {
                    activities.saveInTransaction(activity)
                    saved++
                }
            }
            withdrawals.forEach { withdrawal ->
                val payload =
                    "evm-1|$chainId|withdrawal|${withdrawal.index}|${withdrawal.blockNumber}|${withdrawal.receiver}|${withdrawal.amount}"
                val source =
                    store.ingestInTransaction(
                        io.valroot.core.storage.RawObservation(
                            "eip155:$chainId:withdrawal-${withdrawal.index}",
                            "eip155:$chainId",
                            "withdrawal-${withdrawal.index}",
                            "eip155:$chainId",
                            observer,
                            Instant.fromEpochMilliseconds(retrieved).toString(),
                            payload,
                            payloadVersion("eip155:$chainId:withdrawal-${withdrawal.index}", payload),
                            sha256(payload),
                            "address=$address",
                        ),
                    )
                val activity =
                    io.valroot.core.evm.EvmDecoder
                        .decodeWithdrawal(chainId, withdrawal, address, account, source) ?: return@forEach
                ids += activity.id
                if (activities.currentById(activity.id) != activity) {
                    activities.saveInTransaction(activity)
                    saved++
                }
            }
            val prefix = "eip155:$chainId:"
            activities
                .current()
                .filter { it.id.value.startsWith(prefix) && it.id.value.endsWith(":$address") && it.id !in ids }
                .filter {
                    it.status == io.valroot.core.ledger.ActivityStatus.CONFIRMED ||
                        it.status == io.valroot.core.ledger.ActivityStatus.PENDING
                }.forEach { activities.saveInTransaction(it.copy(status = io.valroot.core.ledger.ActivityStatus.SUPERSEDED)) }
            if (head != null) evmChains.recordSuccess(address, chainId, head, retrieved)
        }
        invalidate()
        linkAssets()
        return saved
    }

    /** Preserves a compatible stored payload version when the exact bytes are already present. */
    private fun payloadVersion(
        recordId: String,
        payload: String,
    ): String = store.payloadVersion(recordId, sha256(payload))?.takeIf { it in RAW_VERSIONS } ?: EvmDecoder.PAYLOAD_VERSION

    /** Forgets the accepted head of [address] on [chainId], so the next refresh reads the chain in full. */
    fun clearChainHead(
        address: String,
        chainId: Long,
    ) = evmChains.clearHead(address, chainId)

    /** Records a finished refresh of [address] on [chainId] at [head]; called once history and balances are both settled. */
    fun recordChainSuccess(
        address: String,
        chainId: Long,
        head: String,
    ) = evmChains.recordSuccess(address, chainId, head, now())

    /**
     * Whether a live (confirmed or pending) activity of [address] on [chainId] was decoded by an earlier [EvmDecoder]
     * version, looking only at each activity's latest revision. Superseded and reversed activities never ask for a
     * re-read, so one left behind cannot make every refresh read the whole chain.
     */
    fun decodedByEarlierVersion(
        address: String,
        chainId: Long,
    ): Boolean {
        val prefix = "eip155:$chainId:"
        val suffix = ":$address"
        return db
            .query(
                "SELECT 1 FROM ledger_activities a WHERE substr(a.id, 1, ?)=? AND substr(a.id, -?)=? AND a.manual=0 " +
                    "AND a.decoder IS NOT NULL AND a.decoder<>? AND a.status IN ('CONFIRMED','PENDING') " +
                    "AND a.revision=(SELECT a2.revision FROM ledger_activities a2 WHERE a2.id=a.id " +
                    "ORDER BY CAST(a2.revision AS INTEGER) DESC LIMIT 1) LIMIT 1",
                listOf(prefix.length.toString(), prefix, suffix.length.toString(), suffix, EvmDecoder.VERSION),
            ).isNotEmpty()
    }

    /** Whether [account] holds a rebasing token on [chainId], so its balance is read even when no transfer is new. */
    fun holdsRebasing(
        account: AccountId,
        chainId: Long,
    ): Boolean {
        app.assets.held()
        return holdings
            .current(BalanceCoverage.UNKNOWN, now())
            .quantities
            .any { (key, units) ->
                key.account == account &&
                    key.asset in EvmAssets.REBASING &&
                    EvmAssets.chainOf(key.asset) == chainId &&
                    units.sign != 0
            }
    }

    /**
     * Brings rebasing tokens ([EvmAssets.REBASING]) on one chain to the provider's balance, which changes without
     * transfers. Each difference is one activity at the time of the check: a reward when a yield token grows, otherwise
     * an adjustment. Only tokens the provider lists are compared. Returns the number of activities recorded.
     */
    fun reconcileRebasingBalances(
        account: AccountId,
        address: String,
        chainId: Long,
        tokens: List<io.valroot.core.evm.EvmTokenBalance>,
    ): Int {
        require(consent()) { "EVM consent required" }
        app.assets.held()
        val ledger =
            holdings
                .current(BalanceCoverage.UNKNOWN, now())
                .quantities
                .filterKeys { it.account == account }
                .mapKeys { it.key.asset }
        val provider =
            tokens
                .filter { it.standard == EvmTokenStandard.ERC20 }
                .associate { EvmAssets.token(chainId, it.contract) to it.value }
        val at = now()
        var saved = 0
        db.transaction {
            EvmAssets.REBASING.filterKeys { EvmAssets.chainOf(it) == chainId && it in provider }.forEach { (asset, yields) ->
                val difference = provider.getValue(asset) - (ledger[asset] ?: io.valroot.core.model.ExactInteger.ZERO)
                if (difference.sign == 0) return@forEach
                val contract = asset.value.substringAfter("/erc20:")
                val id = "evm-rebase:$chainId:$contract:$address:$at"
                val payload = "evm-rebase-1|$chainId|$contract|$address|$at|$difference"
                val source =
                    store.ingestInTransaction(
                        io.valroot.core.storage.RawObservation(
                            id,
                            "eip155:$chainId",
                            "rebase-$contract-$at",
                            "eip155:$chainId",
                            "alchemy",
                            Instant.fromEpochMilliseconds(at).toString(),
                            payload,
                            payloadVersion(id, payload),
                            sha256(payload),
                            "address=$address",
                        ),
                    )
                val reward = yields && difference.sign > 0
                activities.saveInTransaction(
                    Activity(
                        ActivityId(id),
                        at,
                        "evm-rebase:$chainId:${at.toString().padStart(20, '0')}:$contract",
                        if (reward) ActivityKind.REWARD else ActivityKind.OTHER,
                        ActivityStatus.CONFIRMED,
                        listOf(
                            io.valroot.core.ledger.Movement(
                                io.valroot.core.model
                                    .EventId("$id:balance"),
                                account,
                                io.valroot.core.model
                                    .AtomicAmount(asset, difference),
                                if (reward) io.valroot.core.ledger.MovementRole.REWARD else io.valroot.core.ledger.MovementRole.TRANSFER,
                            ),
                        ),
                        setOf(source),
                        io.valroot.core.evm.EvmDecoder.VERSION,
                    ),
                )
                saved++
            }
        }
        if (saved > 0) invalidate()
        return saved
    }

    /**
     * Brings the native coin on one chain to the provider's [balance] when the transfer list misses movements: payments
     * made by contracts on chains where none are listed, fees of unlisted transactions, or staking withdrawals. The
     * adjustments are derived again on every call and replace the previous ones:
     * - wherever the running balance would fall below zero, the missing amount is an inflow 1 ms before that activity,
     *   the latest moment it can have arrived;
     * - the remaining difference follows 1 ms after the chain's last activity.
     * Returns the number of adjustments.
     */
    fun reconcileNativeBalance(
        account: AccountId,
        address: String,
        chainId: Long,
        balance: io.valroot.core.model.ExactInteger,
    ): Int {
        require(consent()) { "EVM consent required" }
        val native = EvmAssets.native(chainId)
        val prefix = "evm-adjust:$chainId:$address:"
        val zero = io.valroot.core.model.ExactInteger.ZERO
        val history =
            ledger()
                .activities
                .map { it.activity }
                .filter { it.status == ActivityStatus.CONFIRMED && !it.id.value.startsWith(prefix) }
                .mapNotNull { activity ->
                    activity.movements
                        .filter { it.accountId == account && it.amount.assetId == native }
                        .takeIf { it.isNotEmpty() }
                        ?.fold(zero) { sum, movement -> sum + movement.amount.atomicUnits }
                        ?.let { activity.occurredAtEpochMillis to it }
                }.sortedBy { it.first }
        val adjustments = mutableListOf<Pair<Long, io.valroot.core.model.ExactInteger>>()
        var running = zero
        history.forEach { (at, change) ->
            running += change
            if (running.sign < 0) {
                adjustments += (at - 1) to -running
                running = zero
            }
        }
        val rest = balance - running
        if (rest.sign != 0) adjustments += ((history.lastOrNull()?.first ?: now()) + 1) to rest
        val wanted =
            adjustments.mapIndexed { index, (at, amount) ->
                val id = "$prefix$at:$index"
                Activity(
                    ActivityId(id),
                    at,
                    "evm-adjust:$chainId:${at.toString().padStart(20, '0')}:$index",
                    ActivityKind.OTHER,
                    ActivityStatus.CONFIRMED,
                    listOf(
                        io.valroot.core.ledger.Movement(
                            io.valroot.core.model
                                .EventId("$id:native"),
                            account,
                            io.valroot.core.model
                                .AtomicAmount(native, amount),
                            io.valroot.core.ledger.MovementRole.TRANSFER,
                        ),
                    ),
                    emptySet(),
                    null,
                    manual = true,
                ) to "evm-adjust-1|$chainId|$address|$at|$amount"
            }
        var changed = 0
        db.transaction {
            val wantedIds = wanted.map { it.first.id }.toSet()
            activities
                .current()
                .filter { it.id.value.startsWith(prefix) && it.id !in wantedIds && it.status == ActivityStatus.CONFIRMED }
                .forEach {
                    activities.saveInTransaction(it.copy(status = ActivityStatus.SUPERSEDED))
                    changed++
                }
            wanted.forEach { (activity, payload) ->
                val source =
                    store.ingestInTransaction(
                        io.valroot.core.storage.RawObservation(
                            activity.id.value,
                            "eip155:$chainId",
                            activity.id.value.removePrefix("evm-adjust:"),
                            "eip155:$chainId",
                            "alchemy",
                            Instant.fromEpochMilliseconds(now()).toString(),
                            payload,
                            payloadVersion(activity.id.value, payload),
                            sha256(payload),
                            "address=$address",
                        ),
                    )
                val sourced =
                    activity.copy(
                        sources = setOf(source),
                        decoderVersion = io.valroot.core.evm.EvmDecoder.VERSION,
                        manual = false,
                    )
                if (activities.currentById(sourced.id) != sourced) {
                    activities.saveInTransaction(sourced)
                    changed++
                }
            }
        }
        if (changed > 0) invalidate()
        return wanted.size
    }

    /**
     * Compares this address's ledger balances on one chain with the provider's: the native balance and every token
     * balance it lists. When the provider's token list is [listingComplete], a fungible token the ledger holds and the
     * provider does not list counts as a provider balance of zero, except the [unread] contracts, whose balance could not
     * be read. Returns and records the differences, or null when everything matches.
     */
    fun checkBalances(
        account: AccountId,
        address: String,
        chainId: Long,
        native: io.valroot.core.model.ExactInteger,
        tokens: List<io.valroot.core.evm.EvmTokenBalance>,
        listingComplete: Boolean = false,
        unread: Set<String> = emptySet(),
    ): String? {
        val hidden = app.assets.hiddenAmong(app.assets.held())
        val ledger =
            holdings
                .current(BalanceCoverage.UNKNOWN, now())
                .quantities
                .filterKeys { it.account == account && EvmAssets.chainOf(it.asset) == chainId }
                .mapKeys { it.key.asset }
        val provider =
            mapOf(EvmAssets.native(chainId) to native) +
                tokens.filter { it.standard != EvmTokenStandard.NATIVE }.associate { token ->
                    val asset =
                        if (token.standard == EvmTokenStandard.ERC20) {
                            EvmAssets.token(chainId, token.contract)
                        } else {
                            EvmAssets.nft(chainId, token.contract, token.tokenId ?: io.valroot.core.model.ExactInteger.ZERO)
                        }
                    asset to token.value
                }
        val differences =
            (ledger.keys + provider.keys)
                .sortedBy { it.value }
                .mapNotNull { asset ->
                    val mine = ledger[asset] ?: io.valroot.core.model.ExactInteger.ZERO
                    val theirs = provider[asset] ?: io.valroot.core.model.ExactInteger.ZERO
                    // Hidden assets (mostly spam, whose events need not add up) are not compared. A token the provider does
                    // not list counts only when its list is complete; NFTs are never in the token list.
                    val unlisted =
                        listingComplete && !asset.value.contains("/nft:") && unread.none { asset == EvmAssets.token(chainId, it) }
                    val compared = asset !in hidden && (asset in provider || asset.value.endsWith("/native") || unlisted)
                    if (mine == theirs || !compared) null else "${asset.value}: ledger $mine, provider $theirs"
                }.joinToString("; ")
                .ifEmpty { null }
        evmChains.recordBalanceDifference(address, chainId, differences)
        return differences
    }

    /**
     * Records the balances read on [chainId] at one block (time [atMillis]) as the address's current holdings there,
     * independently of its history: HYPE and each token in [tokens] (contract, amount, symbol, name, decimals). Assets
     * the history has not registered yet are registered; a token recorded before and no longer listed is recorded as
     * zero, except the [unread] contracts, whose balance could not be read and which keep their last amount. Nothing is
     * added to the history.
     */
    fun recordReportedBalances(
        account: AccountId,
        address: String,
        chainId: Long,
        atMillis: Long,
        native: io.valroot.core.model.ExactInteger,
        tokens: List<io.valroot.core.evm.ReportedToken>,
        unread: Set<String> = emptySet(),
    ) {
        require(targets().any { it.first == account && it.second == address }) { "Unknown EVM address" }
        val network =
            io.valroot.core.evm
                .evmNetwork(chainId)
        val catalog = marketFeeds.catalog()?.second
        db.transaction {
            val nativeAsset = EvmAssets.native(chainId)
            if (market.metadataAt(nativeAsset, Long.MAX_VALUE) == null) {
                val (symbol, name) = catalog?.nativeLabel(chainId) ?: ("COIN" to "Native coin (chain $chainId)")
                market.registerAssetInTransaction(
                    io.valroot.core.market.AssetDefinition(
                        nativeAsset,
                        io.valroot.core.market
                            .AssetIdentity(io.valroot.core.market.AssetKind.NATIVE, network, "native"),
                    ),
                    io.valroot.core.market
                        .AssetMetadata(symbol, name, 18, 0),
                )
            }
            val current = mutableMapOf(nativeAsset to native)
            tokens.forEach { token ->
                val asset = EvmAssets.token(chainId, token.contract)
                if (market.metadataAt(asset, Long.MAX_VALUE) == null) {
                    val decimals = token.decimals ?: return@forEach
                    market.registerAssetInTransaction(
                        io.valroot.core.market.AssetDefinition(
                            asset,
                            io.valroot.core.market
                                .AssetIdentity(io.valroot.core.market.AssetKind.TOKEN, network, token.contract),
                        ),
                        io.valroot.core.market
                            .AssetMetadata(token.symbol, token.name, decimals, 0),
                    )
                }
                current[asset] = token.amount
            }
            val previous =
                holdings
                    .latestReported(io.valroot.core.evm.HyperEvm.BALANCE_PROVIDER)
                    .keys
                    .filter { it.account == account && EvmAssets.chainOf(it.asset) == chainId }
                    .map { it.asset }
            val keep = unread.map { EvmAssets.token(chainId, it) }.toSet()
            (previous + current.keys).distinct().filter { it !in keep }.forEach { asset ->
                holdings.observe(
                    io.valroot.core.holdings.ReportedBalance(
                        account,
                        asset,
                        current[asset] ?: io.valroot.core.model.ExactInteger.ZERO,
                        atMillis,
                        io.valroot.core.evm.HyperEvm.BALANCE_PROVIDER,
                    ),
                )
            }
        }
        invalidate()
    }

    /** Token contracts whose balance on [chainId] was recorded for [account] before. */
    fun reportedTokens(
        account: AccountId,
        chainId: Long,
    ): Set<String> =
        holdings
            .latestReported(io.valroot.core.evm.HyperEvm.BALANCE_PROVIDER)
            .keys
            .filter { it.account == account && EvmAssets.chainOf(it.asset) == chainId && "/erc20:" in it.asset.value }
            .map { it.asset.value.substringAfter("/erc20:") }
            .toSet()

    /** Applies contract precision after HyperEVM history has been successfully projected. */
    internal fun repairHyperEvmTokenPrecision(decimals: Map<String, Int?>) {
        db.transaction {
            decimals.forEach { (contract, precision) ->
                if (precision != null && precision > 0) {
                    market.repairInitialZeroDecimals(EvmAssets.token(HyperEvm.CHAIN, contract), precision)
                }
            }
        }
        invalidate()
    }

    /** Whether [contract] on [chainId] is a registered token asset, so its decimals are known. */
    fun knowsToken(
        chainId: Long,
        contract: String,
    ): Boolean = tokenDecimals(chainId, contract) != null

    /** The registered precision of [contract] on [chainId], or null when the token is not registered. */
    fun tokenDecimals(
        chainId: Long,
        contract: String,
    ): Int? = market.metadataAt(EvmAssets.token(chainId, contract), Long.MAX_VALUE)?.decimals

    /** Records that the chain's balance check is pending, replacing any earlier match or difference. */
    fun recordBalancePending(
        address: String,
        chainId: Long,
        reason: String,
    ) = evmChains.recordBalanceDifference(address, chainId, io.valroot.core.evm.EvmChainState.BALANCE_PENDING + reason)

    /** Payments, transactions and token listings recovered beyond Alchemy's lists; see [EvmConnector]. */
    fun recovered(): EvmRecoveredRepository = evmRecovered

    private companion object {
        /** Versions raw EVM records have been saved under; all hold the same format. */
        val RAW_VERSIONS = setOf(EvmDecoder.PAYLOAD_VERSION, "evm-2")
    }
}
