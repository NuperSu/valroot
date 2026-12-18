# Valroot expansion: verification scope

The expansion keeps the native Android and Compose desktop apps, Kotlin shared code, and the local watch-only ledger. It does not add a Valroot server or any ability to sign, trade, or transfer funds.

## Coverage matrix

| Workstream | Implemented in this expansion | Meaningful remaining limits |
| --- | --- | --- |
| Navigation and Analysis | Direct Analysis, configurable navigation and startup, dated performance, BTC benchmark, and UTC day calendar. | Calendar percentage uses only days without external flows. Sampled value records are not true intraday extrema. This does not complete every performer ranking or analytics proposal. |
| Time Machine | Read-only at a selected instant; recorded holdings, account/asset drill-down, history, fees/rewards and historical lots. | Only local supported history and saved prices are used. Unexplained provider balances and unsupported historical marks are gaps. No future observations or live balance substitution. |
| Cost basis | Exact FIFO, LIFO, HIFO and weighted average; replay, chronological cost checks and scoped transfer continuity. | Policy choices are not tax advice. Provider gaps, unresolved classifications and unsupported asset migrations remain explicit. |
| Exchanges | Existing Bybit, Binance, MEXC and address-based Hyperliquid remain in scope. Binance Convert now splits capped history pages and exposes irreducible gaps. | These are not complete exchange accounting exports. No new private account connector is claimed. Use the [exchange integration limits](exchanges.md) and [futures coverage](exchange-futures.md) for per-endpoint support and caveats. |
| Blockchains | Existing Bitcoin descriptor/address, EVM and Solana inputs feed reconstruction. Malformed Solana staking rewards stay retryable instead of being recorded as absent. | No claim of complete cross-chain data or historical staking. See [Bitcoin](bitcoin-wallets.md), [EVM](evm.md), and [Solana](solana.md) for coverage. No additional chains are enabled merely by adding reporting. |
| DeFi and staking | Existing recognized rewards can be inspected historically. | No new reliable Aave, concentrated liquidity, native staking, or full stETH/rebasing reconstruction. Do not count a receipt token and its underlying as independent balances. |
| Markets | Existing public market feeds, locally filtered market-cap heatmap, saved-only USD/EUR/GBP/BTC reporting with explicit price gaps. | No new canonical data vendor, market-wide capitalization/dominance index, or official altcoin season metric. Heatmap is not the whole market. |
| Polymarket | Explicit public funding-wallet lookup against Data API v2; open and redeemable positions, closed positions, recent provider events and cursor pagination. | No API key, orders, collateral totals, market resolution replay, or inclusion in portfolio totals. Fixture-verification is not reconciliation against a real customer's account. |
| WebDAV | Independent edits merge by selected safe fields; unchanged strong ETags avoid downloads but authenticate the local cached archive; recognized rollbacks require review. | Full encrypted snapshots still transfer when changed, not row deltas. Unknown or evicted rollback cannot be detected reliably on all devices. No new QR pairing or automatic backup scheduling. |
| Privacy | Existing lock/key protection remains; Android 13+ screenshot/casting setting, Recents suppression, and new analysis amounts redacted. | No whole-database encryption; protect the device and use independent encrypted backups. No claim of system-level desktop screenshot blocking. |
| Platforms | Android build targets and native Linux Desktop, including an opt-in tray with ordinary Close as the default. | No iOS app binary, no Windows/macOS execution claim, no Android widget delivery. |

## Reproducible index microbenchmark

`./gradlew :core:historyIndexBenchmark` builds a deterministic effective ledger with four accounts and eight assets, then compares **64 identical point-in-time balance queries**. Indexed and direct scans must agree exactly at every timestamp, before and during timing. Five rounds alternate which method runs first; each number is the per-64-query median. Construction is a separate, single cold measurement.

Observed on a Linux x86-64 cloud guest, AMD EPYC 9V74 host CPU model, 9 vCPUs visible and about 9.7 GiB RAM, OpenJDK 25.0.5.1. Workload is generated in memory. It does **not** measure database I/O, pricing requests, UI, native heap activity, lot replay or end-to-end startup.

| Effective events | Index construction | Repeated full prefix scans | Warm index |
| ---: | ---: | ---: | ---: |
| 1,000 | 19.12 ms | 6.51 ms | 5.46 ms |
| 10,000 | 80.72 ms | 36.48 ms | 4.88 ms |
| 100,000 | 264.57 ms | 480.10 ms | 9.34 ms |

Treat these measured times as directional. Platform, heap, ledger complexity and other activity affect them, and a cold one-off query may not repay the construction cost.
