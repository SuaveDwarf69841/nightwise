package com.nightwise.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        createChannels(this)
    }

    companion object {
        const val CH_TRACK = "tracking"
        const val CH_ALARM = "alarm"
        const val CH_BED = "bedtime"
        const val CH_UPDATE = "updates"

        fun createChannels(ctx: Context) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(CH_TRACK, "Sleep tracking", NotificationManager.IMPORTANCE_LOW)
            )
            val alarm = NotificationChannel(CH_ALARM, "Wake-up alarm", NotificationManager.IMPORTANCE_HIGH)
            alarm.setSound(null, null) // AlarmActivity plays its own gently rising sound
            alarm.enableVibration(false)
            alarm.setBypassDnd(true) // honoured only if the user grants Do Not Disturb access; alarms use the alarm category either way
            nm.createNotificationChannel(alarm)
            nm.createNotificationChannel(
                NotificationChannel(CH_BED, "Bedtime reminders", NotificationManager.IMPORTANCE_DEFAULT)
            )
            nm.createNotificationChannel(
                NotificationChannel(CH_UPDATE, "App updates", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }
}
