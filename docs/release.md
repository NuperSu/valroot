# Release 1.0.0 — limits and recovery

Valroot 1.0.0 is a local-first, watch-only portfolio tracker for Android (8.0 and later) and Linux desktop. It has no account and no server. This page states what the release supports and how to recover data.

## Builds

- **Android:** `./gradlew :androidApp:assembleRelease` builds an R8-shrunk APK. It is signed with the release key named by `~/.config/valroot-release/signing.properties` (or the file given with `-Pvalroot.signing=<file>`: `storeFile`, `storePassword`, `keyAlias`, `keyPassword`). The key's certificate must match the SHA-256 fingerprint in `androidApp/release-certificate.sha256`. A missing or incomplete configuration, or a different key, fails the build at its first step. `-Pvalroot.signing=debug` signs a release build with the debug key instead; CI uses it, and such an APK must never be installed over a release copy. An app signed with one key cannot be updated by an APK signed with the other: switching keys requires uninstalling, which erases the app's data, so restore from a backup afterwards. Keep a copy of the release key; without it, installed copies can no longer be updated.
- **Desktop:** `./gradlew :desktopApp:createDistributable` builds a self-contained folder with its own Java runtime (`desktopApp/build/compose/binaries/main/app/Valroot`). `packageDeb` builds a Debian package where `dpkg` is available; `packageUberJarForCurrentOS` builds a single JAR that needs Java 25. Desktop data lives in `~/.local/share/valroot`.

## Supported sources

All sources are read-only. Each source's coverage is shown on its account, and amounts whose history is incomplete stay out of measured values and returns.

