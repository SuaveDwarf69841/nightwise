package com.nightwise.app

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import java.util.Calendar

object Alarm {
    private const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    const val NOTIF_ID = 2

    private fun op(ctx: Context, id: String? = null): PendingIntent {
        val i = Intent(ctx, AlarmReceiver::class.java).putExtra("snooze", true)
        if (id != null) i.putExtra("id", id)
        return PendingIntent.getBroadcast(ctx, 10, i, FLAGS)
    }

    fun canExact(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 31 || ctx.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    /** Schedules a snooze ring. Regular alarms are scheduled by [Alarms]. */
    fun schedule(ctx: Context, at: Long, id: String? = null) {
        if (at <= System.currentTimeMillis()) return
        val am = ctx.getSystemService(AlarmManager::class.java)
        val show = PendingIntent.getActivity(ctx, 11, Intent(ctx, MainActivity::class.java), FLAGS)
        if (canExact(ctx)) {
            am.setAlarmClock(AlarmManager.AlarmClockInfo(at, show), op(ctx, id))
        } else {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, op(ctx, id))
        }
    }

    fun cancel(ctx: Context) {
        ctx.getSystemService(AlarmManager::class.java).cancel(op(ctx))
    }

    fun snooze(ctx: Context, minutes: Int, id: String?) {
        schedule(ctx, System.currentTimeMillis() + minutes * 60_000L, id)
    }

    /** Ring now: full-screen alarm notification that opens AlarmActivity. */
    fun fire(ctx: Context, id: String?) {
        cancel(ctx)
        try { ctx.getSystemService(NotificationManager::class.java).cancel(UpcomingReceiver.NOTIF_ID) } catch (_: Exception) { }
        val i = Intent(ctx, AlarmActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (id != null) i.putExtra("id", id)
        val label = Alarms.find(ctx, id)?.label ?: "Alarm"
        val fs = PendingIntent.getActivity(ctx, 12, i, FLAGS)
        val n = NotificationCompat.Builder(ctx, App.CH_ALARM)
            .setSmallIcon(R.drawable.ic_moon)
            .setContentTitle(if (label.isBlank()) "Alarm" else label)
            .setContentText("Tap to turn off your alarm")
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setFullScreenIntent(fs, true)
            .setContentIntent(fs)
            .setOngoing(true)
            .build()
        try {
            ctx.getSystemService(NotificationManager::class.java).notify(NOTIF_ID, n)
        } catch (_: SecurityException) { }
        try { ctx.startActivity(i) } catch (_: Exception) { }
    }
}

object Bedtime {
    private const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

    /** Weekday (0 = Sunday) of the evening a bedtime belongs to; a 00:30 bedtime belongs to the evening before. */
    fun eveningDow(t: Long): Int = Logic.eveningDow(t)

    /** Extra minutes of lead and the reason, for that evening (0 and null if none). */
    fun extra(ctx: Context, dow: Int): Pair<Int, String?> = try {
        val o = org.json.JSONObject(Store.prefs(ctx).getString("remExtra", "{}") ?: "{}").optJSONObject(dow.toString())
        if (o == null) Pair(0, null) else Pair(o.optInt("x", 0).coerceIn(0, 60), o.optString("why", "").takeIf { it.isNotBlank() })
    } catch (_: Exception) { Pair(0, null) }

    fun schedule(ctx: Context) {
        val p = Store.prefs(ctx)
        val am = ctx.getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getBroadcast(ctx, 21, Intent(ctx, BedtimeReceiver::class.java), FLAGS)
        am.cancel(pi)
        if (!p.getBoolean("remOn", false)) return
        // Try today and the following days; each evening may start earlier if its weekday is flagged.
        var c: Calendar? = null
        for (d in 0..8) {
            val bed = Calendar.getInstance()
            bed.add(Calendar.DAY_OF_YEAR, d)
            bed.set(Calendar.HOUR_OF_DAY, p.getInt("remH", 22))
            bed.set(Calendar.MINUTE, p.getInt("remM", 30))
            bed.set(Calendar.SECOND, 0)
            bed.set(Calendar.MILLISECOND, 0)
            val r = bed.clone() as Calendar
            r.add(Calendar.MINUTE, -(p.getInt("remLead", 30) + extra(ctx, eveningDow(bed.timeInMillis)).first))
            if (r.timeInMillis > System.currentTimeMillis() + 60_000L) { c = r; break }
        }
        if (c == null) return
        if (Alarm.canExact(ctx)) {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, c.timeInMillis, pi)
        } else {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, c.timeInMillis, pi)
        }
    }
}

/** Daily morning-light nudge at the time that best anchors (or shifts) the body clock. */
object LightNudge {
    private const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

    fun schedule(ctx: Context) {
        val p = Store.prefs(ctx)
        val am = ctx.getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getBroadcast(ctx, 41, Intent(ctx, LightReceiver::class.java), FLAGS)
        am.cancel(pi)
        if (!p.getBoolean("lightOn", false)) return
        val c = Calendar.getInstance()
        c.set(Calendar.HOUR_OF_DAY, p.getInt("lightH", 7))
        c.set(Calendar.MINUTE, p.getInt("lightM", 0))
        c.set(Calendar.SECOND, 0)
        c.set(Calendar.MILLISECOND, 0)
        while (c.timeInMillis <= System.currentTimeMillis() + 60_000L) c.add(Calendar.DAY_OF_YEAR, 1)
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, c.timeInMillis, pi)
    }
}

/** Weekly summary notice: Mondays, an hour after a typical weekday wake time. */
object WeeklyNudge {
    private const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

    fun schedule(ctx: Context) {
        val p = Store.prefs(ctx)
        val am = ctx.getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getBroadcast(ctx, 91, Intent(ctx, WeeklyReceiver::class.java), FLAGS)
        am.cancel(pi)
        if (!p.getBoolean("weekOn", false)) return
        val t = Logic.nextMonday(System.currentTimeMillis(), p.getInt("weekH", 7), p.getInt("weekM", 0))
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi)
    }
}
