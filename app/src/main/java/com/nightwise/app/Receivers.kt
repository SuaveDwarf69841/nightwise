package com.nightwise.app

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.text.format.DateFormat
import java.util.Date
import androidx.core.app.NotificationCompat
import java.util.Calendar

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra("id")
        val snooze = intent.getBooleanExtra("snooze", false)
        val t = intent.getLongExtra("t", 0L)
        if (!snooze && id != null) {
            // Already rung early by the smart window: skip this one and line up the next alarm.
            if (Alarms.wasHandled(context, id, t)) {
                Alarms.reschedule(context)
                return
            }
            Alarms.handled(context, id, t)
            Alarms.setSnoozes(context, id, 0) // a fresh ring starts a fresh snooze count
        }
        Alarm.fire(context, id)
    }
}

class BedtimeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val p = Store.prefs(context)
        if (p.getBoolean("remOn", false)) {
            val bed = Calendar.getInstance()
            bed.set(Calendar.HOUR_OF_DAY, p.getInt("remH", 22))
            bed.set(Calendar.MINUTE, p.getInt("remM", 30))
            val time = DateFormat.getTimeFormat(context).format(bed.time)
            // The bedtime this reminder is for: the next occurrence of remH:remM after now.
            bed.set(Calendar.SECOND, 0)
            if (bed.timeInMillis < System.currentTimeMillis()) bed.add(Calendar.DAY_OF_YEAR, 1)
            val ex = Bedtime.extra(context, Bedtime.eveningDow(bed.timeInMillis))
            val lead = p.getInt("remLead", 30) + ex.first
            val open = PendingIntent.getActivity(
                context, 20, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
            )
            val n = NotificationCompat.Builder(context, App.CH_BED)
                .setSmallIcon(R.drawable.ic_moon)
                .setContentTitle("Wind down: bedtime at $time")
                .setContentText(ex.second ?: "Dim the lights and put screens away. Bed in $lead min.")
                .setStyle(NotificationCompat.BigTextStyle().bigText(
                    (ex.second?.let { it + " " } ?: "") + "Dim the lights and put screens away. Bed in $lead min."))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            try {
                context.getSystemService(NotificationManager::class.java).notify(3, n)
            } catch (_: SecurityException) { }
        }
        Bedtime.schedule(context)
    }
}

class LightReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (Store.prefs(context).getBoolean("lightOn", false)) {
            val open = PendingIntent.getActivity(
                context, 40, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
            )
            val n = NotificationCompat.Builder(context, App.CH_BED)
                .setSmallIcon(R.drawable.ic_moon)
                .setContentTitle("Time for some daylight")
                .setContentText("10 to 30 minutes outside, or by a bright window, sets your body clock for the day.")
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            try {
                context.getSystemService(NotificationManager::class.java).notify(4, n)
            } catch (_: SecurityException) { }
        }
        LightNudge.schedule(context)
    }
}

