package io.github.naserelziadna.footprint

import android.app.Application
import android.content.Context

class FootprintApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        AppLog.start(this)
    }

    /** Lives as long as the process, so a search survives the activity being recreated or closed. */
    val state by lazy { AppState(this) }
}

val Context.appState: AppState get() = (applicationContext as FootprintApplication).state
