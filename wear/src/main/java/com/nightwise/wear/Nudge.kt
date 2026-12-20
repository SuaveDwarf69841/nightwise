package com.nightwise.wear

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import org.json.JSONObject

/** The bedtime buzz: two soft taps and a quiet card at the planned lights-out, sent by the phone. */
object Nudge {
    const val NUDGE = "/nw/nudge"
    private const val CH = "bedtime"
    private const val NOTIF_ID = 2

    fun show(ctx: Context, body: String) {
        val time = try { JSONObject(body).optString("time", "") } catch (_: Exception) { "" }
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val ch = NotificationChannel(CH, "Bedtime buzz", NotificationManager.IMPORTANCE_DEFAULT)
        ch.enableVibration(true)
        ch.vibrationPattern = longArrayOf(0L, 90L, 160L, 90L)
        ch.setSound(null, null)
        nm.createNotificationChannel(ch)
        val n = Notification.Builder(ctx, CH)
            .setSmallIcon(R.drawable.ic_moon)
            .setContentTitle("Lights out")
            .setContentText(if (time.isBlank()) "Time to put the day away." else "It's $time. Time to put the day away.")
            .setCategory(Notification.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setTimeoutAfter(30 * 60_000L)
            .build()
        try { nm.notify(NOTIF_ID, n) } catch (_: SecurityException) { }
    }
}
