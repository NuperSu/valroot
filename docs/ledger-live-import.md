# Ledger Live import

Code: `core/…/imports/LedgerLive.kt` (format, families, row rules) and `LedgerLiveService.kt` (`app.ledgerLive`: preview, commit, dedup); UI `sharedUi/…/LedgerLiveImportFlow.kt`, reached from the CSV import when the chosen file is a Ledger export. Tests: `LedgerLiveTest`, `LedgerLiveImportFlowTest`.

## File

Ledger Live's operations export (Settings › Accounts › Export operations), recognised by its exact header: `Operation Date, Status, Currency Ticker, Operation Type, Operation Amount, Operation Fees, Operation Hash, Account Name, Account xpub, Countervalue Ticker, Countervalue at Operation Date, Countervalue at CSV Export`. The CSV import's limits apply (5 MB, 20,000 rows). Countervalues are not used; values come from Valroot's prices.

## Accounts and coins

Each Ledger account is a family name and number ("Polygon 2") with its address, extended public key or public key in `Account xpub`.

- **Families:** Bitcoin, Ethereum, Arbitrum, Base, OP Mainnet, ZKsync, Polygon, BNB Chain, Avalanche C-Chain and Solana record their native coin as the asset Valroot's own sync uses (`bitcoin:btc`, `eip155:<chain>/native`, `solana:mainnet/native`); Litecoin, Tron, Gram/TON, Cardano, XRP, NEAR, Cosmos, Aptos and Internet Computer use the shared coin asset (`coin:<CoinGecko ID>`). A renamed or unsupported account is listed and its rows are not imported.
- **Tokens:** the export names tokens by ticker only, so they are shared coin assets matched like exchange symbols (`ExchangeAssets.resolve`) under the key `ledger-live`. A ticker with no unique coin waits for the user's choice of coin, or "count it without a price"; choices apply to later imports. A trailing underscore (`USDT_`) is dropped.

## Rows to activities

Rows of one account with the same hash are one activity; its ID is a hash of the family, the account key and the operation hash, so any later export recognises it.

- `IN`: the amount arrives. Its fee is the sender's and is not counted.
- `OUT` of the native coin: Ledger's value includes the fee, so the amount minus the fee leaves and the fee is a fee.
- `OUT` of a token: the amount leaves; its fee is the `FEES` row with the same hash.
- `FEES`: the amount is a fee in the native coin.
- `REWARD`: the amount arrives as a reward; a fee, if listed, is a fee.
- Staking and resource operations (`DELEGATE`, `UNDELEGATE`, `STAKE`, `UNSTAKE`, `FREEZE`, `UNFREEZE`, `UNDELEGATE_RESOURCE`, `WITHDRAW_*`, `OPT_IN`, `OPT_OUT`, `UNKNOWN`): only a fee explicitly listed in Operation Fees changes the balance. Staked coins stay in the account.
- `Failed`: only the fee. Rows that change nothing (zero amounts) are skipped. Other types are refused with the line.
- An activity sending one asset and receiving another is a trade (both legs `TRADE_LEG`); otherwise a deposit, reward or payment. Amounts are exact; one finer than the asset's precision is refused, not rounded.

Activities are manual entries with Valroot's default classification (arrivals at market value, unknown cost).

## Where rows go, and duplicates

- A Ledger account whose address Valroot already syncs (EVM or Solana address, or a Bitcoin wallet containing the xpub) imports into that account; operations whose on-chain transaction its sync already has at import time are skipped as "already synced". Others, such as history beyond the provider's reach, are imported.
- Any other Ledger account imports into a local wallet account "Ledger · <name>", tagged `ledger-live:<key>` so later imports reuse it.
- Re-importing an export, or a newer one, skips operations imported before.
- Each imported operation's transaction is kept (`ledger_live_transactions`), so transfers between Ledger accounts, synced wallets and exchange records link like synced ones.

## Preview, receipt and undo

The preview saves nothing and shows each Ledger account with its target and counts (new, already imported, already synced, needing a coin, unreadable). It flags an account whose imported balance of a coin falls below zero: Ledger's export leaves out some arrivals, such as staking rewards and returned stake on Cardano, Cosmos, NEAR and Tron, and payments made by contracts. Valroot does not invent them; add them as deposits.

Import saves everything in one transaction with a receipt in CSV Import History; Undo reverses every entry it saved, and importing again restores them.

## Limits

- Rows imported for an address before Valroot syncs it live are not removed when sync is added later.
- Staked principal and unlisted staking rewards are not modelled.
- Token contracts are unknown, so tokens are shared coin assets rather than chain tokens.
