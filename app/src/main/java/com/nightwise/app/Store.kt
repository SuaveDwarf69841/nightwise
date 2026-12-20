package com.nightwise.app

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/** Native-side state: the current tracking session and reminder settings. */
object Store {
    fun prefs(ctx: Context): SharedPreferences =
        ctx.getSharedPreferences("nightwise", Context.MODE_PRIVATE)

    private fun file(ctx: Context) = File(ctx.filesDir, "session.csv")

    /** The whole journal the web UI keeps (see Bridge.loadData / saveData). */
    fun journalFile(ctx: Context) = File(ctx.filesDir, "journal.json")
    private fun soundFile(ctx: Context) = File(ctx.filesDir, "sound.csv")

    /** Sleep-sound clips live in filesDir/clips/<session start>/; the newest 14 nights are kept. */
    fun clipsRoot(ctx: Context) = File(ctx.filesDir, "clips")

    fun pruneClips(ctx: Context) {
        val dirs = clipsRoot(ctx).listFiles()?.filter { it.isDirectory }?.sortedByDescending { it.name.toLongOrNull() ?: 0L } ?: return
        dirs.drop(14).forEach { it.deleteRecursively() }
    }

    /** Writes a mono 16-bit WAV. */
    fun writeWav(f: File, pcm: ShortArray, rate: Int) {
        f.parentFile?.mkdirs()
        f.writeBytes(Logic.wav(pcm, rate))
    }

    fun appendSound(ctx: Context, t: Long, type: String, durMs: Long, loud: Double, clip: String) {
        soundFile(ctx).appendText(t.toString() + "," + type + "," + durMs + "," + String.format(Locale.US, "%.0f", loud) + "," + clip + "\n")
    }

    fun startSession(ctx: Context, alarmEnd: Long, windowMin: Int) {
        file(ctx).delete()
        soundFile(ctx).delete()
        prefs(ctx).edit()
            .putBoolean("active", true)
            .putLong("start", System.currentTimeMillis())
            .putLong("alarmEnd", alarmEnd)
            .putInt("window", windowMin)
            .putBoolean("fired", false)
            .putLong("stoppedAt", 0L)
            .putLong("micOffAt", 0L)
            .putBoolean("listening", false)
            .apply()
    }

    /** The microphone was lost (Android refused it, or it went silent) from [t]; tracking carries on with movement. */
    fun micOff(ctx: Context, t: Long) {
        val p = prefs(ctx)
        if (p.getLong("micOffAt", 0L) == 0L) p.edit().putLong("micOffAt", t).apply()
    }

    /** Listening is back (or the night is over): logs the lost stretch as a "micoff" sound event. */
    fun micOn(ctx: Context, t: Long) {
        val p = prefs(ctx)
        val from = p.getLong("micOffAt", 0L)
        if (from == 0L) return
        if (t - from >= 60_000L) appendSound(ctx, from, "micoff", t - from, 0.0, "")
        p.edit().putLong("micOffAt", 0L).apply()
    }

    fun micLost(ctx: Context) = prefs(ctx).getLong("micOffAt", 0L) > 0L

    /** The night's minute samples so far as [time, movement, sound movement (or -1)], to pick up after a restart. */
    fun readSamples(ctx: Context): List<Triple<Long, Double, Double>> {
        val f = file(ctx)
        if (!f.exists()) return emptyList()
        val out = ArrayList<Triple<Long, Double, Double>>()
        try {
            f.forEachLine { line ->
                val q = line.split(',')
                val t = q.getOrNull(0)?.toLongOrNull()
                val a = q.getOrNull(1)?.toDoubleOrNull()
                if (t != null && a != null) out.add(Triple(t, a, q.getOrNull(2)?.toDoubleOrNull() ?: -1.0))
            }
        } catch (_: Exception) { }
        return out
    }

    fun isActive(ctx: Context) = prefs(ctx).getBoolean("active", false)

