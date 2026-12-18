# Valroot product expansion

The normal shell now opens Analysis directly. Portfolio and Analysis can open **Time Machine** for any recorded instant; a chart cursor or a calendar day can seed the date. Time Machine reconstructs recorded holdings and their saved marks at that instant. It is not a historical copy of the database: corrections made today can affect earlier dates. A missing quantity history, price, lot treatment, or derivative mark is a coverage gap, not a zero.

## Reading Analysis

- **Investment performance** separates the recorded opening and ending values from contributions and withdrawals. The gain is ending value minus opening value minus contributions plus withdrawals. Transfers within the same portfolio are excluded when the linked legs can be reconciled. Results are not tax or investment advice.
- **Money-weighted return** solves for a return from signed investor cash flows; a finite annualized XIRR uses actual UTC calendar days divided by 365. Valroot does not quote a deceptively precise rate for incomplete or ambiguous inputs. See the separate return implementation and its independent reference tests.
- **Bitcoin benchmark** shows two distinct comparisons: the saved BTC unit-price change, and the value of buying BTC with opening capital and applying the same external flows. It neither simulates leverage nor forecasts future performance. Required price gaps and insufficient BTC for a withdrawal make the matched comparison unavailable. The joint chart uses one currency scale and breaks the line at missing samples.
- **Recorded portfolio values** are highs and lows among usable samples in the selected range. These are not investment returns, nor are they guaranteed true intraday extrema.
- **Performance calendar** measures completed UTC days and removes contributions and withdrawals from monetary gains. A daily percentage is shown only where no external cash moved and the opening portfolio value is positive. A missing day is not a neutral day. Tap a day to inspect its opening/closing figures and cash flows or open Time Machine.
- **Market heatmap** uses up to 18 matching coins from the locally saved CoinGecko top 250. Tile area represents market cap and signed text/color shows 1h, 24h, or 7d price change. Market, favorites, and held coins are local filters; changing one does not send holdings to the provider. The list alternative includes every displayed coin and is the default at larger font sizes.

## Polymarket inspector

Analysis includes an optional read-only lookup for a public Polymarket funding or proxy wallet. It uses [Polymarket Data API v2](https://data-api.polymarket.com/v2/openapi.json), not the retired v1 accounting snapshot. The user explicitly submits each new lookup; the app sends the wallet and does not import the results into the portfolio. Results are held on the screen, not saved in the database or backup. View open/redeemable or closed outcome positions and read recent provider activity, with cursor pagination. Closed positions and activity may include linked funding wallets and label the row's source wallet.

Displayed marks and realized/unrealized figures are the provider's indicative USDC observations, not guaranteed proceeds or independent Valroot accounting. History, collateral, resolution, illiquidity, and protocol-specific combinations are not reconstructed locally. Positions and collateral are deliberately **never** added to the general ledger or net worth, preventing a duplicate against Polygon. This is not order placement, betting, an exchange account, or a tax export.

## Device privacy and synchronization

On Android 13 or later, Settings → Privacy & security can block screenshots and screen sharing for the activity. Recent Apps previews remain disabled regardless. Android 8–12 retain the secure window fallback because they do not separate Recents from screenshots. This is a per-device preference and is not database encryption. Never assume a compromised or privileged device honors window privacy.

WebDAV still transfers encrypted snapshots. Unchanged remote versions can avoid a download; compatible independent fields merge and a recognized older remote snapshot requires review. New and previously unseen rollbacks cannot be proven with an ETag alone. Keep independent encrypted backup copies.

## Upgrade and rollback

Test with an expendable copy and make an encrypted backup first. This expansion keeps the existing ledger formats. LIFO and HIFO add persisted accounting-method values, not new activity records or lots stored in the database. Older builds do not understand those two settings; switch back to FIFO or weighted average before running an older build. The public repo and its releases are unaffected.