- **Bitcoin mainnet**, watch-only. Accepted inputs: single addresses, mainnet `xpub` keys (native SegWit receive and change branches) and the descriptors `addr`, `pkh`, `wpkh` and `sh(wpkh)` with unhardened derivation. Legacy and nested-SegWit extended-key versions (`ypub`, `zpub`), Taproot descriptors and multipath syntax are not accepted; see [wallets](bitcoin-wallets.md). Key handling uses ACINQ's bitcoin-kmp with libsecp256k1. History comes from an Esplora-compatible API: blockstream.info by default, failing over to mempool.space while it is unavailable; a custom endpoint is used alone and must answer as Bitcoin mainnet. Providers are trusted: Valroot checks the consistency of what they return (block continuity, reorganisations, UTXO comparison), but cannot prove that a provider returned every transaction.
- **EVM addresses** on Ethereum, BNB Smart Chain, Base, Polygon, Arbitrum One, OP Mainnet, Gnosis, Celo, Ronin and HyperEVM, through Alchemy with the user's free key ([EVM](evm.md)). HyperEVM holdings come from the chain's RPC balances; while they differ from the recorded history, open cost basis, unrealized gains and measured returns of the affected holding are unavailable, and no activity is invented to close the difference. HYPE payments made by contracts may be missing unless an optional Etherscan key is added.
- **Solana addresses**: SOL, fungible SPL and Token-2022 tokens and native staking, through Helius with the user's free key ([Solana](solana.md)). Confidential transfers, interest-bearing and scaled display amounts, fee-authority claims, liquid-staking protocol accounting, NFTs and name resolution are not covered.
- **Exchange accounts**: Binance, Bybit and MEXC through read-only API keys, and their history exports (Binance ZIP/CSV, Bybit ZIP/CSV, MEXC XLSX) with preview, receipts and undo ([exchanges](exchanges.md), [exchange imports](exchange-imports.md)). History older than an exchange's API keeps is filled from imports or shown as an opening. Futures are kept as read-only records in the Futures view (Bybit by API and files, Binance and MEXC by files; [exchange futures](exchange-futures.md)) and stay out of totals and accounting; transfers between spot or funding wallets and futures are shown as flows.
- **Hyperliquid (HyperCore)** through the EVM wallet connection: spot balances, trades with fees, deposits, withdrawals and transfers, spot–perps transfers as futures flows, and perp positions, fills, funding and orders in the Futures view ([exchanges](exchanges.md#hyperliquid-hypercore)). HyperCore needs no API key. Balances are reconciled only for complete history in standard account mode. Unified and portfolio-margin collateral is shown separately.
- **CSV import** of transactions in Valroot's template, with explicit account, currency, fee and asset choices ([CSV import](csv-import.md)).
- **Duplicates**: repeating a refresh or an import keeps the same activity. Wallet records are identified by chain, address and transaction, and by log, trace, output or event within one transaction, so two equal movements in one transaction both count. Both sides of a transfer between your own watched accounts link by their shared transaction and keep the lot's cost. An overlap between sources is merged only when the evidence identifies one movement; otherwise both stay and can be reviewed.

New source families plug into the connector registry (`SourceConnector`).

## Prices and market data

- Values are shown in US dollars only for now ([currencies](market-data.md#currencies)). Prices come from CoinGecko first, with Kraken and then DefiLlama as fallbacks ([price sources](market-data.md#price-sources)). Market lists, trending coins and alerts use CoinGecko's top-250 list without a key; an optional free Demo key raises CoinGecko's limits ([market data](market-data.md)).
- Order books are Kraken's, for one pair, refreshed every 10 seconds while open ([order book](order-book.md)).
- A missing or stale price is shown as missing, never estimated.

## Accounting

- FIFO per owner, account and asset, in the portfolio currency. Transfers between your own accounts, through reviewed links or links found from a shared on-chain transaction, keep each lot's cost and age; other arrivals and departures count at their market value at the time.
- A transaction without a classification, or priced in another currency, leaves its cost basis and gains unknown rather than guessed. Rewards may optionally count with zero cost.
- Returns are money-weighted ([insights](insights.md)). No tax-jurisdiction rules, reports or filing are provided.

## Notifications

Alerts and notifications use CoinGecko's top-250 list and are checked at intervals, not continuously: every 5 minutes while the desktop app is open, and about every 15 minutes on Android, which the system may delay to save battery ([notifications](notifications.md)). Notifications on the Android lock screen never show amounts. A notification the system fails to show is not resent.

## Privacy and storage

- Everything stays on the device. The providers you enable receive what they need: the Bitcoin provider, Alchemy, Helius, Etherscan and Hyperliquid your addresses and IP address; each exchange its API key and IP address; Kraken and CoinGecko price and market requests and your IP address. Wallet addresses are never sent to Kraken or CoinGecko. API keys are sealed with a device key and never included in backups.
- The live database is plaintext SQLite. The privacy lock protects the screen, not the file; use full-disk encryption. After five wrong lock passwords in a row each attempt waits, from 30 seconds doubling up to 15 minutes; restarting the app resets the count. Backups are encrypted with a password you choose.
- Desktop refresh and notification checks run only while the app is open.

## Recovery

- **Back up:** Settings › Devices & Data › Back up creates an encrypted file. It contains accounts, wallets, transactions, corrections, rules, links, alerts, notification history, CSV import receipts and settings; it does not contain market caches, API keys or the lock password.
- **Restore:** Settings › Devices & Data › Restore checks the password and the whole file (structure, row counts, foreign keys) in a staging database before replacing local data, then opens the restored database with SQLite's full integrity check. Restore requires a backup with the current schema version. A wrong password, an incompatible schema or a damaged file leaves current data intact, and so does a failure before the restored file replaces the live one (no space for the staging file, a failed rename). If the database cannot be reopened after the replacement, the restore reports success and asks to reopen the app, which then loads the restored data.
- **Updates:** a new version adds the tables and columns it needs when it opens the database; an update stopped part way (the app killed, the disk full) finishes on the next start without losing data.
- **Forgotten lock password:** the lock screen offers to erase this device's data and remove the lock after typed confirmation. Data can then come back only from a backup.
- **Wrong or partial Bitcoin history:** Accounts › Recover full history fetches the history again from the provider; an interrupted sync resumes without accepting partial data.
- **Moving to the release key on Android:** back up, uninstall the debug-signed app, install the release APK, restore.

## Known limits

- The synthetic 100,000-transaction wallet completes Bitcoin refreshes, portfolio snapshots and chart samples under a 64 MiB JVM heap. Portfolio gains, FIFO accounting and detailed analytics can require more memory because they still replay the full history. See [large-wallet validation](validation.md#large-wallet-snapshot-and-history--2026-12-03).
- Duplicate decisions are honoured by holdings, accounting and export, but there is no screen to review duplicate suggestions; transfer links are reviewed in the transfer review.
- Screen-reader labels, roles and 48 dp touch targets are tested on desktop, and every interactive element of the main Android screens has a spoken label; a full TalkBack walk-through on a phone has not been done. Charts give a spoken summary of their range, change, low and high (percentages only while amounts are hidden).
- The Advanced-mode coin dialog keeps its unavailable Alerts and Order book tabs; the main coin page has working ones.