/**
 * Re-arms everything after a reboot, an app update, a clock or time-zone change (alarms are stored as
 * wall-clock times, so 7:00 must be recalculated in the new zone), or when exact-alarm access is granted.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in TRIGGERS) return
        if (intent.action == Intent.ACTION_TIMEZONE_CHANGED) java.util.TimeZone.setDefault(null)
        Bedtime.schedule(context)
        LightNudge.schedule(context)
        WeeklyNudge.schedule(context)
        Alarms.reschedule(context)
        TrackingService.ensure(context, false) // the phone restarted mid-night: carry on tracking
        AutoTrack.schedule(context)
        WatchNudge.schedule(context)
    }

    companion object {
        val TRIGGERS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_TIME_CHANGED,
            "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED"
        )
    }
}

/** "Upcoming alarm" notice an hour ahead, with a button to dismiss that ring early. */
class UpcomingReceiver : BroadcastReceiver() {
    companion object { const val NOTIF_ID = 5 }

    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra("id") ?: return
        val t = intent.getLongExtra("t", 0L)
        val nm = context.getSystemService(NotificationManager::class.java)
        if (intent.getBooleanExtra("dismiss", false)) {
            Alarms.handled(context, id, t)
            nm.cancel(NOTIF_ID)
            return
        }
        if (Alarms.wasHandled(context, id, t)) return
        val a = Alarms.find(context, id)
        val dismiss = PendingIntent.getBroadcast(
            context, 53,
            Intent(context, UpcomingReceiver::class.java).putExtra("id", id).putExtra("t", t).putExtra("dismiss", true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val open = PendingIntent.getActivity(context, 54, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(context, App.CH_BED)
            .setSmallIcon(R.drawable.ic_moon)
            .setContentTitle("Upcoming alarm " + DateFormat.getTimeFormat(context).format(Date(t)))
            .setContentText(a?.label?.takeIf { it.isNotBlank() } ?: "Alarm")
            .setContentIntent(open)
            .addAction(0, "Dismiss now", dismiss)
            .setAutoCancel(true)
            .build()
        try { nm.notify(NOTIF_ID, n) } catch (_: SecurityException) { }
    }
}

/** Wake-up check: 5 minutes after you turn off an alarm, asks if you're up; rings again 2 minutes later if not. */
class CheckReceiver : BroadcastReceiver() {
    companion object {
        const val NOTIF_ID = 6
        private const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

        fun start(ctx: Context, id: String?) {
            val am = ctx.getSystemService(android.app.AlarmManager::class.java)
            val i = Intent(ctx, CheckReceiver::class.java).putExtra("ask", true)
            if (id != null) i.putExtra("id", id)
            am.setAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + 5 * 60_000L,
                PendingIntent.getBroadcast(ctx, 60, i, FLAGS))
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        val nm = context.getSystemService(NotificationManager::class.java)
        val id = intent.getStringExtra("id")
        if (intent.getBooleanExtra("ack", false)) {
            Alarm.cancel(context) // cancels the pending re-ring
            nm.cancel(NOTIF_ID)
            return
        }
        if (intent.getBooleanExtra("ask", false)) {
            Alarm.schedule(context, System.currentTimeMillis() + 2 * 60_000L, id)
            val ackI = Intent(context, CheckReceiver::class.java).putExtra("ack", true)
            val ack = PendingIntent.getBroadcast(context, 61, ackI, FLAGS)
            val n = NotificationCompat.Builder(context, App.CH_ALARM)
                .setSmallIcon(R.drawable.ic_moon)
                .setContentTitle("Still awake?")
                .setContentText("Tap within 2 minutes or the alarm rings again.")
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setContentIntent(ack)
                .addAction(0, "I'm up", ack)
                .setAutoCancel(true)
                .build()
            try { nm.notify(NOTIF_ID, n) } catch (_: SecurityException) { }
        }
    }
}


/** 20 minutes after an alarm is turned off: if last night isn't logged yet, offer the one-tap quick log. */
class QuickLogReceiver : BroadcastReceiver() {
    companion object {
        const val NOTIF_ID = 8
        fun schedule(ctx: Context) {
            val am = ctx.getSystemService(android.app.AlarmManager::class.java)
            val pi = PendingIntent.getBroadcast(ctx, 56, Intent(ctx, QuickLogReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            am.setAndAllowWhileIdle(android.app.AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + 20 * 60_000L, pi)
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(Date())
        if (Store.prefs(context).getString("loggedDate", "") == today) return
        if (Store.isActive(context)) return // a tracked night is still being finished in the app
        val open = PendingIntent.getActivity(
            context, 57,
            Intent(context, MainActivity::class.java).putExtra("tab", "tonight").putExtra("quick", true)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = NotificationCompat.Builder(context, App.CH_BED)
            .setSmallIcon(R.drawable.ic_moon)
            .setContentTitle("Log last night?")
            .setContentText("One tap: Nightwise has a guess ready from your alarm and usual bedtime.")
            .setContentIntent(open)
            .addAction(0, "Log it", open)
            .setAutoCancel(true)
            .build()
        try { context.getSystemService(NotificationManager::class.java).notify(NOTIF_ID, n) } catch (_: SecurityException) { }
    }
}

/** Monday-morning notice that last week's summary is ready on Tonight. Only when there is one to show. */
class WeeklyReceiver : BroadcastReceiver() {
    companion object { const val NOTIF_ID = 13 }

    override fun onReceive(context: Context, intent: Intent) {
        val p = Store.prefs(context)
        val now = System.currentTimeMillis()
        // Only when Tonight will actually show the summary (3+ nights last week, not dismissed yet).
        val ready = Logic.weekReady(p.getString("weekNights", "") ?: "", now, Store.isActive(context))
            ?: Logic.recentlyLogged(p.getString("loggedDate", "") ?: "", now, 3)
        if (p.getBoolean("weekOn", false) && ready) {
            val open = PendingIntent.getActivity(
                context, 90, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
            )
            val n = NotificationCompat.Builder(context, App.CH_BED)
                .setSmallIcon(R.drawable.ic_moon)
                .setContentTitle("Your week in sleep")
                .setContentText("Last week's sleep, your sleep debt and one thing to try this week.")
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            try {
                context.getSystemService(NotificationManager::class.java).notify(NOTIF_ID, n)
            } catch (_: SecurityException) { }
        }
        WeeklyNudge.schedule(context)
    }
}
