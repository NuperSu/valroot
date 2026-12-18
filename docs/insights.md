# Insights

Insights reports on the selected portfolio. Account activity, trade counts, fees and Asset Worth follow the range selected on Portfolio. The cost-basis summary and gains table use the full accounting history of that portfolio.

Code: `AnalyticsService.insights`, `PortfolioPresentation.kt` and `InsightsPresentation.kt`. Tests: `InsightsScreenTest`.

## Sections

- **Cost basis and gains:** shows open cost basis and total, realized and unrealized gains. The heading names the selected [cost-basis method](accounting-methods.md). Missing acquisition or price records can leave gains unknown. Open cost basis and unrealized gains exclude holdings whose reported balances differ from recorded activity.
- **One entry per coin:** Diversity, Gains Reporting, Fees, Asset Worth and the allocation bar on Portfolio group assets by the CoinGecko coin they are linked to (`app.market.coinLinks()`, `CoinGroups.kt`). HYPE on HyperCore and on HyperEVM, ETH on every network, USDC on every chain and Bitcoin on chain and on exchanges are each one entry, named after the most valuable of their assets; an asset linked to no coin is an entry of its own. The Portfolio list and a coin's page keep showing where each part is held.
- **Portfolio Diversity:** current value per coin as a share of priced value. The six largest are shown and the rest are grouped as Other. The denominator includes priced holdings. A note counts holdings without a current price. With more than one slice, tapping a slice of the donut chooses it: the slice is drawn thicker, the others fade, its legend row is highlighted and the centre shows its name and share; tapping it again or the centre returns to the largest coin. Tapping a legend row opens the coin. Asset Location's donut works the same way for accounts.
- **Gains Reporting:** lists quantity held, realized gains and unrealized gains per coin for the selected cost-basis method. Held coins appear by current value. **Show N sold-out coins** reveals sold holdings by realized result, omitting those with a known zero gain. The report excludes hidden tokens. A figure that depends on an invalid classification shows —. If a transaction lacks a recorded cost or proceeds, the report uses the market price at the time. Until Bitcoin transaction order is verified on-chain, the report uses timestamps. Open accounting for lots, disposals, treatments and export.
- **Asset Location:** value per account at the end of the range, from recorded accounts only. Valroot never infers an exchange or wallet brand from an address. "Most used accounts" counts confirmed activities in the range with a movement in each account.
- **Trade Statistics:** confirmed trades in the range, and the number of assets that appear as trade legs; left out when the range has no trades.
- **Fees:** a period without fees shows a short note. With fees, the section shows fee movements in the range per coin at full precision, and their value at the time they were paid. A coin's value and the total are shown only when every fee has a price.
- **Asset Worth:** multiplies quantity by price at each Portfolio chart sample and adds the values for all holdings of that coin. A missing price for any held amount leaves a gap. The chart shows zero when you held none of the coin. Both purchases and price changes can raise the value.

Hidden amounts (the eye on Portfolio) mask money and quantities everywhere here; percentages and charts stay visible.

If cost basis, account values, or trade counts cannot be calculated, Insights shows the affected figures as unavailable.
