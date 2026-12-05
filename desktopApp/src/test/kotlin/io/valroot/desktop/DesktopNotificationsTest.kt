package io.valroot.desktop

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A notification helper that fails (no notification service) is reported, so the alert is offered again later. */
class DesktopNotificationsTest {
    @Test fun aHelperThatFailsIsReportedAsNotShown() {
        assertTrue(DesktopNotifications.send(listOf("sh", "-c", "exit 0")))
        assertFalse(DesktopNotifications.send(listOf("sh", "-c", "exit 1")))
    }
}
