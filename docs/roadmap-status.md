# Product roadmap status

Valroot is a local-first, watch-only portfolio tracker. Android and Linux desktop are the initial hosts. The app does not require a hosted account, subscription or AI service, and it does not handle private keys or sign transactions.

This page summarizes implemented product areas and open acceptance gates. Implementation evidence is not itself acceptance. Consult the linked subsystem contracts for current behavior and limitations. The archive preserves dated plans and reviews.

## Implemented product areas

- **Bitcoin wallets:** public addresses, descriptors and supported xpubs; bounded discovery; staged history acceptance; reorg and interruption handling; refresh and archive/restore. See [Bitcoin wallets](bitcoin-wallets.md) and [chain state](bitcoin-chain-state.md).
- **EVM wallets:** Alchemy-backed EVM chain history and balances, with coverage reporting and documented recovery paths. See [EVM](evm.md).
- **Solana wallets:** finalized wallet history, token balances, stake ownership and rewards through Helius, with coverage limits documented. See [Solana](solana.md).
- **Exchanges and imports:** read-only Bybit, Binance and MEXC connections, HyperCore tracking through an EVM wallet, Valroot CSV import, exchange export import and Ledger Live operations import. See [exchange connections and HyperCore](exchanges.md), [exchange imports](exchange-imports.md) and [Ledger Live import](ledger-live-import.md).
- **Portfolio and ledger:** exact asset quantities, transaction entry and correction, accounting projections, portfolio views and contextual asset/account details.
- **Market data and reporting:** linked asset pricing, market feeds, portfolio insights and notifications, with definitions and provider limits documented in [market data](market-data.md), [insights](insights.md) and [notifications](notifications.md).
- **Local data controls:** encrypted backup and restore, export, privacy lock, device settings and data removal. Android and desktop can [sync encrypted snapshots through a WebDAV server](device-sync.md).

These areas have differing levels of platform, provider and end-to-end evidence. Their presence does not imply every workflow or release gate has passed.

## Planned

- **Exchange futures:** read-only futures tracking for Binance, Bybit, MEXC and Hyperliquid, developed in milestones alongside Phase 8 acceptance ([roadmap](exchange-futures-roadmap.md)). Implemented: the futures store, Hyperliquid perps and Bybit futures by API, Binance, Bybit and MEXC futures files, and the Futures view ([exchange futures](exchange-futures.md)). Open: Binance and MEXC futures APIs, Hyperliquid files, other perp DEXes, combined collateral, futures in Insights, desktop tables, Binance futures with a read-only key, and the packaged release checks. Bybit and Hyperliquid were read from live accounts, and real Bybit, MEXC and Binance futures exports were reconciled with them.

## Open gates

- **UI-model acceptance:** visual approval remains user-owned. UI phases 1–7 have implemented features and open acceptance checks. Phase 8 tracks packaged validation and sign-off. For individual phase status, consult the [UI-model roadmap](ui-model-functional-roadmap.md) and the corresponding phase evidence.
- **Gate D:** open. The [Gate D audit](gate-d-audit.md) tracks connector execution through the registry (architecture phase 7), reconciliation integration (12), descriptor audit (15), and Bitcoin financial acceptance against independent fixtures (20).
- **Release validation:** packaged Android and desktop journeys, accessibility and viewport checks, upgrade/restore compatibility, hosted CI and remaining platform evidence are tracked in [release](release.md) and [validation](validation.md).
- Snapshots and charts passed the 100,000-transaction test under a 64 MiB JVM heap. Detailed accounting and analytics still use a full replay. The live database is plaintext, and chain and exchange coverage depends on the supported formats and provider history. See [validation](validation.md), [release](release.md), and the chain/provider guides.

The [planning archive](archive/README.md) and [review archive](review/README.md) preserve the earlier scope and decisions.
