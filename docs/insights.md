# Insights

Insights covers one portfolio scope and the range selected in History (1H to ALL). Every section uses the same start and end times as the History chart.

Code: `core/…/application/MoneyWeightedReturn.kt` (rate solver and result types), `AnalyticsService.moneyWeightedReturn` / `insights` (`app.analytics`), and `sharedUi/…/InsightsPresentation.kt`. Tests: `MoneyWeightedReturnTest`, `InsightsScreenTest`.

## Sections

- **History:** the portfolio value series, shared with Portfolio. A time without a fresh price for every holding is a gap; the line never bridges it with a guess. Portfolio values are drawn as a line only (see market-data.md, Candles).
  - The current point and account breakdown use saved HyperEVM chain balances, as Portfolio does. Earlier points use confirmed activity. When the reported balance differs from that activity, the value change still runs from the first to the last point, and a note names the assets and the value their reported balances add beyond recorded activity.
- **Portfolio Performance:** the money-weighted return (internal rate of return) over the range.
  - **Flows:** contributions and withdrawals are transfer movements that enter or leave the scope's accounts, valued with a fresh saved price at their time. Transfers between accounts in the scope cancel out, within one activity or as the two sides of a transfer link (reviewed, or found from a shared on-chain transaction) when both fall in the period.
  - **Not flows:** trades (internal to the portfolio), including on-chain swaps whose legs are recorded as transfers of a trade activity; fees and rewards are part of the return.
  - **Investor view:** the start value and money put in are negative, money taken out and the end value are positive. An activity exactly at the start time is part of the start value.
  - **Shown figures:** the rate compounded over the range, plus an annual rate only for ranges of a year or more, because annualising shorter periods exaggerates them. Money in, money out, start and end values, and the investment gain (end − start − money in + money out) are exact.
  - **Coins without a price:** a coin lacking a fresh price at the start, the end or one of its flows is left out of every part of the return and counted in a note. Performance uses the remaining holdings and flows. Leaving out only its unpriced points would turn its value into a false gain or loss. A trade between a measured coin and a left-out one moves value across that boundary, so the measured side counts as money out (buying the left-out coin) or in (selling it); a measured side without a price then is left out too, repeated until nothing changes.
  - **Hidden assets** (unknown tokens, NFTs) are out of the start and end values and out of the flows; a trade into one moves the money spent out of what is measured, like a coin without prices. They are not counted as left out for missing prices.
  - **Incomplete history:** HyperEVM and HyperCore reported balances that disagree with confirmed holdings exclude that account and asset from the measured return for the affected period. Current balances do not add transactions or cash flows to the ledger. Open cost basis and unrealized gains require a quantity supported by the recorded activity.
  - **Flows at the same instant** are summed first, so money moved in and out at once cancels instead of counting as an investment.
  - **Rate calculation:** a range under a year with a positive opening value, a nonnegative closing value and no external flows shows the percentage change directly. For other ranges under a year the solver finds the rate over the range itself. For ranges of a year or more it finds the annual rate. The solver accepts a unique rate between −99.99% and +100,000,000%, including when deposits and withdrawals alternate. The rate is unavailable when no holdings or flows can be priced, there is no measured investment, or the solver cannot establish exactly one rate.
- **One entry per coin:** Diversity, Gains Reporting, Fees, Asset Worth and the allocation bar on Portfolio group assets by the CoinGecko coin they are linked to (`app.market.coinLinks()`, `CoinGroups.kt`). HYPE on HyperCore and on HyperEVM, ETH on every network, USDC on every chain and Bitcoin on chain and on exchanges are each one entry, named after the most valuable of their assets; an asset linked to no coin is an entry of its own. The Portfolio list and a coin's page keep showing where each part is held.
- **Portfolio Diversity:** current value per coin as a share of priced value. The six largest are shown and the rest are grouped as Other. Holdings without a current price are counted in a note, not in the denominator; the return's note counts coins lacking a price anywhere in the period, so the two counts can differ. Tapping a slice of the donut chooses it: the slice is drawn thicker, the others fade, its legend row is highlighted and the centre shows its name and share; tapping it again or the centre returns to the largest coin. Tapping a legend row opens the coin. Asset Location's donut works the same way for accounts.
- **Gains Reporting:** per coin, the quantity held now, realized gains from the scoped FIFO report, and unrealized gains of open lots. Rows cover held coins and those disposed of, except hidden tokens; a sold-out coin leaves only when its realized gain is known to be zero. A figure that depends on an invalid classification shows —; costs and proceeds without a recorded amount use the market value at the time. Bitcoin order not yet verified on chain is calculated in timestamp order and shown as normal.
- **Asset Location:** value per account at the end of the range, from recorded accounts only. Valroot never infers an exchange or wallet brand from an address. "Most used accounts" counts confirmed activities in the range with a movement in each account.
- **Trade Statistics:** confirmed trades in the range, and the number of assets that appear as trade legs.
- **Fees:** fee movements in the range per coin at full precision, and their value at the time they were paid. A coin's value and the total are shown only when every fee has a price.
- **Asset Worth:** one coin's position value (quantity × price, summed over the assets it was held as at that moment, by coin identity) at each History sample; a sample where a part held lacks a price is a gap, and one where none is held is zero. It rises with purchases as well as with price, as its caption says.

Hidden amounts (the eye on Portfolio) mask money and quantities everywhere here; percentages and charts stay visible.

A calculation that fails shows as unavailable for the period (the return, cost basis, account values or trade count) instead of staying on "Calculating…"; it is tried again when the range or data changes.

## Not included

- **Decisions:** removed. A judgment about past choices needs definitions that were not agreed.
- **Market benchmark:** not shown. A comparison needs a defined series fetched within provider limits; see the plan.
