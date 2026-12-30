package com.rrr.app

import android.app.Application
import com.onesignal.OneSignal

// Initialise OneSignal pour les notifications (même App ID que le site).
class RrrApp : Application() {
    override fun onCreate() {
        super.onCreate()
        OneSignal.initWithContext(this, "e87ab680-a8f4-48de-8030-6d03a6a4aa1c")
    }
}
