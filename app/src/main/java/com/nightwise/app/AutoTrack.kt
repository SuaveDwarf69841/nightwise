package com.nightwise.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager

/**
 * Optional (off by default): from the planned lights-out, putting the phone on charge starts tracking by itself.
 * Android no longer tells apps about the charger unless they are running, so this looks every few minutes inside
 * the 4 hours after lights-out, once a night, and sleeps the rest of the day.
 */
object AutoTrack {
    private const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

    private fun pi(ctx: Context) = PendingIntent.getBroadcast(ctx, 60, Intent(ctx, AutoTrackReceiver::class.java), FLAGS)

    private fun bedH(ctx: Context) = Store.prefs(ctx).getInt("remH", 22)
    private fun bedM(ctx: Context) = Store.prefs(ctx).getInt("remM", 30)

    fun schedule(ctx: Context) {
        val p = Store.prefs(ctx)
        val am = ctx.getSystemService(AlarmManager::class.java)
        am.cancel(pi(ctx))
        if (!p.getBoolean("autoTrack", false)) return
        val at = Logic.autoCheckAt(System.currentTimeMillis(), bedH(ctx), bedM(ctx), p.getLong("autoNight", 0L))
        // An exact alarm is what lets the app start tracking from the background.
        if (Alarm.canExact(ctx)) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi(ctx))
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi(ctx))
    }

    private fun charging(ctx: Context): Boolean {
        val b = ctx.applicationContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return false
        return b.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
    }

    fun check(ctx: Context) {
        val p = Store.prefs(ctx)
        if (!p.getBoolean("autoTrack", false)) return
        val now = System.currentTimeMillis()
        val bed = Logic.bedAtOrBefore(now, bedH(ctx), bedM(ctx))
        if (now >= bed + Logic.AUTO_WINDOW_MS || Logic.sameNight(p.getLong("autoNight", 0L), bed)) return
        when {
            // Already tracking (or a night waiting to be saved): leave it, and don't start again tonight.
            Store.isActive(ctx) -> p.edit().putLong("autoNight", bed).apply()
            charging(ctx) -> {
                p.edit().putLong("autoNight", bed).apply()
                TrackingService.startWithNextAlarm(ctx)
            }
        }
    }
}

class AutoTrackReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        try { AutoTrack.check(context) } finally { AutoTrack.schedule(context) }
    }
}
