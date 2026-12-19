# Product contract

This contract maps the crypto-first roadmap to the current application. It defines product language and capability boundaries; it does not certify release readiness. See [UI map](ui-map.md), [design direction](design-direction.md), and [validation](validation.md) for presentation plans and executed checks.

## Invariants

Valroot is a watch-only, local-first portfolio tracker. It accepts public tracking information and manual records, never recovery phrases, private keys, signing requests or custody of funds. Android and Linux desktop share domain logic and presentation; platform hosts own scheduling, file access, notifications and secure credential storage.

Local portfolios, exact accounting, manual entries, offline access, backup, export and user-configured integrations remain free capabilities. A future managed service may charge for remote data access and quotas. Subscription expiry, provider failure or service shutdown must leave saved local data accessible. Managed service and billing are future capabilities, not prerequisites for current workflows.

Financial quantities and money remain exact. Missing quotes, history, acquisition basis and ordering evidence remain visible. Portfolio value, price change, contributions, realized/unrealized P&L and money-flow-adjusted performance are distinct metrics. A historical value chart is not evidence of investment return.

An owner, portfolio, account, tracking target, wallet-software brand, network, connector and provider represent different identities. A brand label cannot add a balance. Wallet containers organize derived addresses; balance-bearing leaf identities must not be counted twice. Display scope must not silently establish accounting ownership or basis-pooling policy.

## Capability inventory

“Supported now” means a workflow exists in the inspected application, subject to its documented limits. “In progress” describes this roadmap's planned work, not an implemented feature or completed acceptance gate. See [Milestone D](milestone-d.md) for remaining original-plan gates.

| Area | Supported now | In progress: next planned changes | Later |
| --- | --- | --- | --- |
| Local tracking | Owners, account groups, portfolios, Bitcoin mainnet addresses, bounded descriptor/xpub import and discovery, EVM and Solana addresses, HyperCore spot activity through connected EVM addresses, Bybit, Binance and MEXC exchange accounts, archive/restore | Clearer account/target hierarchy | Additional chain families |
| Connection | Public Bitcoin/EVM/Solana input validation, source-specific provider consent, Bybit and Binance permission checks, refresh and recovery actions | Separate saved/validated/connected/synced status; structured per-target progress | Generalized provider routing |
| Portfolio | Exact quantities, priced subtotal with missing/stale price notices, portfolio selection, historical value chart and asset-list filters | Dashboard grouping, accessibility and full traceability | Richer grouping and interactive comparisons |
| Activity | Search, account, kind, network and status filters, pagination, movements, provenance, corrections, rules and reconciliation review | Preserve workflows through presentation extraction; audit scope of every action | Additional date filters and broader source decoders |
| Prices | Manual saved quotes, CoinGecko prices first with automatic Kraken Bitcoin prices and DefiLlama as fallbacks, freshness/provenance and Kraken rate-limit backoff | Explicit valuation coverage model and broader provider-limit UX | Global token resolution, additional market providers and optional benchmarks |
| Accounting | [FIFO, LIFO, HIFO and weighted average](accounting-methods.md), automatic and saved treatments, estimated market-valued basis, lot reports, money-weighted return, Bitcoin benchmark and metric-specific missing-data explanations | Explain metric-specific coverage and basis continuity | TWR/drawdown and jurisdiction-specific tax matching rules |
| Privacy and storage | Local SQLite, app privacy lock, encrypted backup/staging restore, CSV import with preview/deduplication and undo, CSV export, offline saved data, [encrypted WebDAV device sync](device-sync.md) | Preserve migration/restore compatibility and improve diagnostics | — |
| Scheduling | Android foreground manual sync and best-effort WorkManager; desktop refresh while open; saved favorites, price alerts and host notifications | Structured lifecycle/status integration | Broader notification providers |
| Onboarding | Initial setup and supported wallet, exchange, manual-entry and file-import workflows; explicitly tagged sample data | Deterministic resumable source wizard after presentation foundations | Optional assistant presentation |
| Commercial/AI | No required account, subscription or AI model | No production service implied by this contract | Optional managed data, billing, scoped AI and optional desktop MCP |

The connector registry’s execution interface is history-focused. Concrete wallet, exchange and file-import workflows provide source-specific validation, consent and supported actions; their limits are documented in [Bitcoin wallets](bitcoin-wallets.md), [EVM](evm.md), [Solana](solana.md) and [exchanges](exchanges.md). Registry metadata alone does not promise generic discovery, balances, imports or health checks.

## Status vocabulary

Each badge must name its scope and supporting evidence. The same source can be saved, have stale prices and have incomplete accounting simultaneously.

| Term | Required meaning and evidence | Safe UI language |
| --- | --- | --- |
| Saved | Configuration was persisted locally. No network success is implied. | “Saved on this device” |
| Validated | Public input matches the supported grammar/network. No ownership or history completeness is implied. | “Ready to sync” |
| Read-only | The accepted input supports observation without signing. Bybit and Binance verify permissions. MEXC users configure read-only keys because its API does not report permissions. | “Public tracking information only” |
| Connected | The named provider successfully served a supported request for the named source/target; retain observation time. | “Provider reached · checked at …” |
| Synced | A requested scan finished validation and its accepted state was committed. Show source, scope, observation time and limitations. | “Refresh accepted · history coverage partial” |
| Priced | A usable saved quote exists for that asset, quote currency and valuation time. Identify manual/provider provenance and freshness. | “Priced using … · observed …” |
| P&L complete | The specific scoped metric has sufficient acquisitions/disposals, basis, fee treatment, ordering and quotes. No unresolved inputs affecting it remain. | Use a completion claim only when the metric's evidence supports it; otherwise show “Unknown basis” or “Provisional ordering” |
| Current | The observation meets an explicit freshness policy for the displayed fact. Show timestamp and policy; connectivity is insufficient. | “Observed …” / “Stale quote” |

The current snapshot marks history coverage `UNKNOWN` before a successful refresh and `PARTIAL` afterward. A successful host operation must not promote it to complete. A consistent provider scan does not independently prove that the provider supplied every historical event. Known zero is displayed as zero only when the relevant projection supplies that quantity; unavailable value is displayed as unavailable.

## Independent state dimensions

- Operation: idle, running, accepted, failed or interrupted.
- Source evidence: unknown, partial or sufficient for the requested scope, with provider and accepted chain anchor where applicable.
- Valuation: priced/unpriced, fresh/stale and manual/provider provenance per asset and time.
- Accounting: available, partial, unknown or provisional, with reasons per metric.
- Access: consent required, allowed, permission denied, authentication required or quota limited where implemented.

Do not infer these dimensions from one success callback, nonzero asset count or absence of an error. The existing host `SyncStatus` is an operation indicator, not a completeness model.

## Reference and compatibility boundaries

CoinStats screenshot descriptions inform discovery, navigation and information hierarchy. The actual ten images were not available in this repository audit; mappings are description-derived until the images are reviewed. Valroot wording, components, marks and visual assets must be original or appropriately licensed.

Wealthfolio is a selective reference for financial metrics, dashboard/allocations, lot-method UX and optional AI/provider tooling. Financial implementation work must pin and inspect its implementation/tests and produce independent crypto-native Kotlin designs. It does not replace Valroot's chain evidence, ledger, identity or architecture.

Presentation extraction preserves existing actions and navigation, facade behavior, persisted IDs, database contents and backup compatibility. Any later schema change requires versioned forward migration and reopen/restore evidence. Proposed screens must consume implemented projections; unsupported metrics and source types stay hidden or explicitly informational.
