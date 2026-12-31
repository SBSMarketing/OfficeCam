package com.officecam.app

import android.app.Application
import com.officecam.core.FirebaseSetup

class OfficeCamApp : Application() {
    var firebaseReady = false
        private set

    override fun onCreate() {
        super.onCreate()
        firebaseReady = runCatching { FirebaseSetup.initialize(this) }.getOrDefault(false)
    }
}
