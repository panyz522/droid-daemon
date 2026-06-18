package com.example.droiddaemon

import android.app.Application
import com.example.droiddaemon.service.Heartbeat
import com.example.droiddaemon.service.MonitorService
import com.example.droiddaemon.util.Notifications
import com.example.droiddaemon.work.WatchdogWorker

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Notifications.ensureChannels(this)
        // The process can be revived by the system at any time (e.g. to deliver an
        // SMS broadcast). Re-arm all longevity machinery whenever we come up so a
        // prior OEM kill self-heals instead of staying dead until reboot.
        MonitorService.start(this)
        WatchdogWorker.schedule(this)
        Heartbeat.schedule(this)
    }
}
