package com.example.droiddaemon

import android.app.Application
import com.example.droiddaemon.util.Notifications

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Notifications.ensureChannels(this)
    }
}
