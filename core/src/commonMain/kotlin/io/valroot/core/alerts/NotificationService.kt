package io.valroot.core.alerts

import io.valroot.core.application.AppContext
import io.valroot.core.application.AppService
import io.valroot.core.application.NOTIFICATION_HISTORY_SIZE
import io.valroot.core.application.NOTIFICATION_MARKET_AGE_MILLIS
import io.valroot.core.application.SIGNIFICANT_MOVE_PERCENT
import io.valroot.core.model.ExactDecimal

/** Price alerts and notifications: preferences, alert rules, evaluation and delivery history. */
class NotificationService internal constructor(
    ctx: AppContext,
) : AppService(ctx) {
    fun preferences(): NotificationPreferences =
        NotificationPreferences(
            dailyUpdate = setting("notify_daily") == "true",
            priceMoves = setting("notify_moves") == "true",
            highsAndLows = setting("notify_extremes") == "true",
        )

    fun setPreferences(value: NotificationPreferences) =
        db.transaction {
            putSetting("notify_daily", value.dailyUpdate.toString())
            putSetting("notify_moves", value.priceMoves.toString())
            putSetting("notify_extremes", value.highsAndLows.toString())
        }

    /** True when any alert or notification setting is on, so hosts schedule checks and request notification permission. */
    fun active(): Boolean =
        preferences().let { it.dailyUpdate || it.priceMoves || it.highsAndLows } || notifications.alerts().any { it.enabled }

    fun alerts(coinId: String? = null): List<PriceAlert> = notifications.alerts().filter { coinId == null || it.coinId == coinId }

    /**
     * Saves a new alert, or replaces the condition of [id]. The coin must be in the cached top-250 list for the display
     * currency, whose price sets the starting state (see [AlertRules.start]).
     */
    fun saveAlert(
        coinId: String,
        condition: AlertCondition,
        threshold: ExactDecimal,
        id: String? = null,
    ): PriceAlert {
        require(threshold.coefficient.sign > 0) { "Enter a positive number" }
        require(condition != AlertCondition.MOVE || threshold <= ExactDecimal.parse("1000")) { "Use a move of at most 1000%" }
        val code =
            app.assets
                .currency()
                .value
                .lowercase()
        val feed = marketFeeds.markets(code)
        val listing = requireNotNull(feed?.items?.firstOrNull { it.coinId == coinId }) { "Alerts need this coin's market price" }
        val fresh = feed.observedAtMillis.takeIf { now() - it <= AlertRules.MAX_PRICE_AGE_MILLIS }
        val existing =
            id?.let { key ->
                notifications.alerts().firstOrNull { it.id == key }
                    ?: throw IllegalArgumentException("Unknown alert")
            }
        val draft =
            PriceAlert(
                id = existing?.id ?: "alert-${now()}-${kotlin.random.Random.nextLong().toULong().toString(16)}",
                coinId = coinId,
                symbol = listing.symbol,
                currency = code,
                condition = condition,
                threshold = threshold,
                enabled = existing?.enabled ?: true,
                armed = true,
                reference = null,
                referenceAtMillis = null,
                lastObservedMillis = null,
                lastFiredMillis = null,
                createdAtMillis = existing?.createdAtMillis ?: now(),
            )
        val started = AlertRules.start(draft, fresh?.let { listing.price }, fresh)
        notifications.save(started)
        return started
    }

    fun setAlertEnabled(
        id: String,
        enabled: Boolean,
    ) = db.transaction {
        val alert = requireNotNull(notifications.alerts().firstOrNull { it.id == id }) { "Unknown alert" }
        notifications.save(alert.copy(enabled = enabled))
    }

    fun deleteAlert(id: String) = notifications.delete(id)

    /** Last price evaluation against a usable market list for the current currency on this device. */
    fun lastPriceCheckMillis(): Long? =
        marketFeeds.deviceSetting("$LAST_PRICE_CHECK:${app.assets.currency().value.lowercase()}")?.toLongOrNull()

    /** Observation time on the currently saved market quote list, independent of when a check was attempted. */
    fun marketQuoteObservedMillis(): Long? =
        marketFeeds.observedAt(
            "markets",
            app.assets
                .currency()
                .value
                .lowercase(),
        )

    fun history(limit: Int = 50): List<NotificationMessage> = notifications.history(limit)

    /**
     * Notifications this device recorded but could not show (no notification service, or notifications turned off),
     * oldest first. A host shows them again with its next check; each is kept for a day. Device-local, like the device's
     * own notification settings, so a restored backup does not show another device's leftovers.
     */
    fun undisplayed(): List<NotificationMessage> {
        val since = now() - UNDISPLAYED_MAX_AGE_MILLIS
        return marketFeeds
            .deviceSetting(UNDISPLAYED_KEY)
            .orEmpty()
            .split('\n')
            .filter { it.isNotEmpty() }
            .mapNotNull(notifications::byKey)
            .filter { it.atMillis >= since }
    }

    /** Replaces the list of notifications this device has yet to show; see [undisplayed]. */
    fun setUndisplayed(messages: List<NotificationMessage>) =
        marketFeeds.putDeviceSetting(
            UNDISPLAYED_KEY,
            messages
                .map { it.key }
                .distinct()
                .takeLast(UNDISPLAYED_LIMIT)
                .joinToString("\n")
                .ifEmpty { null },
        )

    /** Acknowledges each pending message only after the host accepts it. A blocked post stops the batch. */
    fun dispatchUndisplayed(post: (NotificationMessage) -> Boolean): Int {
        var posted = 0
        for (message in undisplayed()) {
            if (!post(message)) break
            db.transaction {
                setUndisplayed(undisplayed().filterNot { it.key == message.key })
            }
            posted++
        }
        return posted
    }

    /**
     * Evaluates alerts and notification settings against the cached market list, and returns the notifications to show
     * now. Each is recorded before it is returned, in the same transaction as the alert states, so no event is
     * recorded twice, even across restarts or when two processes evaluate at once. With [queueForDevice], pending
     * device delivery is saved in that transaction too. [localDay] (for example "2026-11-08") and
     * [localHour] come from the device clock: the daily update is sent once per local day, from 9:00.
     */
    fun evaluate(
        localDay: String,
        localHour: Int,
        queueForDevice: Boolean = false,
    ): List<NotificationMessage> {
        val nowMillis = now()
        val code =
            app.assets
                .currency()
                .value
                .lowercase()
        val feed =
            if (app.market.consent()) {
                marketFeeds.markets(code)?.takeIf { nowMillis - it.observedAtMillis <= AlertRules.MAX_PRICE_AGE_MILLIS }
            } else {
                null
            }
        val listings = feed?.items.orEmpty().associateBy { it.coinId }
        val preferences = preferences()
        val daily =
            if (preferences.dailyUpdate && localHour >= 9 && !notifications.delivered("daily:$localDay")) dailyUpdate(localDay) else null
        val followed =
            if (preferences.priceMoves || preferences.highsAndLows) {
                (
                    app.market.favorites() +
                        app
                            .snapshot()
                            .valuations
                            .filter { it.amount.atomicUnits.sign > 0 }
                            .map { it.asset }
                ).mapNotNull(app.market::coinId)
                    .toSet()
            } else {
                emptySet()
            }
        return db.transaction {
            val delivered = mutableListOf<NotificationMessage>()

            fun deliver(message: NotificationMessage) {
                if (notifications.record(message)) delivered += message
            }
            if (feed != null) {
                val rules = notifications.alerts().filter { it.enabled && it.currency == code }
                if (rules.any { it.coinId in listings } || followed.any { it in listings }) {
                    val key = "$LAST_PRICE_CHECK:$code"
                    val last = marketFeeds.deviceSetting(key)?.toLongOrNull()
                    if (last == null || nowMillis > last) marketFeeds.putDeviceSetting(key, nowMillis.toString())
                }
                rules.forEach { alert ->
                    val listing = listings[alert.coinId] ?: return@forEach
                    val step = AlertRules.step(alert, listing.price, feed.observedAtMillis, nowMillis)
                    if (step.alert != alert) notifications.save(step.alert)
                    if (step.fired) {
                        val title =
                            when (alert.condition) {
                                AlertCondition.ABOVE -> "${alert.symbol} is above ${NotificationText.price(alert.threshold, code)}"
                                AlertCondition.BELOW -> "${alert.symbol} is below ${NotificationText.price(alert.threshold, code)}"
                                AlertCondition.MOVE ->
                                    "${alert.symbol} moved " +
                                        NotificationText.percent(AlertRules.percentChange(alert.reference!!, listing.price))
                            }
                        deliver(
                            NotificationMessage(
                                "alert:${alert.id}:${feed.observedAtMillis}",
                                NotificationKind.PRICE_ALERT,
                                title,
                                "${listing.name} is ${NotificationText.price(listing.price, code)} on CoinGecko.",
                                nowMillis,
                                alert.id,
                                alert.coinId,
                            ),
                        )
                    }
                }
                followed.mapNotNull { listings[it] }.forEach { listing ->
                    val change = listing.change24h
                    if (preferences.priceMoves && change != null && kotlin.math.abs(change) >= SIGNIFICANT_MOVE_PERCENT) {
                        val direction = if (change > 0) "up" else "down"
                        deliver(
                            NotificationMessage(
                                "move:${listing.coinId}:$localDay:$direction",
                                NotificationKind.PRICE_MOVE,
                                "${listing.symbol} is $direction ${NotificationText.percent(change).trimStart('+', '-')} in 24 hours",
                                "${listing.name} is ${NotificationText.price(listing.price, code)} on CoinGecko.",
                                nowMillis,
                                coinId = listing.coinId,
                            ),
                        )
                    }
                    if (preferences.highsAndLows) {
                        val recent = { at: Long? -> at != null && feed.observedAtMillis - at in 0..86_400_000L }
                        if (recent(listing.allTimeHighAtMillis)) {
                            deliver(
                                NotificationMessage(
                                    "ath:${listing.coinId}:${listing.allTimeHighAtMillis!! / 86_400_000L}",
                                    NotificationKind.ALL_TIME_HIGH,
                                    "${listing.symbol} reached an all-time high",
                                    "${listing.name} reached ${NotificationText.price(listing.allTimeHigh!!, code)} on CoinGecko.",
                                    nowMillis,
                                    coinId = listing.coinId,
                                ),
                            )
                        }
                        if (recent(listing.allTimeLowAtMillis)) {
                            deliver(
                                NotificationMessage(
                                    "atl:${listing.coinId}:${listing.allTimeLowAtMillis!! / 86_400_000L}",
                                    NotificationKind.ALL_TIME_LOW,
                                    "${listing.symbol} reached an all-time low",
                                    "${listing.name} fell to ${NotificationText.price(listing.allTimeLow!!, code)} on CoinGecko.",
                                    nowMillis,
                                    coinId = listing.coinId,
                                ),
                            )
                        }
                    }
                }
            }
            daily?.let(::deliver)
            if (queueForDevice && delivered.isNotEmpty()) setUndisplayed(undisplayed() + delivered)
            if (delivered.isNotEmpty()) notifications.trim(NOTIFICATION_HISTORY_SIZE)
            delivered
        }
    }

    /**
     * One scheduled or on-demand notification check: refreshes the market list when it is older than
     * [marketMaxAgeMillis] (a failed refresh keeps the cached list), then evaluates. Does nothing while no alert or
     * notification setting is on.
     */
    fun runCheck(
        marketTransport: (url: String, apiKey: String?) -> String,
        localDay: String,
        localHour: Int,
        marketMaxAgeMillis: Long = NOTIFICATION_MARKET_AGE_MILLIS,
        queueForDevice: Boolean = false,
    ): List<NotificationMessage> {
        if (!active()) return emptyList()
        if (app.market.consent()) runCatching { app.market.refreshFeeds(marketTransport, marketMaxAgeMillis) }
        return evaluate(localDay, localHour, queueForDevice)
    }

    /** The day's portfolio summary; amounts are left out while amounts are hidden, as notifications show on the lock screen. */
    private fun dailyUpdate(localDay: String): NotificationMessage? {
        val end = now()
        val result = app.analytics.moneyWeightedReturn(null, end - 86_400_000L, end)
        // The worth is the priced total the app shows, not the return's end value: the return leaves out a coin that
        // lacks a price at any point of the day, even one priced now.
        val held = app.snapshot().valuations.filter { it.amount.atomicUnits.sign != 0 }
        val priced = held.mapNotNull { it.value }
        // Nothing held is worth zero; holdings of which none has a price have no worth to report.
        if (held.isNotEmpty() && priced.isEmpty()) return null
        val value =
            priced.fold(
                io.valroot.core.model.ExactDecimal
                    .parse("0"),
            ) { sum, v -> sum + v }
        val leftOut =
            result.leftOutAssets
                .takeIf { it > 0 }
                ?.let { " (${if (it == 1) "1 coin" else "$it coins"} without a price left out)" }
                .orEmpty()
        val change = result.periodReturn?.let { "${NotificationText.percent(it * 100)} in 24 hours$leftOut" }
        val body =
            if (app.settings.general().hideAmounts) {
                change?.let { "Your portfolio is $it." } ?: "Your portfolio's 24-hour change is not available."
            } else {
                "Your portfolio is worth ${NotificationText.price(value, result.currency.value)}" + (change?.let { ", $it." } ?: ".")
            }
        return NotificationMessage("daily:$localDay", NotificationKind.DAILY_UPDATE, "Daily portfolio update", body, end)
    }
}

private const val LAST_PRICE_CHECK = "notifications_last_price_check"
private const val UNDISPLAYED_KEY = "notifications_undisplayed"

/** How long a notification that could not be shown is offered again: after a day it is no longer news. */
private const val UNDISPLAYED_MAX_AGE_MILLIS = 86_400_000L

/** At most this many notifications wait to be shown; older ones are dropped first. */
private const val UNDISPLAYED_LIMIT = 20
