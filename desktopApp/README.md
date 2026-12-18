# Desktop tray and notifications

Closing the window quits Valroot by default. On a desktop with a working system tray, choose
**Window → Keep running in tray after closing** to opt in. The tray's **Show Valroot**
action restores the same window. Use **Quit Valroot** in the tray or the Window menu to
stop the app, including its background refresh and alert checks.

If you enabled a privacy-lock password, closing to the tray locks the portfolio immediately.
The icon displays only the Valroot name. It never shows balances, account names, or activity.
The tray choice stays on this desktop and is not part of device sync or portfolio backups.

Valroot uses the JVM's native system tray. Some Linux GNOME/Wayland sessions do not expose
a compatible tray to Java. In this case the tray option is unavailable and close quits
normally; no extension is required to use Valroot. If a tray disappears while the window
is hidden, Valroot shows the window again and reverts to normal close for that run.
Reopen the app to try the tray again. The temporary demo always quits when its window closes.

Close-to-tray does not enable any provider or background schedule by itself. Only existing
refresh and alert preferences apply. Valroot cannot check or deliver local alerts while the
app is fully quit, the computer is off, or the operating system suspends it. The desktop
notification service still controls whether handed-off notifications are actually displayed.
