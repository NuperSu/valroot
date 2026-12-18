# Solana wallets

Choose **Solana address** when connecting a wallet. Enter a public Solana mainnet address and add a Helius API key under **Settings › Provider access** or during connection. Valroot stores the key on the device. An encrypted portable backup includes the wallet, saved history, consent and the Helius key. If you set up the wallet through device sync, enter the key on that device before refreshing.

After you approve the provider disclosure, Valroot sends the public wallet address, related account addresses, and token mints to Helius. You can refresh one connection or include Solana in automatic history refresh. The account detail shows progress, coverage and the last balance check.

## Holdings and activities

- SOL includes lamports in the wallet, in its own token accounts and in stake accounts it can withdraw from. Wrapped SOL from either token program counts by lamports. Rent transferred between the wallet and its own accounts stays in its holdings.
- Fungible SPL and Token-2022 balances use exact atomic amounts. Transactions with opposite asset movements can appear as swaps. Network fees and evidenced token transfer fees are recorded separately. Valroot excludes recognized NFTs and labels tokens with unknown classification.
- The withdraw authority owns a stake account's SOL. The stake authority can delegate it. Account details show both relationships. Inflation rewards are recorded at the effective block time with the ownership in effect when the reward was paid.
- SOL prices use the Solana coin listing. Token prices use a uniquely linked CoinGecko mint. Transfer links can carry cost basis between accounts when exactly two activities share the same Solana signature and have a unique matching movement.

A token no CoinGecko coin is linked to (airdropped spam, mostly) starts hidden, like an unknown EVM token: it stays in history but is left out of values and totals until shown in the hidden tokens review.

## Reading history

Long backfills can take several refreshes. Valroot resumes independent streams for the wallet and related accounts and applies finalized transactions in block order. It compares each group of live account balances with the history at that group's slot.

The provider's indexed history, available account lifecycles and reward records bound coverage. An unreadable inflation-reward entry, or an entry for a different epoch, remains pending instead of counting as no reward. Valid entries in the same response are still used. Some older token accounts can be discovered only through earlier wallet activity, and a closed account absent from the available history may remain undiscovered. Matching balances establish agreement at the snapshot. The coverage report describes historical gaps.

Account details explain differences, pending history, missing reward evidence and unsupported token features. A transaction in a version or form Valroot cannot read is stored as received and reported; fetching continues, and history from its slot waits until it can be read. Where evidence is incomplete, affected amounts stay available in transactions and are excluded from measured portfolio values and returns. Confidential transfers, interest-bearing and scaled display amounts, fee-authority claims, liquid-staking protocol accounting, NFTs and name resolution are outside this integration.
