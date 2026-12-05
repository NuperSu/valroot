package io.valroot.android

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import io.valroot.core.alerts.NotificationKind
import io.valroot.core.alerts.NotificationMessage

/** Opt-in check for a fresh emulator with notifications granted. It disables the price-alert channel. */
internal fun checkPriceAlertDelivery(context: Context) {
    val manager = context.getSystemService(NotificationManager::class.java)
    val now = System.currentTimeMillis()
    val first = NotificationMessage("Aa", NotificationKind.PRICE_ALERT, "Test alert", "First", now)
    val second = first.copy(key = "BB", body = "Second")
    check(first.key.hashCode() == second.key.hashCode())
    try {
        check(PriceAlertNotifications.post(context, listOf(first, second)) == 2)
        val tags = manager.activeNotifications.mapNotNull { it.tag }.toSet()
        check(first.key in tags && second.key in tags)

        val channel = manager.getNotificationChannel("price_alerts")
        manager.createNotificationChannel(NotificationChannel(channel.id, channel.name, NotificationManager.IMPORTANCE_NONE))
        check(!PriceAlertNotifications.canPost(context)) { "The alert channel is disabled" }
        check(PriceAlertNotifications.post(context, listOf(first.copy(key = "blocked"))) == 0)
        check(manager.activeNotifications.none { it.tag == "blocked" })
    } finally {
        manager.cancel(first.key, 0)
        manager.cancel(second.key, 0)
        manager.cancel("blocked", 0)
    }
}
