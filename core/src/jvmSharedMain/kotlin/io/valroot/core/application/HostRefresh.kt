package io.valroot.core.application

import io.valroot.core.bitcoin.BITCOIN_MAINNET
import io.valroot.core.bitcoin.BitcoinProviderException
import io.valroot.core.bitcoin.EsploraTransport
import io.valroot.core.evm.AlchemyTransport
import io.valroot.core.evm.EVM_FAMILY
import io.valroot.core.evm.EVM_MANIFEST
import io.valroot.core.evm.EtherscanTransport
import io.valroot.core.evm.EvmConnector
import io.valroot.core.evm.HyperEvmSystemTransport
import io.valroot.core.evm.OneInchTransport
import io.valroot.core.exchange.ExchangeKind
import io.valroot.core.exchange.ExchangeProviders
import io.valroot.core.exchange.JvmExchanges
import io.valroot.core.solana.HeliusTransport
import io.valroot.core.solana.SOLANA_MANIFEST
import io.valroot.core.solana.SolanaConnector
import io.valroot.core.solana.SolanaIds
import io.valroot.core.sync.JobState

/** How a refresh ended, in the words the hosts show. */
data class RefreshSummary(
    val state: State,
    val message: String,
) {
    enum class State { IDLE, SUCCESS, ERROR }
}

/**
 * One source refresh as the desktop and Android hosts run it: which sources take part (each needs its own consent or
 * tracked accounts), their connectors, progress text, and the summary shown afterwards. The host supplies what differs:
 * its Bitcoin transport, how it refreshes the coin catalog, and [beforeRequest], which throws to cancel a source's
 * next request (it receives the source's label).
 *
 * With [openDatabase], sources refresh at the same time, each on its own connection to the same file: providers have
 * separate rate limits, so one source's waits no longer delay the others. Writes still take turns in SQLite.
 */
