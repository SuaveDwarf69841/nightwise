package com.nightwise.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import org.json.JSONArray
import org.json.JSONObject

/** The alarm clock: stores alarms and keeps the next one scheduled with the system. */
object Alarms {
    /** Snoozes used for the current ring, kept in prefs so the count survives the app being closed. */
    fun snoozesUsed(ctx: Context, id: String?): Int = if (id == null) 0 else Store.prefs(ctx).getInt("snz_" + id, 0)
    fun setSnoozes(ctx: Context, id: String?, n: Int) { if (id != null) Store.prefs(ctx).edit().putInt("snz_" + id, n).apply() }
    /** When the current ring first went off (for smart snooze), kept across snoozes. */
    fun firstRing(ctx: Context, id: String?): Long = if (id == null) 0L else Store.prefs(ctx).getLong("snz0_" + id, 0L)
    fun setFirstRing(ctx: Context, id: String?, t: Long) { if (id != null) Store.prefs(ctx).edit().putLong("snz0_" + id, t).apply() }

    private const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

    fun load(ctx: Context): List<AlarmSpec> {
        val out = ArrayList<AlarmSpec>()
        try {
            val arr = JSONArray(Store.prefs(ctx).getString("alarms", "[]") ?: "[]")
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val d = o.optJSONArray("days") ?: JSONArray()
                val days = HashSet<Int>()
                for (j in 0 until d.length()) {
                    val v = d.optInt(j, -1)
                    if (v in 0..6) days.add(v)
                }
                out.add(
                    AlarmSpec(
                        id = o.optString("id", "a$i"),
                        h = o.optInt("h", 7).coerceIn(0, 23),
                        m = o.optInt("m", 0).coerceIn(0, 59),
                        days = days,
                        label = o.optString("label", "Alarm"),
                        on = o.optBoolean("on", true),
                        win = o.optInt("win", 0).coerceIn(0, 60),
                        snooze = o.optInt("snooze", 9).coerceIn(-1, 30),
                        chal = o.optString("chal", "none"),
                        gentle = o.optBoolean("gentle", true),
                        vib = o.optBoolean("vib", true),
                        sound = o.optString("sound", ""),
                        skip = o.optLong("skip", 0L),
                        check = o.optBoolean("check", false),
                        snzMax = o.optInt("snzMax", 0).coerceIn(0, 3)
                    )
                )
            }
        } catch (_: Exception) { }
        return out
    }

    fun toJson(list: List<AlarmSpec>): String {
        val arr = JSONArray()
        for (a in list) {
            val d = JSONArray()
            for (x in a.days.sorted()) d.put(x)
            arr.put(
                JSONObject().put("id", a.id).put("h", a.h).put("m", a.m).put("days", d)
                    .put("label", a.label).put("on", a.on).put("win", a.win).put("snooze", a.snooze)
                    .put("chal", a.chal).put("gentle", a.gentle).put("vib", a.vib)
                    .put("sound", a.sound).put("skip", a.skip).put("check", a.check).put("snzMax", a.snzMax)
            )
        }
        return arr.toString()
    }

    fun saveJson(ctx: Context, json: String) {
        val tmp = try { JSONArray(json); json } catch (_: Exception) { return }
        Store.prefs(ctx).edit().putString("alarms", tmp).apply()
        save(ctx, load(ctx))
    }

    private fun save(ctx: Context, list: List<AlarmSpec>) {
        Store.prefs(ctx).edit().putString("alarms", toJson(list)).apply()
        reschedule(ctx)
    }

    fun find(ctx: Context, id: String?): AlarmSpec? = if (id == null) null else load(ctx).firstOrNull { it.id == id }

    /** Next time [a] rings strictly after [from], or null if it is off. */
    fun occurrence(a: AlarmSpec, from: Long): Long? = Logic.occurrence(a, from)

    fun next(ctx: Context): Pair<AlarmSpec, Long>? {
        val p = Store.prefs(ctx)
        val now = System.currentTimeMillis()
        var best: Pair<AlarmSpec, Long>? = null
        for (a in load(ctx)) {
            val handled = p.getLong("handled_" + a.id, 0L)
            val t = occurrence(a, maxOf(now, handled + 60_000L, a.skip + 60_000L)) ?: continue
            if (best == null || t < best.second) best = Pair(a, t)
        }
        return best
    }

    fun reschedule(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val n = next(ctx)
        val intent = Intent(ctx, AlarmReceiver::class.java)
        val upcoming = PendingIntent.getBroadcast(ctx, 52, Intent(ctx, UpcomingReceiver::class.java), FLAGS)
        am.cancel(upcoming)
        NightwiseWidget.update(ctx)
        if (n == null) {
            am.cancel(PendingIntent.getBroadcast(ctx, 50, intent, FLAGS))
            return
        }
        // "Upcoming alarm" notice an hour before, with a Dismiss-now button.
        val noticeAt = n.second - 3_600_000L
        if (noticeAt > System.currentTimeMillis()) {
            val ui = Intent(ctx, UpcomingReceiver::class.java).putExtra("id", n.first.id).putExtra("t", n.second)
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, noticeAt, PendingIntent.getBroadcast(ctx, 52, ui, FLAGS))
        }
        intent.putExtra("id", n.first.id).putExtra("t", n.second)
        val pi = PendingIntent.getBroadcast(ctx, 50, intent, FLAGS)
        val show = PendingIntent.getActivity(ctx, 51, Intent(ctx, MainActivity::class.java), FLAGS)
        if (Alarm.canExact(ctx)) {
            am.setAlarmClock(AlarmManager.AlarmClockInfo(n.second, show), pi)
        } else {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, n.second, pi)
        }
    }

    /** Marks this occurrence as rung (one-time alarms switch off) and schedules the next alarm. */
    fun handled(ctx: Context, id: String, t: Long) {
        Store.prefs(ctx).edit().putLong("handled_$id", t).apply()
        val list = load(ctx)
        val a = list.firstOrNull { it.id == id }
        if (a != null && a.days.isEmpty()) {
            save(ctx, list.map { if (it.id == id) it.copy(on = false) else it })
        } else {
            reschedule(ctx)
        }
    }

    fun wasHandled(ctx: Context, id: String, t: Long): Boolean =
        Store.prefs(ctx).getLong("handled_$id", 0L) >= t
}
