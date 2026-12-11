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

These notifications are off by default. **Add a price alert** opens a search of eligible coins in the saved top 250. Settings and coin pages show the check schedule, the last local check and the time of the saved quote list. If a market refresh fails, a check can still use a recent saved list.

- **Daily portfolio update:** once per local day from 9:00, the portfolio value (the priced total the app shows now) and its 24-hour money-weighted return, noting coins the return leaves out for lack of a price. While amounts are hidden, only the return is shown.
- **Significant price changes:** 24-hour moves of 10% or more for coins you hold or favorite; at most once per coin, direction and local day.
- **All-time highs and lows:** a coin you hold or favorite whose CoinGecko all-time high or low was set within the last day; at most once per coin per day the record was set. 52-week highs and lows are not offered: CoinGecko's list has no 52-week figures, and history requests per coin would exceed its limits.

## Delivery

Each notification has a unique key (for example the alert and snapshot, or the coin and day). History and alert states are written in one transaction, so the same event is recorded once across restarts and concurrent checks. Settings › Notifications lists the last 20; 500 are kept.

On Android, the same transaction queues the notification. Foreground and background checks remove it from the queue after Android accepts the post. If app permission, notification settings or the price-alert channel block delivery, Valroot retries on a later check. The device keeps up to 20 pending notifications for up to a day, including failed posts, and excludes the queue from backups.

Valroot uses the event key as the Android notification tag. If the app crashes after posting and before removing the queue entry, a retry replaces the original notification.

Desktop records events before showing them. A notification lost by the operating system after recording is not re-sent.

## Timing limits

- **Desktop:** checks run while Valroot is open, 30 seconds after launch and every 5 minutes. Nothing runs while it is closed.
- **Android:** a background check every 15 minutes at best, with a network connection. Android may delay or batch checks when the phone is idle or in battery saver, and notifications need the notification permission. Valroot also checks when it is opened.

Neither platform monitors prices continuously; an alert reports a crossing seen at a check, not the moment it happened.