class HostRefresh(
    private val app: PortfolioApplication,
    private val withoutBitcoin: Boolean = false,
    private val account: io.valroot.core.model.AccountId? = null,
    private val openDatabase: (() -> io.valroot.core.storage.SqliteDatabase)? = null,
    private val beforeRequest: (source: String) -> Unit = {},
) {
    val bitcoinOn: Boolean =
        app.sources.consent() &&
            !withoutBitcoin &&
            (account == null || app.accounts.targets(account).any { it.enabled && it.identity.networkId == BITCOIN_MAINNET })
    val evmOn: Boolean = app.evm.consent() && app.evm.targets().any { account == null || it.first == account }
    val solanaOn: Boolean = app.solana.consent() && app.solana.targets().any { account == null || it.first == account }
    val exchanges: List<ExchangeKind> get() =
        ExchangeKind.entries.filter {
            app.exchanges.targets(it).any { target ->
                account == null ||
                    target.first == account
            }
        }

    /** Whether any source may refresh; with none, nothing is fetched. Matches [SourceService.anyHistorySource] with Bitcoin. */
    val anySource: Boolean get() =
        bitcoinOn ||
            evmOn ||
            solanaOn ||
            exchanges.isNotEmpty() ||
            app.evm.hyperCoreTargets().any { account == null || it.first == account }

    /** Set when [connectors] could not refresh the coin catalog; [summary] shows it as a note. */
    private var catalogNote: String? = null

    /**
     * The connectors of every source that takes part. Exchange symbols are matched to coins through the catalog, so
     * [refreshCatalog] runs first when an exchange takes part; when it fails, the exchanges still refresh and [summary]
     * says so.
     */
    fun connectors(
        bitcoin: (() -> SourceConnector)?,
        refreshCatalog: () -> Unit,
        recoverHistory: Boolean = false,
    ): List<SourceConnector> {
        // A host's check only throws to cancel, so whatever it throws stops the refresh as a cancellation.
        fun cancelCheck(source: String) {
            try {
                beforeRequest(source)
            } catch (cancelled: RefreshCancelled) {
                throw cancelled
            } catch (failure: Exception) {
                throw RefreshCancelled(failure.message ?: "$source refresh was cancelled. Retry if needed.")
            }
        }
        val connectors = mutableListOf<SourceConnector>()
        if (bitcoinOn && bitcoin != null) connectors += bitcoin()
        if (!recoverHistory) {
            val transport =
                io.valroot.core.exchange.hyperliquid.HyperliquidTransport(beforeRequest = {
                    cancelCheck("Hyperliquid")
                })
            app.evm.discoverHyperCore(account) {
                transport.get(
                    io.valroot.core.model
                        .AccountId("hypercore-discovery"),
                    it,
                )
            }
        }
        if (evmOn && !recoverHistory && app.evm.alchemyApiKey() != null) {
            val check = {
                cancelCheck("EVM")
                if (!app.evm.consent()) throw RefreshCancelled("EVM refresh was cancelled. Retry if needed.")
            }
            val alchemy = AlchemyTransport(apiKey = { app.evm.alchemyApiKey() }, beforeRequest = check)
            val oneInch = app.evm.oneInchApiKey()?.let { OneInchTransport(apiKey = { app.evm.oneInchApiKey() }, beforeRequest = check) }
            // HyperEVM's own RPC confirms HyperCore credits by block number; it is asked only when chain 999 is tracked.
            val system = HyperEvmSystemTransport(beforeRequest = check)
            val etherscan =
                app.evm.etherscanApiKey()?.let {
                    EtherscanTransport(
                        apiKey = { app.evm.etherscanApiKey() },
                        beforeRequest = check,
                    )
                }
            connectors +=
                EvmConnector(
                    alchemy::post,
                    io.valroot.core.evm
                        .HyperEvmSources(system::post, etherscan?.let { it::get }),
                    oneInch?.let { it::get },
                )
        }
        if (solanaOn && !recoverHistory) {
            val check = {
                cancelCheck("Solana")
                if (!app.solana.consent()) throw RefreshCancelled("Solana refresh was cancelled. Retry if needed.")
            }
            val helius = HeliusTransport(apiKey = { app.solana.heliusApiKey() }, beforeRequest = check)
            connectors += SolanaConnector(helius::post)
        }
        if (!recoverHistory && exchanges.isNotEmpty()) {
            try {
                refreshCatalog()
            } catch (failure: Exception) {
                if (failure.isRefreshCancellation()) throw failure
                catalogNote = CATALOG_NOT_UPDATED
            }
        }
        exchanges.filter { !recoverHistory }.forEach { kind ->
            connectors +=
                JvmExchanges.of(kind).connector(app) { cancelCheck(kind.label) }
        }
        return connectors
    }

    /**
     * Runs [connectors], at the same time when the host gave [openDatabase]; [onProgress] gets each step's text,
     * prefixed with its source. A source that fails gives a failed outcome, so the others' outcomes still reach the
     * host. A cancellation stops the refresh: every source runs to its end, then the first cancellation, in connector
     * order, is thrown.
     */
    fun run(
        connectors: List<SourceConnector>,
        recoverHistory: Boolean,
        onProgress: (String) -> Unit,
    ): List<SourceRefreshOutcome> {
        val registry = SourceRegistry(connectors.filter { !recoverHistory || BITCOIN_MAINNET in it.manifest.networks })
        val options = options(recoverHistory, onProgress)
        val open = openDatabase
        if (open == null || registry.connectors.size < 2) {
            return registry.connectors.map { attempt(it) { it.refresh(app, options) } } + app.sources.unavailable(registry, options)
        }
        val pool =
            java.util.concurrent.Executors.newFixedThreadPool(registry.connectors.size) { task ->
                Thread(task, "valroot-source-refresh").apply { isDaemon = true }
            }
        try {
            val results =
                registry.connectors
                    .map { connector ->
                        pool.submit(
                            java.util.concurrent.Callable {
                                attempt(connector) {
                                    open().use { db ->
                                        val own =
                                            PortfolioApplication(db, app::clockMillis, io.valroot.core.storage.StorageCheck.NONE)
                                        connector.refresh(own, options)
                                    }
                                }
                            },
                        )
                    }.map { future ->
                        try {
                            Result.success(future.get())
                        } catch (failed: java.util.concurrent.ExecutionException) {
                            Result.failure(failed.cause ?: failed)
                        }
                    }
            // The other connections wrote history this connection has cached.
            app.reload()
            results.firstNotNullOfOrNull { it.exceptionOrNull() }?.let { throw it }
            return results.map { it.getOrThrow() } + app.sources.unavailable(registry, options)
        } finally {
            pool.shutdownNow()
        }
    }

    /** [connector]'s outcome from [refresh]; a failure other than a cancellation becomes a failed outcome. */
    private fun attempt(
        connector: SourceConnector,
        refresh: () -> SourceRefreshOutcome,
    ): SourceRefreshOutcome =
        try {
            refresh()
        } catch (failure: Exception) {
            if (failure.isRefreshCancellation()) throw failure
            // Only messages written for the user are shown; any other failure is named by its source in [summary].
            val reason =
                (failure as? BitcoinProviderException)?.reason?.userMessage
                    ?: (failure as? BitcoinDiscoveryConflict)?.message
            val id = connector.manifest.id
            val text =
                when {
                    id == BITCOIN_MANIFEST.id -> "Bitcoin: " + (reason ?: BITCOIN_FAILED)
                    reason != null -> "${sourceName(id)}: $reason"
                    else -> null
                }
            SourceRefreshOutcome(id, listOf(JobState.FAILED), failures = listOfNotNull(text))
        }

    private fun options(
        recoverHistory: Boolean,
        onProgress: (String) -> Unit,
    ) = SourceRefreshOptions(
        recoverHistory = recoverHistory,
        accounts = account?.let { setOf(it) },
        onProgress = { detail ->
            onProgress(
                if (detail.startsWith("Solana") ||
                    ExchangeKind.entries.any { detail.startsWith(it.label) }
                ) {
                    detail
                } else {
                    "EVM · $detail"
                },
            )
        },
        withoutConsent =
            (if (recoverHistory) app.sources.trackedNetworks() - BITCOIN_MAINNET else emptySet()) +
                setOfNotNull(
                    // A refresh without Bitcoin skips it like a source without consent, without a "no connector" note.
                    BITCOIN_MAINNET.takeIf { withoutBitcoin || !app.sources.consent() },
                    EVM_FAMILY.takeIf { recoverHistory || !app.evm.consent() || app.evm.alchemyApiKey() == null },
                    SolanaIds.NETWORK_ID.takeIf { recoverHistory || !app.solana.consent() },
                ),
    )

    /** Whether a source that brings new tokens or coins completed, so they are linked to coins and priced next. */
    fun catalogChanged(outcomes: List<SourceRefreshOutcome>): Boolean {
        val linking = setOf(EVM_MANIFEST.id, SOLANA_MANIFEST.id) + ExchangeProviders.all.map { it.manifest.id }
        return outcomes.any { it.connector in linking && JobState.COMPLETED in it.jobs }
    }

    fun summary(
        outcomes: List<SourceRefreshOutcome>,
        recoverHistory: Boolean,
        extraNotes: List<String> = emptyList(),
    ): RefreshSummary {
        val states = outcomes.flatMap { it.jobs }
        val notes =
            extraNotes + outcomes.flatMap { it.notes } +
                listOfNotNull(
                    catalogNote,
                    "EVM wallets need an Alchemy API key in Settings › Provider access".takeIf {
                        !recoverHistory &&
                            EVM_FAMILY in app.sources.trackedNetworks() &&
                            app.evm.consent() &&
                            app.evm.alchemyApiKey() == null
                    },
                )
        return when {
            states.isEmpty() ->
                RefreshSummary(
                    RefreshSummary.State.IDLE,
                    if (bitcoinOn) NOTHING_TO_SYNC else notes.joinToString(" ").ifEmpty { NOTHING_TO_SYNC },
                )
            states.any { it != JobState.COMPLETED } -> {
                // Each source that did not finish is named with its reason, then what else needs the user.
                val reasons =
                    outcomes
                        .filter { outcome -> outcome.jobs.any { it != JobState.COMPLETED } }
                        .flatMap { outcome ->
                            outcome.failures.ifEmpty {
                                listOf(
                                    if (outcome.connector == BITCOIN_MANIFEST.id) {
                                        "Bitcoin: " + (app.sources.failureMessage() ?: "history is incomplete")
                                    } else {
                                        "${sourceName(outcome.connector)} did not finish"
                                    },
                                )
                            }
                        }
                RefreshSummary(RefreshSummary.State.ERROR, (reasons + notes).distinct().joinToString(" ") { sentence(it) })
            }
            else ->
                RefreshSummary(
                    RefreshSummary.State.SUCCESS,
                    when {
                        recoverHistory -> "History recovery complete; coverage remains unverified"
                        app.sources.lastRefreshSkipped() -> "Checked for new activity; none found."
                        else -> "Sync complete; coverage remains unverified"
                    } + notes.joinToString("") { " $it" },
                )
        }
    }

    private fun sourceName(connector: String): String =
        when (connector) {
            EVM_MANIFEST.id -> "EVM wallets"
            SOLANA_MANIFEST.id -> "Solana"
            else ->
                ExchangeProviders.all
                    .firstOrNull { it.manifest.id == connector }
                    ?.kind
                    ?.label ?: connector
        }

    private fun sentence(text: String) = if (text.endsWith('.') || text.endsWith('?') || text.endsWith('!')) text else "$text."

    companion object {
        const val NO_PROVIDER = "Allow a provider before syncing"
        const val NOTHING_TO_SYNC = "Add a public address to sync"
        const val CATALOG_NOT_UPDATED = "The coin list could not be updated, so some exchange coins may stay unpriced until the next sync"
        private const val BITCOIN_FAILED = "Could not finish sync. Check storage and provider, then retry."

        /** A Bitcoin scan step as progress text. */
        fun bitcoinProgress(progress: BitcoinScanProgress): String =
            "Bitcoin · " +
                when (progress.phase) {
                    "blocks" -> "Checking blocks ${progress.blocksResolved}/${progress.totalBlocks}"
                    "verify" -> "Checking chain consistency…"
                    "apply" -> "Applying verified history…"
                    else ->
                        "Address ${progress.addressIndex}/${progress.totalAddresses} · " +
                            "${progress.pages} pages · ${progress.transactions} transactions"
                }

        /** A Bitcoin connector over [transport], reporting progress as [bitcoinProgress] text. */
        fun bitcoinConnector(
            transport: EsploraTransport,
            endpoint: String,
            onProgress: (String) -> Unit,
        ): SourceConnector = BitcoinConnector(transport, endpoint) { onProgress(bitcoinProgress(it)) }
    }
}
