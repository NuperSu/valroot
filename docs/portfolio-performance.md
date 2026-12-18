# Portfolio performance and Bitcoin comparison

Analysis uses the selected portfolio’s recorded, confirmed transactions and saved prices in its display currency. The
date range starts with equity at the opening instant and counts external flows in **(start, end]**. This is distinct from
the main Portfolio value, which may use a recently reported account balance in place of the recorded one. The calculation
does not substitute that reported balance into an earlier time or invent missing transactions.

## What counts

- **Change in value:** closing equity minus opening equity. Deposits and withdrawals can move it even if no prices change.
- **Economic P&L:** closing equity minus opening equity minus external contributions plus external withdrawals. When
  recorded fees and income already changed equity, we do not subtract the fees or add the income again.
- **Money-weighted return:** investors' starting value and contributions are negative cash flows; withdrawals and the
  closing value are positive. Trade and swap legs within the measured portfolio are not external flows. Transfers between
  two included accounts are not contributions. If a verified transfer is in transit at an endpoint, the affected history
  is marked incomplete rather than reclassifying an arrival as new money.
- **Accounting gains and losses** are a separate lot-based view. They depend on acquisition and disposal data and need
  not equal economic P&L or XIRR.

A crypto contribution or withdrawal is valued at its effective time from a fresh saved price. The amount that actually
moves is the flow; a separately recorded transfer fee remains an expense reflected in equity. Data withdrawn or hidden
by the user is not priced. For a partially measured subset, a trade across its boundary is treated as a movement into or
out of that subset only. It is not a real portfolio deposit or withdrawal, and the full benchmark is withheld.

Exchange accounts with known incomplete history, or with saved futures positions, fills or cash activity that the
recorded spot ledger cannot fully value, are excluded from the measured subset. Reported and recorded collateral can
be equal while futures equity is different. For a current closing instant, exchange history uses the app's two-hour
current-data tolerance; historical closes require coverage through the chosen instant. These checks identify known
gaps, not proof that a provider reported every event. Analysis does not represent futures-only account P&L as a whole
portfolio return.

## XIRR and its date convention

For annualized XIRR, Valroot uses UTC calendar dates, Actual/365. Flows on the same date are combined exactly.
The solver finds the rate where the discounted investor cash flows sum to zero. It searches bracketed intervals in a
log discount factor, verifies the residual and does not certify a unique rate when additional roots cannot be ruled out
or precision is inadequate. The search is bounded approximately from −99.9999999999% to 10¹⁷%; rates outside that
range are not presented as trustworthy. Only the transcendental calculation uses floating point.

The annualized number is shown only for ranges spanning at least 365 UTC days. Shorter ranges show the mathematically
equivalent return for that range. For less than 24 elapsed hours, cash-flow timing uses fractions of the elapsed period
and is not an annual rate. A total loss may have a meaningful −100% period return but no finite XIRR. A negative opening
or ending net equity is not given an investor return. Valroot does not label an approximation as time-weighted return
without verified valuations at all external-flow boundaries.

## Bitcoin, two ways

- **BTC market price return:** compares the opening and closing unit prices in the same display currency, independently
  of your deposits and withdrawals. It is not itself money-weighted. The corresponding index starts at 1.
- **Matched-flow BTC holding:** buys hypothetical BTC with opening recorded equity and the same actual contributions,
  and sells BTC for equivalent withdrawals. Simultaneous cash flows settle together. The comparison assumes no fees,
  leverage or slippage. It cannot borrow BTC to fund a withdrawal. Fees and rewards affect actual equity, not hypothetical
  external cash. Bitcoin units are calculated as exact fractions; projected monetary outputs keep 16 decimal places.
  A gap in a chart quote leaves a gap in the chart. A missing quote required to settle a flow, or an unfundable withdrawal,
  makes the remainder of the simulation unavailable.

Denominating a portfolio in BTC is different. The BTC market return is not shown against BTC itself; the matched-flow
comparison can still express differences in BTC. Valroot does not recommend buying or selling an asset.

## Daily performance

Calendar points use equity at both bucket endpoints and net external cash flows in **(start, end]**. They do not need
a rate or a BTC quote. Missing or incomplete evidence is left blank; it is not colored as a flat result. A cash deposit
with no investment gain is not colored as profit.

Regression tests: `MoneyWeightedReturnTest` and `PortfolioPerformanceTest`.
