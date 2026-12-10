# Insights

Insights reports on the selected portfolio. Account activity, trade counts, fees and Asset Worth follow the range selected on Portfolio. The cost-basis summary and gains table use the full accounting history of that portfolio.

Code: `AnalyticsService.insights`, `PortfolioPresentation.kt` and `InsightsPresentation.kt`. Tests: `InsightsScreenTest`.

## Sections

- **Cost basis and gains:** total gains, unrealized gains, realized gains, and the cost basis of open holdings. The heading names the selected FIFO or average-cost method. Figures use the recorded holdings and their available acquisition and price evidence. Gains affected by unavailable evidence stay unknown. Holdings whose reported balance differs from recorded activity are left out of open cost basis and unrealized gains.
- **One entry per coin:** Diversity, Gains Reporting, Fees, Asset Worth and the allocation bar on Portfolio group assets by the CoinGecko coin they are linked to (`app.market.coinLinks()`, `CoinGroups.kt`). HYPE on HyperCore and on HyperEVM, ETH on every network, USDC on every chain and Bitcoin on chain and on exchanges are each one entry, named after the most valuable of their assets; an asset linked to no coin is an entry of its own. The Portfolio list and a coin's page keep showing where each part is held.
- **Portfolio Diversity:** current value per coin as a share of priced value. The six largest are shown and the rest are grouped as Other. The denominator includes priced holdings. A note counts holdings without a current price. With more than one slice, tapping a slice of the donut chooses it: the slice is drawn thicker, the others fade, its legend row is highlighted and the centre shows its name and share; tapping it again or the centre returns to the largest coin. Tapping a legend row opens the coin. Asset Location's donut works the same way for accounts.
- **Gains Reporting:** the accounting link opens lots, disposals, treatments and export. The table shows, per coin, the quantity held now, realized gains from the scoped report, by the chosen cost basis method (FIFO or average cost), and unrealized gains of open lots. Rows cover held coins and those disposed of, except hidden tokens; a sold-out coin leaves only when its realized gain is known to be zero. Held coins come first, largest value first; sold-out coins fold behind "Show N sold-out coins", largest realized result first. Quantities and fee amounts are rounded as in lists. A figure that depends on an invalid classification shows —; costs and proceeds without a recorded amount use the market value at the time. Bitcoin order not yet verified on chain is calculated in timestamp order and shown as normal.
- **Asset Location:** value per account at the end of the range, from recorded accounts only. Valroot never infers an exchange or wallet brand from an address. "Most used accounts" counts confirmed activities in the range with a movement in each account.
- **Trade Statistics:** confirmed trades in the range, and the number of assets that appear as trade legs; left out when the range has no trades.
- **Fees:** a period without fees shows a short note. With fees, the section shows fee movements in the range per coin at full precision, and their value at the time they were paid. A coin's value and the total are shown only when every fee has a price.
- **Asset Worth:** one coin's position value (quantity × price, summed over the assets it was held as at that moment, by coin identity) at each Portfolio chart sample; a sample where a part held lacks a price is a gap, and one where none is held is zero. It rises with purchases as well as with price, as its caption says.

Hidden amounts (the eye on Portfolio) mask money and quantities everywhere here; percentages and charts stay visible.

If cost basis, account values, or trade counts cannot be calculated, Insights shows the affected figures as unavailable.

## Not included

- **Decisions:** removed. A judgment about past choices needs definitions that were not agreed.
- **Market benchmark:** not shown. A comparison needs a defined series fetched within provider limits; see the plan.
