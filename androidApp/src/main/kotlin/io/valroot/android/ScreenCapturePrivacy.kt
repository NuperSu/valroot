package io.valroot.android

import android.app.Activity
import android.os.Build
import android.view.WindowManager

internal const val CAPTURE_PREFS = "privacy"
internal const val BLOCK_CAPTURE = "block_screen_capture"

/** Recents protection remains on; before API 33 the secure flag is the only equivalent. */
internal fun Activity.applyCapturePrivacy(blockCapture: Boolean) {
    val hasSeparateRecentsControl = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    if (hasSeparateRecentsControl) setRecentsScreenshotEnabled(false)
    val flag = WindowManager.LayoutParams.FLAG_SECURE
    if (!hasSeparateRecentsControl || blockCapture) window.addFlags(flag) else window.clearFlags(flag)
}
