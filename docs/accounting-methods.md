# Cost basis methods

Change the method in Settings, under Portfolio. Valroot replays confirmed economic movements using the selected
method. Switching methods never updates a balance, price, transaction, or its original evidence. The numbers
explain your portfolio; they are not tax filings or claims of legal compliance.

| Method | Which cost leaves the account |
| --- | --- |
| FIFO | The oldest acquired units leave first. |
| LIFO | The newest acquired units leave first. |
| HIFO | The largest exact cost per unit leaves first. Ties use the oldest acquisition first. An unknown cost is used before known lots, so it cannot pass as a cheaper (or zero-cost) acquisition. |
| Average cost | All open units of one asset in one account share the quantity-weighted average. Displayed lot dates follow the oldest acquisitions first. One unknown basis makes the pool unknown until it empties. |

Accounting is per owner, account and asset. A partial lot carries its exact proportional basis; Valroot does
not round fractions during replay. Verified chain ordering takes precedence where supported. If neither a complete
chain order nor a known cross-source order is available, the report flags affected figures as provisional.

- An internal transfer moves the original lot age and allocated cost without realizing a sale. Previously separated
  records need a confirmed same-owner match. When an exchange and chain representation of the same coin use
  different decimals, all arriving atomic units reconcile; basis from a sent fraction too small to represent in the
  destination is assigned to the next arriving slice. A subsequent sale still refers to the acquisition of the
  original representation. Invalid inventory on either side leaves the connected basis unavailable, not a phantom
  open balance in the source account.
- In Time Machine, a confirmed internal transfer whose records straddle the chosen time is not a sale or a
  purchase. Sent lots move out of the source into unshown transit until the receipt; an earlier posted receipt
  can already use the source lots. The report flags the timing gap because recorded balances and accounting lots
  can differ until both sides have posted.
- A two-sided swap has one value for the outgoing proceeds and incoming cost. Valroot uses the known currency leg,
  otherwise the recorded historical price of the asset given, then the asset received. Missing prices remain unknown.
- Saved values recorded in another currency use a fresh saved rate at the event date: direct prices, inverse rates,
  or both fresh legs of a supported cross-rate. No fresh rate leaves the cost or proceeds unknown; known zero stays
  zero. Recorded values and currencies are not changed.
- A fee is a separate expense disposal (zero sale proceeds), including a fee in a third asset. Its realized loss
  in this report is its **acquisition basis**, which can be unknown. That is not the same as the fee's market value
  at payment. Don't subtract either again from net portfolio performance if the fee already reduced holdings.
- Rewards and airdrops recognized as rewards use their recorded or saved historical market value by default.
  The optional zero-basis preference changes acquisition cost without rewriting evidence or creating cash
  contributions. A missing cost or acquisition record is not a zero.
- Approved token wrappers or migrations need explicit evidence before they can carry basis. A ticker match,
  receipt token, or a coincidentally equal quantity alone does not establish continuity.

For a known disposal, realized gain is proceeds minus the basis consumed. For a known remaining lot, unrealized
gain is its saved-price value minus remaining basis. These are not the same as cash-flow-adjusted portfolio profit
or XIRR.
