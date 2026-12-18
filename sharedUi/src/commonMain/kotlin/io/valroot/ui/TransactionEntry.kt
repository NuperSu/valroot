package io.valroot.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.valroot.core.application.MARKET_QUOTE_CURRENCY
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.application.PortfolioSnapshot
import io.valroot.core.application.TransactionDraft
import io.valroot.core.application.TransactionDrafts
import io.valroot.core.application.TransactionType
import io.valroot.core.model.AccountId
import io.valroot.core.model.ActivityId
import io.valroot.core.model.AssetId
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.OwnerId
import io.valroot.core.ownership.Account
import io.valroot.core.ownership.AccountKind
import io.valroot.core.ownership.Owner
import io.valroot.ui.model.ModelAssetOption
import io.valroot.ui.model.ModelDraftField
import io.valroot.ui.model.ModelTransactionDialog
import io.valroot.ui.model.ModelTransactionDialogActions
import io.valroot.ui.model.ModelTransactionDialogState
import io.valroot.ui.model.ModelTransactionType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun TransactionChoice(
    label: String,
    choices: List<Pair<String, String>>,
    selected: String,
    change: (String) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Column {
        TextButton(onClick = { open = true }, modifier = Modifier.testTag("transaction-choice-$label")) {
            Text("$label: ${choices.find { it.first == selected }?.second ?: "Select"} ▾")
        }
        DropdownMenu(open, { open = false }) {
            choices.forEach { (id, name) ->
                DropdownMenuItem({ Text(name) }, {
                    change(id)
                    open = false
                })
            }
        }
    }
}

