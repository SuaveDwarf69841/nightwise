package com.nightwise.wear

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import org.json.JSONObject

/** What the phone sent with a ring. */
data class RingInfo(val label: String, val smart: Boolean, val snoozeMin: Int, val canOff: Boolean, val gentle: Boolean) {
    companion object {
        fun parse(s: String): RingInfo = try {
            val o = JSONObject(s)
            RingInfo(
                o.optString("label", "Alarm").ifBlank { "Alarm" },
                o.optBoolean("smart", false),
                o.optInt("snooze", 0).coerceAtLeast(0),
                o.optBoolean("off", true),
                o.optBoolean("gentle", true)
            )
        } catch (_: Exception) { RingInfo("Alarm", false, 0, true, true) }
    }
}

object Ringing {
    const val RING = "/nw/ring"
    const val STOP = "/nw/stop"
    const val OFF = "/nw/off"
    const val SNOOZE = "/nw/snooze"
    private const val CH_RING = "ring"
    private const val CH_QUIET = "ring_quiet"
    private const val NOTIF_ID = 1

    @Volatile var current: RingInfo? = null

    private fun channels(nm: NotificationManager) {
        val ring = NotificationChannel(CH_RING, "Alarm", NotificationManager.IMPORTANCE_HIGH)
        ring.enableVibration(true)
        ring.vibrationPattern = longArrayOf(0L, 400L, 1600L)
        ring.setSound(null, null)
        nm.createNotificationChannel(ring)
        val quiet = NotificationChannel(CH_QUIET, "Alarm (on screen)", NotificationManager.IMPORTANCE_HIGH)
        quiet.enableVibration(false)
        quiet.setSound(null, null)
        nm.createNotificationChannel(quiet)
    }

    /**
     * Shows the ringing screen. The notification buzzes on its own until the screen opens, in case the watch
     * doesn't allow it to open straight away; the screen then takes over with its gentle, rising buzz.
     */
    fun start(ctx: Context, info: RingInfo) {
        current = info
        val nm = ctx.getSystemService(NotificationManager::class.java)
        channels(nm)
        val n = notification(ctx, info, CH_RING)
        n.flags = n.flags or Notification.FLAG_INSISTENT
        try { nm.notify(NOTIF_ID, n) } catch (_: SecurityException) { }
        RingActivity.live?.get()?.let { a -> a.runOnUiThread { a.show(info) }; return }
        try {
            ctx.startActivity(Intent(ctx, RingActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) { }
    }

    /** Called by the ringing screen once it's showing: same notification, without its own buzz. */
    fun quieten(ctx: Context) {
        val info = current ?: return
        try { ctx.getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification(ctx, info, CH_QUIET)) } catch (_: SecurityException) { }
    }

    fun stop(ctx: Context) {
        current = null
        ctx.getSystemService(NotificationManager::class.java).cancel(NOTIF_ID)
        RingActivity.live?.get()?.let { a -> a.runOnUiThread { a.finishRing() } }
    }

    /** Turn off or snooze on the phone, and stop here straight away. */
    fun act(ctx: Context, path: String) {
        stop(ctx)
        val app = ctx.applicationContext
        Wearable.getNodeClient(app).connectedNodes.addOnSuccessListener { nodes ->
            val mc = Wearable.getMessageClient(app)
            for (node in nodes) mc.sendMessage(node.id, path, ByteArray(0))
        }
    }

    private fun notification(ctx: Context, info: RingInfo, channel: String): Notification {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(
            ctx, 1, Intent(ctx, RingActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), flags
        )
        val b = Notification.Builder(ctx, channel)
            .setSmallIcon(R.drawable.ic_moon)
            .setContentTitle(info.label)
            .setContentText(if (info.smart) "Light sleep, a good moment to wake" else "Alarm")
            .setCategory(Notification.CATEGORY_ALARM)
            .setFullScreenIntent(open, true)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(channel == CH_QUIET)
        if (info.snoozeMin > 0) b.addAction(action(ctx, 2, SNOOZE, "Snooze ${info.snoozeMin} min"))
        if (info.canOff) b.addAction(action(ctx, 3, OFF, "Turn off"))
        return b.build()
    }

    private fun action(ctx: Context, req: Int, path: String, title: String): Notification.Action {
        val pi = PendingIntent.getBroadcast(
            ctx, req, Intent(ctx, ActionReceiver::class.java).putExtra("path", path),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Action.Builder(null, title, pi).build()
    }
}

/** Messages from the phone app: start or stop ringing, or the bedtime buzz. */
class RingListener : WearableListenerService() {
    override fun onMessageReceived(e: MessageEvent) {
        when (e.path) {
            Ringing.RING -> Ringing.start(this, RingInfo.parse(String(e.data)))
            Ringing.STOP -> Ringing.stop(this)
            Nudge.NUDGE -> Nudge.show(this, String(e.data))
        }
    }
}

/** Turn off / Snooze from the notification. */
class ActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val path = intent.getStringExtra("path") ?: return
        if (path == Ringing.OFF || path == Ringing.SNOOZE) Ringing.act(context, path)
    }
}
