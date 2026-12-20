package com.nightwise.app

import android.content.Context
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import org.json.JSONObject

/**
 * Talks to the Nightwise watch app (if installed) over the Wearable Data Layer:
 * the watch buzzes whenever the alarm rings here (including an early smart-window ring),
 * and its Turn off / Snooze buttons act on the ringing alarm.
 */
object Watch {
    const val CAPABILITY = "nightwise_watch"
    const val RING = "/nw/ring"
    const val STOP = "/nw/stop"
    const val OFF = "/nw/off"
    const val SNOOZE = "/nw/snooze"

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

    private fun send(ctx: Context, path: String, body: String) {
        val app = ctx.applicationContext
        try {
            Wearable.getCapabilityClient(app)
                .getCapability(CAPABILITY, CapabilityClient.FILTER_REACHABLE)
                .addOnSuccessListener { info ->
                    val mc = Wearable.getMessageClient(app)
                    for (node in info.nodes) mc.sendMessage(node.id, path, body.toByteArray())
                }
        } catch (_: Exception) {
            // No Google Play services / no Wear OS app on this phone: nothing to tell.
        }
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
