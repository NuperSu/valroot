# Roadmap: make the uiModel design the working Valroot application

Planning baseline: 2 November 2026. This is an implementation and acceptance plan, not a claim that the current frontend reproduces the model or that the financial backend is complete.

## Outcome

Deliver the application shown in `uiModel`, with its actual screen composition, information hierarchy, charts, rows, transaction cards and forms backed by real services. Similar colors, navigation labels and button placement are insufficient. Preserve local databases, identities, evidence, corrections, backups and exact financial calculations.

The initial tracking release remains Bitcoin-first. Multiple coins in market discovery do not imply that their wallets or chains are supported. Additional chain integrations require their own authorized scope and acceptance gates. Cloud accounts, subscriptions and AI must not be prerequisites for the local application.

## Surface delivery status

| Surface | Model contract | Current implementation and remaining work |
| --- | --- | --- |
| Shell | Centered title, menu/back at left, refresh at right, restrained outlined navigation | Production uses the shared model renderers. Visual approval remains user-owned. |
| Main | Top Coins with changes/sparklines, Favorites, Trending, Top Gainers, Top Losers | Saved-price cards and unavailable discovery blocks provide only a subset of the content and layout. |
| Portfolio | Unboxed headline balance/change, prominent chart, model range controls, holdings toolbar and compact holding rows | Phase 2 binds portfolio controls, saved history and value changes. Investment return remains distinct and requires supported evidence. |
| Coin detail | Centered identity, six-metric breakdown, model tab treatment, price chart and transaction summary/cards | General and Transactions use the shared composition with scoped price, accounting and ledger evidence. Alerts and Order book await Phase 7. |
| Manual entry | Buy/Sell/Transfer, account/venue, trading pair, time, unit price, amount, fee and notes | Phase 3 binds linked trades, transfers, deposits, withdrawals, rewards and fees, with review, correction, reversal and saved drafts. Unsupported exchange connections and imports stay disabled. |
| Insights | History, Portfolio Performance, Decisions, Diversity, Gains Reporting, locations, statistics, fees and Asset Worth | The shared section composition contains unavailable states; supported reporting tools remain contextual. Section bindings and additional calculations await Phase 6. |
| Alerts and Order book | Working alert management and market-depth display | Unavailable states are honest interim states, but do not fulfill the final functionality. |
| Accounts and Settings | Focused model-style account cards and concise controls | Phase 4 binds source/portfolio/accepted-history cards, connection review, holdings, archive/restore, history retry and confirmed recovery. Owner/group/derived-address and accounting tools remain contextual. |

The model contains fixed examples and several undefined financial concepts. Its layout is the reference; its sample numbers are not financial specifications. Resolve ambiguous meanings before implementing their calculations.

## Delivery rules

1. Track visual fidelity, working interactions and financial correctness as separate gates. All three must pass for a screen to be complete.
2. Reuse the model's composition directly. Move its reusable renderers into production shared UI and inject typed data/actions. Let `uiModel` preview those same renderers with fixtures. Avoid maintaining two independent implementations that drift.
3. Reuse existing domain services behind new screen presenters. Do not insert the old dashboard/report composables into the new screens as substitutes for the model sections.
4. Preserve the model section order, card structure, density and primary interactions. Any intentional change needs a recorded reason and an updated agreed reference.
5. Production uses real data. Deterministic fixtures belong to previews and tests. A temporary unavailable state must occupy the intended component and remain tracked as unfinished work.
6. Keep everyday screens concise. Missing evidence belongs to the affected metric and its explanation. Provider failures use concise notifications and on-demand details. Advanced diagnostic tools remain reachable.
7. Review rendered screens before expanding scope. Tests that only find text or verify navigation cannot establish design fidelity.

## Phases

Each phase is separately executable; its exit gate is defined in its document. Phase 0 establishes the contract and honest baseline without requiring later services to exist. Complete its capture and review evidence before declaring that phase complete.

- **Complete as a baseline; no product acceptance implied** · [Phase 0 — Establish the exact contract and honest baseline](ui-model-phases/0-establish-the-exact-contract-and-honest-baseline.md)
- **Implementation ready for user visual review; exit gate open** · [Phase 1 — Build one faithful presentation layer](ui-model-phases/1-build-one-faithful-presentation-layer.md)
- **Implementation and verification recorded; user visual review pending** · [Phase 2 — Finish Portfolio and coin General with existing data](ui-model-phases/2-finish-portfolio-and-coin-general-with-existing-data.md)
- **Implementation and verification recorded; user visual review pending** · [Phase 3 — Implement the model's transaction system](ui-model-phases/3-implement-the-model-s-transaction-system.md)
- **Implementation and verification recorded; user visual review pending** · [Phase 4 — Finish Accounts, history refresh and recovery](ui-model-phases/4-finish-accounts-history-refresh-and-recovery.md)
- **Implemented; acceptance pending** · [Phase 5 — Make Main a real market-discovery screen](ui-model-phases/5-make-main-a-real-market-discovery-screen.md)
- **Implemented; acceptance pending** · [Phase 6 — Implement Insights in the model's composition](ui-model-phases/6-implement-insights-in-the-model-s-composition.md)
- **Implemented; acceptance pending** · [Phase 7 — Finish alerts, order books and CSV import](ui-model-phases/7-finish-alerts-order-books-and-csv-import.md)
- **Release acceptance open; recorded evidence does not pass the exit gate** · [Phase 8 — Product acceptance and release](ui-model-phases/8-product-acceptance-and-release.md)

## Execution and completion tracking

The dated November 2026 sequence is preserved in the [planning archive](archive/plan-2026-11.md). Consult [current roadmap status](roadmap-status.md) and the phase evidence before deciding what work remains.

Phase 0 establishes the baseline. Phases 1–4 have implementation records, with visual review still pending. Keep later-phase implementation and release acceptance tied to current phase-specific evidence; feature presence alone does not pass a phase gate.

Track each section with separate fields for reference capture, production renderer, data source, interaction coverage, financial oracle, Android evidence, desktop evidence and remaining blocker. Record the exact tested revision. Commit focused changes after their relevant checks, preserve unrelated work and do not push without instruction.

The [Phase 0 captures](ui-model-phases/phase-0-captures.md) and [Phase 1–4 evidence records](ui-model-phases/) document the baseline and implementation checks. User visual review remains outstanding for Phases 1–4. Phase 8 has a historical evidence record, while release acceptance and Gate D remain open. Do not treat dated progress claims as acceptance.
