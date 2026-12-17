# Valroot: improvement sprint

This source ZIP starts from the previous slimmed Valroot delivery (derived from upstream `f9eff11a8e8f2492bd257c8e38a76eb11e1650d0`). It does not contain Git history, caches, built app packages, signing keys or any personal data. No GitHub branch or release was changed. The app remains watch-only. No schema, signing, sync protocol or provider-consent change is required.

## What changed

- **Settings:** Find a section by the labels people use: “backup,” “API key,” “cost basis,” and “Full Transaction History.” Search stays local and only finds sections, not secret values.
- **History and Favorites:** Clear every active History filter while keeping the selected portfolio and returning to page 1. Filter already-available Favorites by name or symbol, with results counts and the query retained while visiting a coin.
- **Touch targets and larger type:** Saved-market rows reflow the price below the coin identity when necessary and keep the Favorite target independent. Portfolio date ranges wrap instead of hiding the final range, and the scope picker keeps its caret on the same row. Coin detail tabs stay in one row when they fit, and reflow without cutting off labels or shrinking the touch targets. The Insights cost-basis cards line up within each tablet/wide row without placeholder lines.
- **Import and sync:** CSV preview pages through all rejected rows and reasons, rather than hiding most of them. Valid rows can still be imported. A device-sync retry keeps previous conflict choices after an unrelated error; a fresh conflict or changed server still resets the relevant choices.
- **Desktop:** Help → Local files explains the active data folder, diagnostic log folder, and encrypted-backup workflow; demo mode shows only its temporary folder. Privacy lock disables the menu entry and dismisses an already-open dialog.

## Performance and verification

Ledger retrieval batches exact activity/revision pairs for the page instead of making per-activity reads. The order of rows, movements, source IDs and fee candidates is preserved. Tests use revisions, fees, large integers, duplicate inputs and multilingual IDs, not production wallets. The synthetic ledger benchmark in `scripts/benchmark-ledger-page.py` reproduces statement counts: 599 → 5 for one 128-row keyset fixture, 233 → 6 for the 50-row journal fixture (counts include the journal IDs query). A separate 69-entity ownership fixture measured 75 → 7 SELECTs. Across 16 accounts sharing the same asset, the valuation fixture counted 48 → 3 selected metadata, price-presence and quote SELECTs; those are not totals for the whole screen. Prices, coverage rules and exact arithmetic were checked, not approximated.

A separate JVM benchmark invoked the actual ledger repositories, using 20,000 synthetic activities and bundled SQLite per run. Each of five seed pairs alternated which version ran first; every requested page was checked against its expected activities and revisions. Median of per-seed median reads, in milliseconds:

| Page size | Previous | Sprint |
| ---: | ---: | ---: |
| 1 | 0.049 | 0.184 |
| 8 | 0.258 | 0.386 |
| 32 | 1.061 | 0.768 |
| 128 | 3.284 | 1.697 |
| 500 | 12.426 | 5.806 |

Batching paid off at 32–500 rows on this fixture, but added about 0.13 ms for the smallest results. These are local repository reads, not UI frames or live provider calls. The separate query checks used SQLite 3.50.1 and matched full decoded rows in 222 differential cases (14,967 results).

A compatibility drill seeded the previous version's database and encrypted backup with a synthetic demo portfolio, then reopened the same database and restored the older archive with this version. The original and restored snapshots matched when checked with the final archive's core JAR and SQLite integrity checks passed. An incorrect backup password was rejected. The fixture used no live providers.

### How it was checked

- **Android build:** 73 Android host tests passed; Android lint passed; debug, instrumentation, and minified unsigned release APKs assembled. The packages passed container and alignment checks. The debug APK is ARM64/x86-64; the unsigned release is ARM64. Only development signing was used for debug/test APKs. No release signing or rollout was attempted.
- **Visual evidence:** [Saved prices and Portfolio at larger text](docs/guide/sprint-ui.png) and [adaptive Coin detail tabs](docs/guide/sprint-coin-tabs.png) compare captured, seeded production screens at 390 × 844 with 1.5× text. A separate shared-UI replay verified the market row at 320 with 1.5× text, and the integrated suite checked coin tabs at 320 with 2× text. Both check rendered text geometry, not only the presence of labels.
- **Clean ZIP build:** With no Git checkout, the included Gradle wrapper ran all 93 requested verification/build tasks on Linux. All **1,380 JVM/Compose tests** passed: 1,007 core, 335 shared UI, 37 desktop, and 1 design preview. Kotlin lint and the source-size guard passed. The tasks built the JVM JAR and a self-contained Linux app; the two Compose capture suites produced 100 production and 136 design preview images.
- **Native Linux evidence:** The self-contained app displayed its window. In the packaged JAR, **Help → Local files** behaved normally in disposable regular and demo profiles. On the same packaged build, Settings search accepted direct typing without clicking the field, and hardware Enter opened the only matching section. Enabling the temporary demo password lock disabled the Help item and revealed no paths; a normal unlock restored it. The checks only used synthetic data.

- **Repeat runs:** Six regression flows passed in each of 24 fresh JVM processes (144 executions): History reset, 10,000-activity search/paging, first manual transaction, Settings keyboard workflow, Favorites navigation and device-sync conflict retry. The same six flows passed in 20 additional fresh processes with Russian/Armenian locale settings and the Asia/Yerevan time zone (120 more executions). All 1,007 core tests also passed when replayed under those locale/time-zone settings. The 10,000-activity test, including fixture creation, projection, rendering and searching, took 2.40–3.10 seconds per run (median 2.60 seconds). This is whole-test elapsed time, not a UI-latency claim.

- **Runtime limits:** No physical Android device was available. Two isolated software x86-64 emulator attempts did not reach completed Android boot. APK installation, instrumentation, and runtime checks on Android were not performed. Windows and macOS packaging/runtime were not tested in this Linux session.

### Startup tradeoff

Across 18 alternating pairs of fresh Linux JVMs with empty disposable profiles, the time to a normal-size viewable window was **1.88 s before vs. 2.13 s after** (median; not time to first paint). A nine-pair control using the same final JAR with only the native Help component omitted measured 1.97 s without it vs. 2.17 s with it. That points to the new native menu as one contributor. The menu is included in the delivered build. No claim is made about startup on Android or on other desktop systems.
