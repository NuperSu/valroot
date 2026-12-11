# EVM addresses (Ethereum and other chains)

Code: `core/…/evm/` (identity, Alchemy client, decoder, connector, chain state), `core/…/market/CoingeckoCatalog.kt` and `AssetLinkRepository.kt`, and in `EvmService` (`app.evm`) and `LinkedCoinService` (`app.linkedCoins`): `applyChainHistory`, `checkBalances`, `refreshCatalog`, `refreshPrices`, `refreshUsdPrices`, `backfillUsdHistory`; `core/…/market/DefiLlamaPrices.kt`, `core/…/evm/OneInch.kt` and `EvmRecoveredRepository.kt`. Transports: `AlchemyTransport` and `OneInchTransport` in `core/src/jvmSharedMain/kotlin/io/valroot/core/evm/`; `DefiLlamaTransport` in `core/src/jvmSharedMain/kotlin/io/valroot/core/market/`. Tests: `EvmIdentityTest`, `AlchemyTest`, `EvmConnectorTest`, `OneInchTransportTest`, `EvmAssetsApplicationTest`, `CoingeckoCatalogTest`, `AlchemyTransportTest`, `EvmUiTest`.

## Tracking an address

An EVM address is tracked once and covers every supported chain it is used on. It is validated as `0x` plus 40 hexadecimal characters. A mixed-case address must carry a correct EIP-55 checksum, so a mistyped character is caught. It is stored in lower case.

Connect a public address through **Add › Public wallet › EVM address**. The connection also authorizes checking that address with Hyperliquid. When Hyperliquid recognizes an account or subaccount, the wallet includes its HyperCore spot history and spot–perps transfers. HyperCore needs no API key. Add an Alchemy key in Settings › Provider access to enable EVM chain history.

## Provider

History comes from Alchemy, using the user's free key from alchemy.com. In the Alchemy dashboard the networks used must be enabled for the key's app. The key stays on the device, is not part of backups, and is never shown in messages. Requests need the EVM consent; Alchemy receives the address and the device's IP address. The host paces requests at 5 per second and pauses after a rate limit.

- **Transfers By Wallet** lists transfers: native coin, ERC-20, ERC-721 and ERC-1155. Contract-made (internal) transfers are listed on Ethereum, Base and Polygon only.
- **Tokens By Wallet** gives native and ERC-20 balances.
- **Per-network JSON-RPC** gives transaction receipts (fee and status) and the count of transactions an address has sent.