    /** One line a minute: time, phone movement and, when listening, sound movement and seconds of snoring. */
    fun appendSample(ctx: Context, t: Long, activity: Double, soundMove: Double = -1.0, snoreSec: Double = 0.0) {
        val extra = if (soundMove >= 0) "," + String.format(Locale.US, "%.2f,%.1f", soundMove, snoreSec) else ""
        file(ctx).appendText(t.toString() + "," + String.format(Locale.US, "%.3f", activity) + extra + "\n")
    }

    fun markStopped(ctx: Context) {
        val p = prefs(ctx)
        if (p.getBoolean("active", false) && p.getLong("stoppedAt", 0L) == 0L) {
            p.edit().putLong("stoppedAt", System.currentTimeMillis()).apply()
        }
    }

    /**
     * True if a session left running is long over (e.g. the service was restarted the next afternoon).
     * It's marked stopped shortly after its alarm (or 12 h after starting), so the app can finish it without counting the extra hours.
     */
    fun stopIfStale(ctx: Context): Boolean {
        val p = prefs(ctx)
        if (!p.getBoolean("active", false) || p.getLong("stoppedAt", 0L) > 0L) return false
        val endAt = Logic.staleEnd(p.getLong("start", 0L), p.getLong("alarmEnd", 0L), System.currentTimeMillis()) ?: return false
        p.edit().putLong("stoppedAt", endAt).apply()
        return true
    }

    fun state(ctx: Context): String {
        val p = prefs(ctx)
        val o = JSONObject()
        o.put("active", p.getBoolean("active", false))
        o.put("start", p.getLong("start", 0L))
        o.put("alarmEnd", p.getLong("alarmEnd", 0L))
        o.put("window", p.getInt("window", 0))
        o.put("stoppedAt", p.getLong("stoppedAt", 0L))
        return o.toString()
    }

    /**
     * Ends the session and returns {start, end, alarmEnd, samples:[[ms, activity(, soundMove, snoreSec)], ...],
     * sound:[[ms, type, durMs, loudDb, clipFile], ...], listened, clipDir}.
     */
    fun endSession(ctx: Context): String {
        val p = prefs(ctx)
        if (!p.getBoolean("active", false)) return "{}"
        val stopped = p.getLong("stoppedAt", 0L)
        val o = JSONObject()
        o.put("start", p.getLong("start", 0L))
        o.put("end", if (stopped > 0L) stopped else System.currentTimeMillis())
        o.put("alarmEnd", p.getLong("alarmEnd", 0L))
        micOn(ctx, if (stopped > 0L) stopped else System.currentTimeMillis())
        val arr = JSONArray()
        val f = file(ctx)
        if (f.exists()) {
            f.forEachLine { line ->
                val parts = line.split(',')
                val t = parts.getOrNull(0)?.toLongOrNull()
                val a = parts.getOrNull(1)?.toDoubleOrNull()
                if (t != null && a != null) {
                    val row = JSONArray().put(t).put(a)
                    if (parts.size >= 4) row.put(parts[2].toDoubleOrNull() ?: 0.0).put(parts[3].toDoubleOrNull() ?: 0.0)
                    arr.put(row)
                }
            }
            f.delete()
        }
        o.put("samples", arr)
        val snd = JSONArray()
        val sf = soundFile(ctx)
        if (sf.exists()) {
            sf.forEachLine { line ->
                val q = line.split(',')
                val t = q.getOrNull(0)?.toLongOrNull()
                if (t != null && q.size >= 5) snd.put(JSONArray().put(t).put(q[1]).put(q[2].toLongOrNull() ?: 0L).put(q[3].toDoubleOrNull() ?: 0.0).put(q[4]))
            }
            sf.delete()
        }
        o.put("sound", snd)
        o.put("listened", p.getBoolean("listening", false))
        o.put("clipDir", p.getLong("start", 0L).toString())
        p.edit().putBoolean("active", false).putLong("stoppedAt", 0L).putBoolean("listening", false).putLong("micOffAt", 0L).apply()
        return o.toString()
    }
}
