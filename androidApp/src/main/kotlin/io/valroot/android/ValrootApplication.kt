package io.valroot.android

import android.app.Application
import io.valroot.ui.host.JvmDatabaseFiles

class ValrootApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        // Activity recreation can overlap a restore. Only the process start is safe for this sweep.
        try {
            JvmDatabaseFiles.clearAbandonedStaging(getDatabasePath("portfolio.sqlite").toPath().parent)
        } catch (_: java.io.IOException) {
            android.util.Log.w("Valroot", "Could not remove abandoned restore files")
        }
    }
}