Supported chains: Ethereum, BNB Smart Chain, Base, Polygon, Arbitrum One, OP Mainnet, Gnosis, Celo, Ronin and HyperEVM ([below](#hyperevm-chain-999)).

### 1inch (optional)

A 1inch key (free from business.1inch.com, Settings › Provider access) adds what Alchemy does not list. It is a device setting like the Alchemy key. 1inch receives the address and the device's IP address. Requests are spaced 1.1 seconds apart, within the free plan's 60 a minute. 1inch's public API terms limit free use to personal use; each user brings their own key.

- **History** (`/history/v2.0/history/{address}/events`, up to 10,000 events per request, paged by time) finds transactions in which a contract paid the address native coin, and lists the tokens 1inch shows for the address. Valroot repeats the boundary timestamp between pages. If a full page cannot advance past that timestamp, the refresh reports a gap.
- **Traces** (`/traces/v1.0/chain/{chain}/block-trace/{block}/tx-hash/{hash}`) give every call of such a transaction with its value.
- **Not used:** 1inch's fees and amounts. Checked against receipts, its fees differed on BNB Smart Chain and Arbitrum and left out the L1 data fee on Base and OP, and its history missed a 23.3 POL payment on Polygon.
- Served on Ethereum, BNB Smart Chain, Polygon, OP, Arbitrum, Gnosis and Base; not on Celo or Ronin.

## What a refresh reads

- **Discovery:** on the first refresh and then weekly, balances and newest transfers are read in groups of five networks. They add the chains the address has used; chains the user chose are kept.
- **Skip check:** per chain, the newest transfer (plus the newest contract-made transfer where listed) and the sent count. If they equal the saved head, nothing else is read: two or three small requests per chain.
- **Full read:** otherwise every transfer page is read, then receipts for transactions the address may have sent. The history is applied in one database transaction, and the balances are then checked. "Recover full history" forces a full read.
- **1inch check:** with a 1inch key, its history is read on a full read and at least every 6 hours, even when Alchemy shows nothing new, since a contract can pay the address in someone else's transaction. A found payment triggers a full read.
- **Closable gaps:** an unchanged chain is also read in full while its note reports sent transactions still to be searched for, or contract payments not listed when a 1inch key is set.
- **Failures:** a network that fails or times out applies nothing, and the chain shows the error.

## Decoding

- **One activity per transaction and tracked address,** with net movements per asset. A transfer between two tracked addresses is two activities, which can be linked like any transfer.
- **Fees:** paid by the address that sent the transaction, according to the receipt. The fee is gas used × effective gas price, plus the L1 data fee on OP-stack chains such as Base and OP. A transfer that appears to come from the address but was sent by someone else (address poisoning) costs this address nothing.
- **Failed transactions:** a failed transaction found through a receipt moves no value but still costs its fee.
- **Tokens:** ERC-20 amounts use the token's decimals. When Alchemy lists a transfer without them, the registered token's decimals are used, or else the contract's `decimals()` at the newest such transfer's block. A provider error fails the chain's read so it is retried; a contract that states no decimals has its transfers left out of history, with a note on the chain; it is asked again on each refresh, even when nothing new was listed, and history is read again once it states them. NFTs are one asset per contract and token ID. Token names are cleaned of invisible and direction-changing characters used in look-alike scams, on every chain including HyperEVM.
- **Accounting:** decoding preserves observed movements; the accounting service uses saved treatments where present and automatic defaults otherwise. Unclassified movements use saved market prices at the activity time when available, and market-valued basis is marked estimated. Missing prices or unsupported classifications leave affected basis or gains unknown; observed swap legs alone do not establish complete accounting.

## Coverage gaps, shown per chain

- **Unlisted sent transactions:** Alchemy lists transfers, so a sent transaction that moved nothing (such as a failed call) is not listed. Every nonce up to the sent count belongs to one transaction, so each nonce no listed transaction uses is searched for:
  - The nonces of the listed sent transactions come from `eth_getTransactionByHash`.
  - A binary search over the address's historical transaction count (`eth_getTransactionCount` at a block, archive state) finds the block where the count passes the nonce, about 30 requests.
  - That block's transaction from the address with that nonce, and its receipt, give hash, fee and status. It is recorded with the source `nonce-search`.
  - At most 3 nonces are searched per chain and refresh. A nonce with no such transaction in its block (for example used by a delegation authorization) is recorded as not found and not searched again; the chain reports it as "could not be found on the chain".
- **Contract payments:** where Alchemy has no contract-made transfer list (BNB Smart Chain, Arbitrum, OP, Gnosis, Celo, Ronin):
  - With a 1inch key, each transaction in which 1inch's history shows a contract paying the address is traced once. Every successful `CALL` or `SELFDESTRUCT` inside it that moves native coin to or from the address is an internal transfer, identified by its order in the call tree and recorded with the source `1inch-trace`. Calls inside a failed call do not count; delegate and static calls move no value.
  - The transfers join their transaction's activity, so swap proceeds are part of the swap. A payment in a transaction Alchemy did not list is its own deposit.
  - Traces and searched nonces are saved in `evm_recovered`, which backups include.
  - Without a key, the chain says "Payments made by contracts are not listed on this chain", with a hint where 1inch could recover them.
- **Staking withdrawals** on Ethereum and Gnosis are not available. The decoder supports them for a provider that supplies them.
- **Native balance:** whatever the steps above cannot recover leaves the native coin off: contract payments without a 1inch key, sent transactions not found, staking withdrawals.
  - After each balance read, the ledger is brought to Alchemy's native balance with adjustments, shown as "Adjustment".
  - Wherever the running balance would fall below zero, the missing amount is an inflow 1 ms before that transaction, the latest moment it can have arrived. History therefore never goes negative.
  - The remaining difference follows 1 ms after the chain's last transaction.
  - Each read recomputes the adjustments. Accounting values an inflow at a saved historical market price when available and marks the resulting basis as estimated.
  - A chain whose last check left a difference is read again even when nothing new was listed.
- **Balance check.** After each full read, Valroot compares the recorded balance of each listed token with Alchemy's balance. It skips hidden assets, since spam tokens' events need not add up. Valroot flags the affected chain when balances differ.
  - When Alchemy's token list is complete (it returns no page key), a token the ledger holds and Alchemy does not list counts as a balance of zero. Alchemy documents no way to fetch a further page, so with a page key only listed tokens are compared.
  - On HyperEVM every token the ledger knows is read on the chain, so all of them are compared except those whose balance could not be read.
- **Rebasing tokens:** Lido stETH, ether.fi eETH, Origin Dollar and Ampleforth on Ethereum change balance without transfers.
  - On every refresh, including one with no new transfer, the ledger is brought to Alchemy's balance with one activity at the time of the check.
  - Growth of a yield token is a reward; other changes, including Ampleforth's supply adjustments and Lido's 1–2 wei transfer rounding, are adjustments.
  - Valroot books rewards when it detects them, so earlier chart points show the transferred amount.

## Assets and coins

- **Assets are exact per chain:** `eip155:<chain>/native`, `eip155:<chain>/erc20:<contract>` and `eip155:<chain>/nft:<contract>:<tokenId>`.
- **CoinGecko links:** CoinGecko's keyless catalog (`/asset_platforms` and `/coins/list?include_platform=true`) links these assets to coins. ETH on Ethereum, Base and Arbitrum is therefore one coin, with a per-chain breakdown on its page.
  - The breakdown, and Portfolio rows that share a symbol, name where each asset is: its chain, or for an exchange balance (`coin:`) the exchanges holding it, from the accounts' exchange connections. HYPE on HyperEVM and on HyperCore are two balances, "HyperEVM" and "Hyperliquid"; a coin held in an account without an exchange connection reads "Exchanges".
  - The catalog is cached on the device for a week.
  - A contract listed under two coins on one chain is never linked.
  - Native coins take their symbol and name from CoinGecko.

## Hidden tokens

Tokens without a CoinGecko coin, and all NFTs, start hidden, because unsolicited tokens are often scams. The same holds for Solana tokens no CoinGecko coin is linked to (airdrops such as PUMPDROP).

With a 1inch key, a token with a CoinGecko coin also starts hidden when 1inch's history leaves it out, since 1inch omits tokens it rates as scams (junk airdrops, for example). The listing of every tracked address on the chain must be at least an hour newer than the token's first movement, so a token newer than the listing is not judged.

Exchange tokens CoinGecko does not list (`unlisted:<exchange>:<symbol>`, such as airdrops on Hyperliquid) start hidden too: they have no identity or price.

Hidden assets stay in the ledger and in accounting but are left out of values and totals, and are listed for review. Tokens with scam-like names (links, fake rewards) are one folded group, "N likely scam tokens", explained once; opened, it identifies each by a short contract address, as the list does for unnamed tokens. NFT rows also include their token ID. Showing or hiding an asset is the user's choice and is kept in backups.

## Prices

- **Sources:** linked coins (and wallet Bitcoin) are priced by CoinGecko first and DefiLlama's keyless coin API (`coins.llama.fi`, addressed by CoinGecko coin ID) as the fallback, in US dollars; see [market data](market-data.md#price-sources). One price is recorded for every asset linked to the coin. NFTs and unlinked tokens have no value.
- **Current prices:** CoinGecko's `/simple/price` and DefiLlama's `/prices/current`, 50 coins per request each.
- **CoinGecko history (`/coins/{id}/market_chart`):** once per coin, a year of daily prices and then 90 days of hourly prices, 6.1 seconds apart without a key and 0.7 seconds apart with a Demo key (100 calls a minute); desktop runs make up to 24 requests and Android runs 12. Each request takes the price gate on its own connection and the waits run outside it, so price checks, order books and restores are not held up. The keyless API offers one year.
- **DefiLlama history (`/chart`):** each linked coin the ledger has moved, including coins sold since, gets daily prices from a day before its first movement to now, then hourly prices for the last 90 days. It values what CoinGecko's year does not reach.
  - A request returns at most 500 points, so a coin needs one daily request per 500 days. Held coins come first.
  - The covered range per coin and period is saved; each range is fetched once, and a range ending more than a day ago is extended to now.
  - Requests are one second apart. On desktop a background run makes up to 600 and waits out a rate limit twice; on Android each refresh makes up to 40.
  - A coin DefiLlama does not know, or days before its first price, stay without a value.
- **New assets of a covered coin:** history is fetched per coin but saved per asset, so the coverage records which assets it included. An asset that joins a coin later (another chain, a token shown again, wallet Bitcoin next to exchange Bitcoin) makes both histories fetch again once for all the coin's assets.
- **Logos:** Linked coins' logos come from one `/coins/markets` request by coin ID, kept for a week. Each linked asset shows its coin's logo.

## Portfolio chart

A chart point sums the holdings that have a fresh price at that time. A holding without one, such as a coin whose history is still being fetched, is left out. The point inspector says how many assets have no price. A point has no value only when no holding has a price. Money-weighted return in Insights measures holdings with prices at every required point and excludes holdings with missing prices or incomplete activity history, with a coverage explanation.

## Limits

- **Not decoded:** DeFi positions, liquidity tokens and bridges (L3).
- **History length:** Valroot rejects histories longer than 400 pages per list.
- **Unsupported chains:** chains outside the list above cannot be tracked.

## HyperEVM (chain 999)

Code: `core/…/evm/HyperEvm.kt` (requests and parsers), `HyperEvmSync.kt`, `Etherscan.kt`; transports `HyperEvmSystemTransport` and `EtherscanTransport` in `core/src/jvmSharedMain/kotlin/io/valroot/core/evm/`. Tests: `HyperEvmSyncTest`.

HyperEVM is a chain of the same EVM address. It is found by discovery or chosen like any other, and HYPE is its native coin (`eip155:999/native`, linked to `coin:hyperliquid` through CoinGecko's `hyperevm` platform). [HyperCore](exchanges.md#hyperliquid-hypercore) activity is fetched separately for the same wallet. Transfers between the two can settle at different times, so Valroot suggests them for review when the evidence supports both sides.

**Alchemy, per network.** Alchemy's wallet-wide transfer list does not cover HyperEVM, so `alchemy_getAssetTransfers` is asked per network, once for transfers to the address and once for transfers from it (coin and ERC-20; NFTs are not read here). Each stream is read oldest first in fixed ranges of 5,000,000 blocks up to the block that is newest when the refresh starts. A page can end inside a block, so the transfers of every block before the page's last one are saved with the stream's progress through that block and its hash, in one transaction, in `evm_recovered` (kinds `hyperevm-transfer`, `hyperevm-progress`, `hyperevm-block`); the last block's transfers are held until a later page or the range's end completes it. Nothing is therefore saved beyond its checkpoint, and a refresh that runs out of its 300 requests continues at the unfinished block (whose pages are read again). A saved transfer beyond its stream's checkpoint (as an earlier version could leave) is dropped before reading, so the block is read again cleanly. The target block's hash is read before the first page and again, in a request of its own, after each page and its checkpoint header; if it changed, the chain moved while the page was read, so the page is not saved and the refresh fails, to be read again next time. When a saved block hash no longer matches the chain (a reorganisation), or "Recover full history" is used, everything derived from the chain is read again: transfers and progress, credit checks, Etherscan payments, gaps and cursor, sent transactions found by nonce and saved positions.

**History** is derived from every saved transfer up to the block both streams have reached, with the same rules as other chains: receipts for what the address sent give the fee (once per transaction), status and position; sent transactions no transfer lists (approvals, failed calls) are found by nonce search, at most three per refresh, and until then the chain says their fees are not counted yet. Swaps are trades only when both legs are observed. When Alchemy omits a token’s decimals, history uses the contract’s `decimals()` result. A provider error pauses history projection until a later refresh reads the result. A contract whose `decimals()` reverts or answers no number from 0 to 255 states no decimals: that token’s transfers are left out of history, with a note on the chain, while the rest is applied, and its `decimals()` is read again on each refresh.

**HyperCore credits.** HYPE from `0x2222…2222` and tokens from `0x20…<token index>` are credits from HyperCore, made by system transactions. Each is looked up among its block's system transactions on HyperEVM's own RPC (`eth_getSystemTxsByBlockNumber` at `rpc.hyperliquid.xyz/evm`, which receives block numbers only; batches wait so that no minute holds more than 90 block lookups, under its limit of 100 requests a minute per IP address however batches are counted), matching sender, recipient and amount; hashes are not compared, since providers hash system transactions differently. Results are saved (`hyperevm-credit`); a credit not found there is reported on the chain, not dropped.

**Balances** of HYPE, of every token saved history moves, of every token Alchemy lists as held and of every token recorded before are read at the block that was newest when the refresh started (`eth_getBalance`, `balanceOf`; decimals Alchemy does not know are read with `decimals()`). Only an encoded number is a balance: an error or an empty answer (`0x`) leaves the token's last amount, so a token leaves the holdings only when its balance is read as zero. They are recorded as the address's current holdings on HyperEVM (`balance_observations`, provider `hyperevm-rpc`) on every refresh, whether history has reached that block, is still being read or failed, and even when Alchemy cannot list held tokens, and the portfolio shows them in place of what history adds up to there, so a payment history misses is still in the portfolio. Once history has reached the block they are compared with the ledger and a difference is reported on the chain. The check is pending, never a match or the previous difference, while history is still being read, when held tokens cannot be listed, when the block's state cannot be read, or when a token's balance or decimals cannot be read; such a token keeps the amount last recorded for it. History is not changed: nothing is added to make it match, cost basis comes from history alone, and a matching balance does not show that history is complete.

**Contract-made HYPE payments** (such as swap proceeds paid by a router) are not listed by Alchemy, and the chain says "HYPE paid to this wallet by contracts, such as swap proceeds, may be missing". With an optional Etherscan key (Settings › Provider access; HyperEVM needs Etherscan's Lite plan or above from December 1, 2026), Etherscan's `txlistinternal` for the address is read on a cursor of its own and saved with it (`hyperevm-internal`, `hyperevm-internal-progress`), window by window: windows start at 5,000,000 blocks, halve while an answer is full (10,000 results) and grow again after. A single block whose answer is still full is saved as read and recorded as a gap, which the chain reports until a reset. Reverted calls, and top-level calls that repeat the coin transfer Alchemy lists, are left out, and each payment joins its transaction once. A missing key, a plan without HyperEVM, a rate limit or an outage leaves the Alchemy history as it is and the note in place, with the reason.
