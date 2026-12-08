# Price alerts and notifications

Code: `core/…/alerts/Notifications.kt` (rules, repository, text), `NotificationService.evaluate` / `runCheck` (`app.notifications`). Tests: `NotificationsTest`, `OrderBookApplicationTest`.

## Price source

Every alert and notification uses CoinGecko's cached top-250 market list for the display currency, the same list Main shows. A check refreshes that list when it is older than 10 minutes, so alerts add at most two CoinGecko requests per check. A list older than one hour is never evaluated, so stale prices never trigger anything. Alerts are therefore available only for coins in the top 250 and need market data consent.

## Price alerts

An alert watches one coin in one list currency:

- **Above / Below:** fires when the price reaches the threshold. A new alert whose condition already holds waits for the next crossing. After firing it disarms and re-arms once the price is back on the other side, so each crossing alerts once.
- **Moves by %:** fires when the price is the given percentage away from its reference price, which starts at the price when the alert is saved and resets to the price of each alert.
- **Cooldown:** each alert fires at most once an hour.
- **Once per snapshot:** an alert records the market snapshot it last evaluated; the same snapshot never changes it twice.

Editing an alert restarts it from the current price. Alerts for another currency than the display currency wait until that currency is shown again.

## Notification settings

All are off by default. **Add a price alert** opens a searchable list of eligible coins from the saved top 250. Settings and coin pages show the same check cadence, the last check using saved prices, and when the saved market quote list was observed. These timestamps describe separate events; a failed refresh can leave an older quote available for evaluation. The check timestamp is local to the device.

- **Daily portfolio update:** once per local day from 9:00, the portfolio value (the priced total the app shows now) and its 24-hour money-weighted return, noting coins the return leaves out for lack of a price. While amounts are hidden, only the return is shown.
- **Significant price changes:** 24-hour moves of 10% or more for coins you hold or favorite; at most once per coin, direction and local day.
- **All-time highs and lows:** a coin you hold or favorite whose CoinGecko all-time high or low was set within the last day; at most once per coin per day the record was set. 52-week highs and lows are not offered: CoinGecko's list has no 52-week figures, and history requests per coin would exceed its limits.

## Delivery

Each notification has a unique key (for example the alert and snapshot, or the coin and day). History and alert states are written in one transaction, so the same event is recorded once across restarts and concurrent checks. Settings › Notifications lists the last 20; 500 are kept.

On Android, that transaction also queues the key for device delivery. Foreground and background checks dispatch the same queue, acknowledging each message only after Android accepts its notification. App permission, app notification settings and the price-alert channel must permit posting. Blocked or failed posts remain pending for a later check, up to one day and 20 messages; this queue is device-local and does not transfer with backups. The full event key is the Android notification tag, so a retry after a crash between posting and acknowledgement replaces the same notification. Android accepting a post does not guarantee the user sees it.

Desktop records events before showing them. A notification lost by the operating system after recording is not re-sent.

## Timing limits

- **Desktop:** checks run while Valroot is open, 30 seconds after launch and every 5 minutes. Nothing runs while it is closed.
- **Android:** a background check every 15 minutes at best, with a network connection. Android may delay or batch checks when the phone is idle or in battery saver, and notifications need the notification permission. Valroot also checks when it is opened.

Neither platform monitors prices continuously; an alert reports a crossing seen at a check, not the moment it happened.
