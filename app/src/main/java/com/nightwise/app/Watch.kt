package com.nightwise.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.text.format.DateFormat
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import org.json.JSONObject
import java.util.Date

/**
 * Talks to the Nightwise watch app (if installed) over the Wearable Data Layer:
 * the watch buzzes whenever the alarm rings here (including an early smart-window ring),
 * and its Turn off / Snooze buttons act on the ringing alarm. Optionally it also gives a gentle buzz at lights-out.
 */
object Watch {
    const val CAPABILITY = "nightwise_watch"
    const val RING = "/nw/ring"
    const val STOP = "/nw/stop"
    const val OFF = "/nw/off"
    const val SNOOZE = "/nw/snooze"
    const val NUDGE = "/nw/nudge"

    /** Starts the watch buzzing. [canOff] is false for alarms with a challenge, which must be solved on the phone. */
    fun ring(ctx: Context, label: String, smart: Boolean, snoozeMin: Int, canOff: Boolean, gentle: Boolean) {
        val o = JSONObject()
            .put("label", label)
            .put("smart", smart)
            .put("snooze", snoozeMin)
            .put("off", canOff)
            .put("gentle", gentle)
        send(ctx, RING, o.toString())
    }

    fun stop(ctx: Context) = send(ctx, STOP, "")

    /** The bedtime buzz: [time] is tonight's lights-out, shown on the watch. */
    fun nudge(ctx: Context, time: String, done: () -> Unit) = send(ctx, NUDGE, JSONObject().put("time", time).toString(), done)

    /** Sends to every reachable watch with the Nightwise app; [done] runs once it's handed over (or there's nobody to tell). */
    private fun send(ctx: Context, path: String, body: String, done: () -> Unit = {}) {
        val app = ctx.applicationContext
        try {
            Wearable.getCapabilityClient(app)
                .getCapability(CAPABILITY, CapabilityClient.FILTER_REACHABLE)
                .addOnSuccessListener { info ->
                    val mc = Wearable.getMessageClient(app)
                    for (node in info.nodes) mc.sendMessage(node.id, path, body.toByteArray())
                    done()
                }
                .addOnFailureListener { done() }
        } catch (_: Exception) {
            // No Google Play services / no Wear OS app on this phone: nothing to tell.
            done()
        }
    }
}

/**
 * Optional (off by default): a gentle buzz on the watch at the planned lights-out, the same time the bedtime
 * reminder and "start tracking on charge" use. Skipped if tracking has already started (a night from before that
 * is still waiting to be saved doesn't count).
 */
object WatchNudge {
    private const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

    private fun pi(ctx: Context) = PendingIntent.getBroadcast(ctx, 70, Intent(ctx, WatchNudgeReceiver::class.java), FLAGS)

    fun schedule(ctx: Context) {
        val p = Store.prefs(ctx)
        val am = ctx.getSystemService(AlarmManager::class.java)
        am.cancel(pi(ctx))
        if (!p.getBoolean("watchNudge", false)) return
        val at = Logic.nextBedAfter(System.currentTimeMillis(), p.getInt("remH", 22), p.getInt("remM", 30))
        if (Alarm.canExact(ctx)) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi(ctx))
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi(ctx))
    }

    /** Buzzes the watch if it's lights-out now. Calls [done] when finished, whether or not it buzzed. */
    fun fire(ctx: Context, done: () -> Unit) {
        val p = Store.prefs(ctx)
        val now = System.currentTimeMillis()
        val bed = Logic.bedAtOrBefore(now, p.getInt("remH", 22), p.getInt("remM", 30))
        if (!p.getBoolean("watchNudge", false) || now - bed > Logic.NUDGE_LATE_MS || TrackingService.recording(ctx)) { done(); return }
        Watch.nudge(ctx, DateFormat.getTimeFormat(ctx).format(Date(bed)), done)
    }
}

class WatchNudgeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        WatchNudge.schedule(context)
        val pending = goAsync()
        WatchNudge.fire(context) { pending.finish() }
    }
}

/** Receives Turn off and Snooze from the watch. */
class WatchListener : WearableListenerService() {
    override fun onMessageReceived(e: MessageEvent) {
        val off = when (e.path) {
            Watch.OFF -> true
            Watch.SNOOZE -> false
            else -> return
        }
        val ringing = AlarmActivity.live?.get()
        if (ringing != null) {
            ringing.runOnUiThread { if (off) ringing.watchOff() else ringing.watchSnooze() }
        } else {
            // Nothing ringing here any more (e.g. it already timed out): just make sure the watch stops.
            Watch.stop(this)
        }
    }
}