@Composable
internal fun TransactionEntry(
    app: PortfolioApplication,
    host: PlatformActions,
    data: PortfolioSnapshot,
    manual: Boolean,
    initialAsset: AssetId?,
    initialDraft: TransactionDraft?,
    onManual: () -> Unit,
    onClose: () -> Unit,
    onWallet: () -> Unit,
    onImport: () -> Unit,
    onSaved: () -> Unit,
    onAccountCreated: () -> Unit,
    onExchange: (() -> Unit)? = null,
    onExchangeImport: (() -> Unit)? = null,
    inline: Boolean = false,
) {
    val scope = rememberCoroutineScope()
    val assets = (data.valuations + data.marketCoins.map { it.detailValuation() }).distinctBy { it.asset }
    // Coins chosen from the CoinGecko search in this dialog, and the search results by their option ID.
    var added by remember { mutableStateOf(emptyList<ModelAssetOption>()) }
    var searched by remember { mutableStateOf(emptyMap<String, io.valroot.core.market.CoinChoice>()) }
    val options =
        (
            assets.map { ModelAssetOption(it.asset.value, it.metadata?.symbol ?: it.asset.value, it.metadata?.name ?: it.asset.value) } +
                listOf(ModelAssetOption(io.valroot.core.bitcoin.BITCOIN_ASSET.value, "BTC", "Bitcoin")) +
                listOf("USD", "EUR", "GBP").map { ModelAssetOption(it, it, it) } + added
        ).distinctBy { it.id }
    val id by rememberSaveable { mutableStateOf(initialDraft?.id?.value ?: transactionIdentity()) }
    var selected by rememberSaveable {
        mutableStateOf(
            initialDraft?.asset?.value ?: initialAsset?.value ?: options.firstOrNull()?.id.orEmpty(),
        )
    }

    fun ticker(id: String) = options.find { it.id == id }?.ticker ?: id
    var type by rememberSaveable { mutableStateOf(initialDraft?.type?.name ?: "BUY") }
    val nowMillis = remember(app) { app.analytics.evaluationTimeMillis() }
    var atMillis by rememberSaveable { mutableStateOf(initialDraft?.atMillis ?: nowMillis) }
    var price by rememberSaveable { mutableStateOf(initialDraft?.unitPrice?.toString().orEmpty()) }
    // Until the price is edited, a buy or sell takes the saved market price of its asset at its date.
    var priceEdited by rememberSaveable { mutableStateOf(initialDraft?.unitPrice != null) }
    var marketPriced by remember { mutableStateOf(false) }
    var amount by rememberSaveable { mutableStateOf(initialDraft?.quantity?.toString().orEmpty()) }
    var fee by rememberSaveable { mutableStateOf(initialDraft?.feeQuantity?.toString().orEmpty()) }
    var notes by rememberSaveable { mutableStateOf(initialDraft?.notes.orEmpty()) }
    var label by rememberSaveable { mutableStateOf(initialDraft?.label.orEmpty()) }
    var quote by rememberSaveable { mutableStateOf(initialDraft?.quote?.value ?: MARKET_QUOTE_CURRENCY.value) }
    // Accounts a source tracks are filled by that source, so a manual entry goes to a local account by default; with none
    // yet, the form offers to create one.
    val tracked =
        remember(data.ownership) {
            data.ownership.targets
                .map { it.accountId }
                .toSet()
        }
    var account by rememberSaveable {
        mutableStateOf(
            initialDraft?.account?.value
                ?: data.ownership.accounts
                    .firstOrNull { it.kind != AccountKind.GROUP && "valroot:archived" !in it.tags && it.id !in tracked }
                    ?.id
                    ?.value
                    .orEmpty(),
        )
    }
    var destination by rememberSaveable { mutableStateOf(initialDraft?.destination?.value.orEmpty()) }
    var incoming by rememberSaveable { mutableStateOf(initialDraft?.incomingExternal ?: false) }
    var counterparty by rememberSaveable { mutableStateOf(initialDraft?.counterparty.orEmpty()) }
    var feeAsset by rememberSaveable { mutableStateOf(initialDraft?.feeAsset?.value ?: quote) }
    var feePrice by rememberSaveable { mutableStateOf(initialDraft?.feeUnitPrice?.toString().orEmpty()) }
    var accountName by rememberSaveable { mutableStateOf("") }
    var newAccounts by remember { mutableStateOf(emptyList<Account>()) }
    var owner by remember {
        mutableStateOf(
            data.ownership.owners
                .firstOrNull()
                ?.id,
        )
    }
    var saving by remember { mutableStateOf(false) }
    var review by rememberSaveable { mutableStateOf(false) }
    var reviewed by remember { mutableStateOf<TransactionDraft?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val accounts =
        (data.ownership.accounts + newAccounts)
            .filter {
                it.kind != AccountKind.GROUP && "valroot:archived" !in it.tags
            }.distinctBy { it.id }
            .sortedWith(compareBy({ it.id in tracked }, { it.label.lowercase() }))

    fun draft(): TransactionDraft =
        TransactionDraft(
            ActivityId(id),
            TransactionType.valueOf(type),
            AssetId(selected),
            AccountId(account),
            entered(amount, "the amount"),
            atMillis,
            AssetId(quote),
            price
                .takeIf {
                    type in listOf("BUY", "SELL", "DEPOSIT", "REWARD") &&
                        it.isNotBlank()
                }?.let { entered(it, "the price") },
            destination.takeIf { type == "TRANSFER" && it.isNotBlank() }?.let(::AccountId),
            type == "TRANSFER" && incoming,
            counterparty.takeIf { it.isNotBlank() },
            feeAsset.takeIf { fee.isNotBlank() }?.let(::AssetId),
            fee
                .takeIf {
                    it.isNotBlank()
                }?.let {
                    entered(it, "the fee")
                },
            feePrice.takeIf { fee.isNotBlank() && it.isNotBlank() }?.let { entered(it, "the fee price") },
            notes,
            label = label.trim(),
        )
    val scales =
        assets.mapNotNull { a -> a.metadata?.let { a.asset to it.decimals } }.toMap() + mapOf(io.valroot.core.bitcoin.BITCOIN_ASSET to 8) +
            listOf("USD", "EUR", "GBP").associate { AssetId(it) to 2 } +
            listOfNotNull(
                AssetId(selected).takeIf { it.value.startsWith("coin:") }?.let { it to io.valroot.core.exchange.ExchangeAssets.DECIMALS },
            )

    fun validate(): TransactionDraft {
        require(type !in listOf("BUY", "SELL") || price.isNotBlank()) {
            "Enter the price per ${ticker(selected)}. If you don't know it, record the coins as a Deposit instead."
        }
        val draft = draft()
        require(accounts.any { it.id == draft.account }) { "Select an active account" }
        require(draft.destination == null || accounts.any { it.id == draft.destination }) { "Select an active destination" }
        require(
            draft.destination == null ||
                accounts.find { it.id == draft.destination }?.ownerId == accounts.find { it.id == draft.account }?.ownerId,
        ) { "Internal transfers require the same owner" }
        TransactionDrafts.prepare(draft, scales)
        return draft
    }
    // A trade pairs two different assets; the same currency cannot be both the traded asset and the quote.
    val trade = type == "BUY" || type == "SELL"
    androidx.compose.runtime.LaunchedEffect(selected, quote, atMillis, trade) {
        // Under review the draft stays as shown; an edited price is the user's.
        if (priceEdited || review) return@LaunchedEffect
        // The previous suggestion is for another asset, quote or date: cleared while the new one loads, so the draft
        // cannot be reviewed with it.
        price = ""
        marketPriced = false
        val market =
            if (trade) {
                host.loadOrNull {
                    app.analytics
                        .priceSeries(AssetId(selected), AssetId(quote), listOf(atMillis))
                        .single()
                        .takeIf { it.priceStatus == io.valroot.core.market.PriceStatus.FRESH }
                        ?.price
                        ?.price
                        ?.value
                }
            } else {
                null
            }
        if (!priceEdited && !review) {
            price = market?.let { entryPrice(it).toString() }.orEmpty()
            marketPriced = market != null
        }
    }
    val assetChoices = if (trade) options.filter { it.id != quote } else options
    val quoteChoices = if (trade) options.filter { it.id != selected } else options
    if (!review || !inline) {
        ModelTransactionDialog(
            ModelTransactionDialogState(
                manual,
                assetChoices,
                selected,
                ModelTransactionType.valueOf(type),
                "Local manual account",
                "${ticker(selected)}/${ticker(quote)}",
                atMillis,
                price,
                amount,
                fee,
                notes,
                label = label,
                canSave =
                    !saving &&
                        runCatching {
                            validate()
                        }.isSuccess,
                saving = saving,
                types = ModelTransactionType.entries,
                showPrice =
                    type in listOf("BUY", "SELL", "DEPOSIT", "REWARD"),
                showFee = type != "FEE",
                message =
                    if (!manual) {
                        null
                    } else {
                        error
                            ?: runCatching {
                                validate()
                            }.exceptionOrNull()?.let {
                                if (amount.isBlank()) "Enter an amount and select the transaction accounts." else it.message
                            }
                    },
                saveLabel = "Review transaction",
                priceLabel =
                    if (trade) {
                        "Price per ${ticker(selected)} in ${ticker(quote)}" +
                            if (marketPriced && !priceEdited) " · market price then" else ""
                    } else {
                        "Value per ${ticker(selected)} in ${ticker(quote)} then (optional)"
                    },
                nowMillis = nowMillis,
                feeLabel = "Fee amount (${ticker(feeAsset)})",
                canImport = true,
                editing = initialDraft != null,
            ),
            ModelTransactionDialogActions(
                { if (!saving) onClose() },
                onWallet,
                onManual,
                onImport,
                { choice ->
                    val coin = searched[choice]
                    if (coin == null) {
                        selected = choice
                    } else {
                        scope.launch {
                            try {
                                val asset = withContext(host.dispatcher) { app.market.coinAsset(coin) }
                                added = added + ModelAssetOption(asset.value, coin.symbol, coin.name)
                                selected = asset.value
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                error = "Could not add ${coin.name}. Check available storage, then retry."
                            }
                        }
                    }
                },
                {
                    type = it.name
                    destination = ""
                    incoming = false
                },
                { field, value ->
                    error = null
                    when (field) {
                        ModelDraftField.PRICE -> {
                            price = value
                            priceEdited = true
                        }
                        ModelDraftField.AMOUNT -> amount = value
                        ModelDraftField.FEE -> fee = value
                        ModelDraftField.LABEL -> label = value
                        ModelDraftField.NOTES -> notes = value
                    }
                },
                {
                    try {
                        validate()
                        error = null
                        reviewed = validate()
                        review = true
                    } catch (
                        e: Exception,
                    ) {
                        error = e.message ?: "Check the transaction fields"
                    }
                },
                onExchange = onExchange,
                onExchangeImport = onExchangeImport,
                onDate = { atMillis = it },
                searchAssets = { query ->
                    val (found, links) = withContext(host.dispatcher) { app.market.searchCoins(query) to app.market.coinLinks() }
                    // A coin one of the listed assets is priced as is that asset (a held token, an exchange coin, Bitcoin).
                    val known =
                        options
                            .mapNotNull { option -> links[AssetId(option.id)]?.let { it to option.id } }
                            .distinctBy { it.first }
                            .toMap()
                    found.map { coin ->
                        val existing = known[coin.coinId]
                        val id = existing ?: "coingecko:${coin.coinId}"
                        if (existing == null) searched = searched + (id to coin)
                        ModelAssetOption(id, coin.symbol, coin.name)
                    }
                },
            ),
            inline = inline,
            detailsControls = {
                OutlinedTextField(counterparty, {
                    counterparty = it
                }, label = {
                    Text("External counterparty (optional)")
                }, singleLine = true, keyboardOptions = enterKeyboard(), modifier = Modifier.fillMaxWidth())
                if (type != "FEE") TransactionChoice("Fee asset", options.map { it.id to it.ticker }, feeAsset) { feeAsset = it }
                if (fee.isNotBlank() &&
                    feeAsset != selected &&
                    feeAsset != quote
                ) {
                    OutlinedTextField(
                        feePrice,
                        { feePrice = it },
                        label = { Text("Evidenced fee unit price ($quote)") },
                        singleLine = true,
                        keyboardOptions = enterKeyboard(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
        ) {
            val accountOptions = accounts.map { it.id.value to it.label } + ("" to "New local account…")
            TransactionChoice("Account", accountOptions, account) { account = it }
            if (account.isEmpty()) {
                OutlinedTextField(
                    accountName,
                    { accountName = it },
                    label = { Text("New local account name") },
                    singleLine = true,
                    keyboardOptions = enterKeyboard(),
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(enabled = accountName.isNotBlank() && !saving, onClick = {
                    saving = true
                    scope.launch {
                        try {
                            val value =
                                withContext(host.dispatcher) {
                                    val ownerId =
                                        owner ?: OwnerId(transactionIdentity()).also { app.accounts.saveOwner(Owner(it, "Local owner")) }
                                    owner = ownerId
                                    Account(
                                        AccountId(transactionIdentity()),
                                        ownerId,
                                        accountName.trim(),
                                        AccountKind.ACCOUNT,
                                    ).also { app.accounts.saveAccount(it) }
                                }
                            newAccounts = newAccounts + value
                            account = value.id.value
                            accountName = ""
                            onAccountCreated()
                        } catch (
                            cancelled: CancellationException,
                        ) {
                            throw cancelled
                        } catch (e: Exception) {
                            error = e.message ?: "Could not create account"
                        } finally {
                            saving = false
                        }
                    }
                }) { Text("Create local account") }
            }
            TransactionChoice("Quote asset", quoteChoices.map { it.id to it.ticker }, quote) { quote = it }
            if (type == "TRANSFER") {
                TransactionChoice(
                    "Destination",
                    listOf("" to "External / unknown") + accounts.map { it.id.value to it.label },
                    destination,
                ) {
                    destination =
                        it
                    ; incoming = false
                }
                if (destination.isEmpty()) {
                    TransactionChoice("Direction", listOf("out" to "To external", "in" to "From external"), if (incoming) "in" else "out") {
                        incoming =
                            it == "in"
                    }
                }
            }
        }
    }
    if (review) {
        // Save records the draft Review showed; after the form is recreated, the restored fields are that draft.
        val shown = reviewed ?: runCatching { validate() }.getOrNull()
        val prepared = shown?.let { runCatching { TransactionDrafts.prepare(it, scales) }.getOrNull() }
        val editDraft: () -> Unit = {
            if (!saving) {
                review = false
                reviewed = null
            }
        }
        val reviewDetails: @Composable (Modifier) -> Unit = { modifier ->
            Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("${ModelTransactionType.valueOf(shown?.type?.name ?: type).label} · ${dateTime(shown?.atMillis ?: atMillis)}")
                prepared?.activity?.movements?.forEach { m ->
                    val amount = m.amount.decimal(scales[m.amount.assetId] ?: 0)
                    val sign = if (m.amount.atomicUnits.sign > 0) "+" else ""
                    val fee = if (m.role == io.valroot.core.ledger.MovementRole.FEE) " · fee" else ""
                    Text(
                        "$sign${plainNumber(
                            amount,
                        )} ${ticker(m.amount.assetId.value)} · ${accounts.find { it.id == m.accountId }?.label}$fee",
                    )
                }
                Text("Fees count as costs of their own; they are not added to the price.")
                shown?.label?.takeIf { it.isNotEmpty() }?.let { Text(it) }
                Text(notes)
                error?.let { Text(it) }
            }
        }
        val confirmSave: @Composable () -> Unit = {
            TextButton(enabled = prepared != null && !saving, modifier = Modifier.testTag("transaction-confirm"), onClick = {
                val value = shown ?: validate()
                saving = true
                scope.launch {
                    try {
                        withContext(host.dispatcher) {
                            val expected = TransactionDrafts.prepare(value, scales)
                            // A recreated form may retry after the commit succeeded but its UI callback was cancelled.
                            val recorded =
                                initialDraft == null &&
                                    app.transactions.draft(value.id) == value &&
                                    app.accounting.effectiveActivity(value.id)?.activity == expected.activity &&
                                    app.accounting.treatments(value.id) == expected.treatments
                            if (!recorded) app.transactions.saveTransaction(value, editing = initialDraft != null)
                        }
                        onSaved()
                    } catch (
                        cancelled: CancellationException,
                    ) {
                        throw cancelled
                    } catch (
                        e: Exception,
                    ) {
                        error = e.message ?: "Could not save; your draft is retained."
                    } finally {
                        saving = false
                    }
                }
            }) { Text(if (saving) "Saving…" else "Save transaction") }
        }
        if (inline) {
            WorkflowScreen(
                "Review transaction",
                onBack = editDraft,
                busy = saving,
                backLabel = "Edit draft",
                titleTag = "transaction-review-title",
            ) {
                Text("Check the amounts and accounts before saving.")
                reviewDetails(Modifier.weight(1f))
                confirmSave()
            }
        } else {
            AlertDialog(
                onDismissRequest = editDraft,
                title = { Text("Review transaction", Modifier.testTag("transaction-review-title")) },
                text = { reviewDetails(Modifier) },
                confirmButton = confirmSave,
                dismissButton = { TextButton(enabled = !saving, onClick = editDraft) { Text("Edit draft") } },
            )
        }
    }
}

internal fun transactionIdentity() =
    "manual-${kotlin.random.Random.nextLong().toString().removePrefix("-")}-${kotlin.random.Random.nextLong().toString().removePrefix("-")}"

/** A number typed into a form, with a comma accepted as the decimal point; [what] names it in the message when it is not one. */
internal fun entered(
    text: String,
    what: String,
): ExactDecimal =
    runCatching { ExactDecimal.parse(text.trim().replace(',', '.')) }.getOrNull()
        ?: throw IllegalArgumentException("Enter $what as a number, such as 12.5")

/** A market price to start a form with: cents from 1 up, eight decimal places below, without trailing zeros. */
internal fun entryPrice(price: ExactDecimal): ExactDecimal =
    price.rescale(if (price >= ExactDecimal.parse("1")) 2 else 8, io.valroot.core.model.Rounding.HALF_UP)

/** [value] without trailing zeros after the decimal point. */
internal fun plainNumber(value: ExactDecimal): String = value.toString().let { if ('.' in it) it.trimEnd('0').trimEnd('.') else it }
