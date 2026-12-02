package io.valroot.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.valroot.core.application.AssetValuation
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.application.PortfolioSnapshot
import io.valroot.core.market.EvmPlatform
import io.valroot.core.model.AssetId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Review of unknown tokens and NFTs. Hidden ones stay out of values until shown; shown EVM tokens and NFTs can be hidden
 * again. NFTs are listed but never valued.
 */
@Composable
internal fun HiddenAssetsDialog(
    app: PortfolioApplication,
    host: PlatformActions,
    data: PortfolioSnapshot,
    onChanged: (String) -> Unit,
    close: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var choices by remember(app) { mutableStateOf<List<EvmPlatform>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(app) {
        choices = withContext(host.dispatcher) { app.evm.chainChoices() }
    }

    fun setShown(
        asset: AssetId,
        shown: Boolean,
    ) {
        busy = true
        error = null
        scope.launch {
            try {
                withContext(host.dispatcher) { app.assets.setShown(asset, shown) }
                onChanged(if (shown) "Token shown" else "Token hidden")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = "Could not change this token. Check available storage, then retry."
            } finally {
                busy = false
            }
        }
    }

    val hiddenTokens = data.hiddenAssets.filterNot { isEvmNft(it.asset) }
    val hiddenNfts = data.hiddenAssets.filter { isEvmNft(it.asset) }
    // Tokens that can be hidden again: EVM and Solana tokens and exchange tokens CoinGecko does not list.
    val shownTokens =
        data.valuations.filter {
            isEvmToken(it.asset) ||
                it.asset.value.startsWith("unlisted:") ||
                ("/token:" in it.asset.value && it.asset.value.startsWith("solana:"))
        }
    val shownNfts = data.valuations.filter { isEvmNft(it.asset) }
    AccountFlowDialog("Hidden tokens and NFTs", busy, close) {
        Text("Unknown tokens and NFTs stay hidden until you show them. Hidden assets are left out of totals.")
        if (data.hiddenAssets.isEmpty() && shownTokens.isEmpty() && shownNfts.isEmpty()) {
            Text("No tokens or NFTs.", modifier = Modifier.testTag("hidden-empty"))
        }
        // Tokens whose names look like scams are one folded group, explained once, rather than a row each.
        val (scams, unknown) = hiddenTokens.partition { isLikelyScam(it) }
        if (unknown.isNotEmpty()) {
            SectionHeading("Hidden tokens")
            unknown.forEach { HiddenAssetRow(it, choices, "Show", enabled = !busy, valued = true) { setShown(it.asset, true) } }
        }
        if (scams.isNotEmpty()) {
            var open by remember { mutableStateOf(false) }
            Row(
                Modifier.fillMaxWidth().clickable(role = Role.Button) { open = !open }.testTag("hidden-scams"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    SectionHeading("${scams.size} likely scam token${if (scams.size == 1) "" else "s"}")
                    Text(
                        "Their names or symbols match scam patterns (links, fake rewards), so they are not shown.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Text(if (open) "Hide list" else "Show list", color = MaterialTheme.colorScheme.primary)
            }
            if (open) {
                scams.forEach {
                    HiddenAssetRow(
                        it,
                        choices,
                        "Show",
                        enabled = !busy,
                        valued = true,
                        grouped = true,
                    ) { setShown(it.asset, true) }
                }
            }
        }
        if (hiddenNfts.isNotEmpty() || shownNfts.isNotEmpty()) {
            SectionHeading("NFTs")
            hiddenNfts.forEach { HiddenAssetRow(it, choices, "Show", enabled = !busy, valued = false) { setShown(it.asset, true) } }
            shownNfts.forEach { HiddenAssetRow(it, choices, "Hide", enabled = !busy, valued = false) { setShown(it.asset, false) } }
        }
        if (shownTokens.isNotEmpty()) {
            SectionHeading("Shown tokens")
            shownTokens.forEach { HiddenAssetRow(it, choices, "Hide", enabled = !busy, valued = true) { setShown(it.asset, false) } }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("hidden-assets-error")) }
    }
}

@Composable
private fun SectionHeading(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
}

/** One token or NFT: symbol, name, chain and quantity, with the action that shows or hides it. */
@Composable
private fun HiddenAssetRow(
    asset: AssetValuation,
    choices: List<EvmPlatform>,
    action: String,
    enabled: Boolean,
    valued: Boolean,
    /** In the likely-scam group, whose heading already explains why the name is not shown. */
    grouped: Boolean = false,
    onAction: () -> Unit,
) {
    val rawSymbol = asset.metadata?.symbol ?: if (isEvmNft(asset.asset)) "NFT" else "Unnamed token"
    val rawName = asset.metadata?.name.orEmpty()
    // Metadata matching scam-like patterns is not repeated; the on-chain identity remains available for review.
    val spam = isLikelyScam(asset)
    val unnamed = asset.metadata == null
    val symbol = if (spam) "Likely scam token" else rawSymbol
    val name =
        when {
            spam && grouped -> ""
            spam -> "Its metadata matches scam-like patterns, so it is not shown"
            rawName.equals(rawSymbol, ignoreCase = true) -> ""
            else -> rawName
        }
    val quantity =
        if (isEvmNft(asset.asset)) {
            "Quantity ${asset.amount.atomicUnits}"
        } else {
            asset.metadata?.let { "${quantity(asset.amount.atomicUnits, it.decimals)} ${if (spam) "" else it.symbol}".trim() }
                ?: holdingQuantity(asset)
        }
    Row(
        Modifier.fillMaxWidth().testTag("hidden-asset-${asset.asset.value}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(symbol, fontWeight = FontWeight.SemiBold)
            if (name.isNotEmpty()) Text(name, style = MaterialTheme.typography.bodySmall)
            if (spam || unnamed || isEvmNft(asset.asset)) {
                safeAssetIdentifier(asset.asset)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
            Text(assetChainName(asset.asset, choices), style = MaterialTheme.typography.bodySmall)
            Text(quantity.hiddenIf(LocalAmountsHidden.current), style = MaterialTheme.typography.bodySmall)
            if (!valued) Text("Not valued", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        TextButton(
            enabled = enabled,
            onClick = onAction,
            modifier = Modifier.testTag("hidden-$action-${asset.asset.value}"),
        ) { Text(action) }
    }
}

/** A token whose symbol or name matches scam-like patterns (links, fake rewards). */
private fun isLikelyScam(asset: AssetValuation): Boolean {
    val metadata = asset.metadata ?: return false
    return looksLikeSpam(metadata.symbol) || looksLikeSpam(metadata.name)
}

/** Compact, metadata-independent identifier for an EVM token or NFT. */
internal fun safeAssetIdentifier(asset: AssetId): String? {
    val value = asset.value
    val contract =
        when {
            "/nft:" in value -> value.substringAfter("/nft:").substringBeforeLast(':')
            "/erc20:" in value -> value.substringAfter("/erc20:")
            else -> return null
        }
    if (contract.length != 42 || !contract.startsWith("0x") || contract.drop(2).any { it !in '0'..'9' && it !in 'a'..'f' }) return null
    val shortContract = "Contract …${contract.takeLast(8)}"
    if ("/nft:" !in value) return shortContract
    val tokenId = value.substringAfterLast(':')
    if (tokenId.isEmpty() || tokenId.any { it !in '0'..'9' }) return null
    return "$shortContract · token #$tokenId"
}

private val SITE =
    Regex(
        """[\p{L}\p{N}]\s*[.．。]\s*(com|io|xyz|net|org|app|finance|fi|co|gift|site|top|cc|me|vip|pro|live|info)\b""",
        RegexOption.IGNORE_CASE,
    )
private val LURES = listOf("http", "www", "airdrop", "claim", "reward", "visit", "t.me", "voucher", "bonus")

/**
 * Whether a token's symbol or name reads like a scam airdrop: it names a website, offers a claim or reward, or uses
 * Lisu letters, which scam tokens use to look like Latin capitals.
 */
internal fun looksLikeSpam(text: String): Boolean {
    val lower = text.lowercase()
    return SITE.containsMatchIn(text) || LURES.any { it in lower } || text.any { it.code in 0xA4D0..0xA4FF }
}
