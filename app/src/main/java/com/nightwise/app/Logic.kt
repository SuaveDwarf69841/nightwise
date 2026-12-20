package com.nightwise.app

import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Calendar
import java.util.TimeZone

/*
 * Pure logic with no Android dependencies, so it can be compiled and tested offline
 * (tools/kt-tests/run.sh). The Android classes call into these.
 */

/** One alarm as set in the Alarms tab. days: 0 = Sunday … 6 = Saturday; empty = rings once. */
data class AlarmSpec(
    val id: String,
    val h: Int,
    val m: Int,
    val days: Set<Int>,
    val label: String,
    val on: Boolean,
    val win: Int,
    val snooze: Int,
    val chal: String,
    val gentle: Boolean,
    val vib: Boolean,
    val sound: String = "",
    val skip: Long = 0L,
    val check: Boolean = false,
    /** Most snoozes allowed per ring; 0 = no limit. */
    val snzMax: Int = 0
)

object Logic {
    /**
     * Saves the journal so a crash or power cut mid-write can never leave a broken file:
     * the text goes to a temp file that is synced to disk, the current copy becomes .bak, then the temp file takes its place.
     */
    fun writeJournal(f: File, text: String): Boolean {
        if (!looksWhole(text)) return false
        return try {
            f.parentFile?.mkdirs()
            val tmp = File(f.path + ".tmp")
            FileOutputStream(tmp).use { it.write(text.toByteArray(Charsets.UTF_8)); it.fd.sync() }
            val bak = File(f.path + ".bak")
            if (f.exists()) { bak.delete(); if (!f.renameTo(bak)) f.copyTo(bak, true) }
            tmp.renameTo(f) || run { tmp.copyTo(f, true); tmp.delete(); true }
        } catch (_: Exception) { false }
    }

    /** The saved journal, or the copy before it if the newest is missing or cut short; "" if there is none. */
    fun readJournal(f: File): String {
        for (c in listOf(f, File(f.path + ".bak"))) {
            try { if (c.exists()) { val t = c.readText(); if (looksWhole(t)) return t } } catch (_: Exception) { }
        }
        return ""
    }

    private fun looksWhole(t: String): Boolean { val s = t.trim(); return s.length > 1 && s.startsWith("{") && s.endsWith("}") }

    /** Volume slider (0..100) to loudness. Hearing is logarithmic, so a straight slider puts nearly all the change in
     *  the bottom quarter; squaring it spreads quiet, bedtime-level sounds across most of the slider. */
    fun soundGain(percent: Int): Double { val p = percent.coerceIn(0, 100) / 100.0; return p * p }

    /** How long a gentle alarm takes to reach full volume. */
    const val GENTLE_RAMP_MS = 180_000L

    /** Gentle alarm volume [ms] after it starts ringing: rises evenly in loudness (dB), from a whisper at -45 dB
     *  to full over [rampMs]. A straight amplitude ramp sounds as if it jumps in the first seconds and then barely
     *  changes; an even rise in dB sounds like a steady, slow swell. */
    fun alarmGain(ms: Long, rampMs: Long = GENTLE_RAMP_MS): Float {
        if (ms >= rampMs) return 1f
        val db = -45.0 + 45.0 * (ms.coerceAtLeast(0L).toDouble() / rampMs)
        return Math.pow(10.0, db / 20).toFloat()
    }

    /**
     * Next time [a] rings strictly after [from], in wall-clock time of [tz] (so 7:00 stays 7:00 across daylight
     * saving and after travelling). Null if it's off or no day in the next 9 matches.
     */
    fun occurrence(a: AlarmSpec, from: Long, tz: TimeZone = TimeZone.getDefault()): Long? {
        if (!a.on) return null
        val c = Calendar.getInstance(tz)
        c.timeInMillis = from
        c.set(Calendar.SECOND, 0)
        c.set(Calendar.MILLISECOND, 0)
        c.set(Calendar.HOUR_OF_DAY, a.h)
        c.set(Calendar.MINUTE, a.m)
        var i = 0
        while (i < 9 && (c.timeInMillis <= from ||
                (a.days.isNotEmpty() && (c.get(Calendar.DAY_OF_WEEK) - 1) !in a.days))
        ) {
            c.add(Calendar.DAY_OF_YEAR, 1)
            c.set(Calendar.HOUR_OF_DAY, a.h)
            c.set(Calendar.MINUTE, a.m)
            i++
        }
        return if (i < 9) c.timeInMillis else null
    }

    /**
     * Smart alarm: inside the wake window, ring once the last few minutes show light sleep — movement well above
     * the night's usual level, felt (accelerometer) or heard (rustling, when listening). Needs 30 minutes of history.
     */
    fun lightSleep(night: List<Double>, recent: List<Double>, soundNight: List<Double>, soundRecent: List<Double>): Boolean {
        if (night.size < 30 || recent.isEmpty()) return false
        val median = night.sorted()[night.size / 2]
        val felt = recent.average() > median * 3.0 + 0.5
        val heard = soundNight.size >= 30 && soundRecent.isNotEmpty() &&
            soundRecent.average() > soundNight.sorted()[soundNight.size / 2] * 3.0 + 1.0
        return felt || heard
    }

    /**
     * True when another app's sleep session (usually the watch, synced through Samsung Health) covers at least
     * half of a night Nightwise saved, so Nightwise's copy would show as a second night. A short nap inside the
     * night doesn't count.
     */
    fun coveredByOther(ownStart: Long, ownEnd: Long, otherStart: Long, otherEnd: Long): Boolean {
        val len = ownEnd - ownStart
        if (len <= 0 || otherEnd <= otherStart) return false
        val overlap = minOf(ownEnd, otherEnd) - maxOf(ownStart, otherStart)
        return overlap * 2 >= len
    }

    /**
     * When a tracking session left running is long over: 30 min after its alarm, or 12 h after it started.
     * Returns the time to record as its end, or null if it isn't stale yet (3 h of grace after the cutoff).
     */
    fun staleEnd(start: Long, alarmEnd: Long, now: Long): Long? {
        val cutoff = if (alarmEnd > start) alarmEnd + 30 * 60_000L else start + 12 * 3_600_000L
        return if (now < cutoff + 3 * 3_600_000L) null else minOf(now, cutoff)
    }

    /**
     * Smart snooze (like Sleep Cycle's intelligent snooze): each snooze is half the time left before a deadline,
     * so you're up by then. The deadline is the alarm's set time when it rang at least 5 min early (smart wake
     * window), otherwise 30 min after it first rang (15, 8, 4, 2, 1 min). Returns 0 when no snooze is left.
     */
    fun smartSnoozeMin(firstRing: Long, setTime: Long, now: Long): Int {
        val deadline = if (setTime - firstRing >= 5 * 60_000L) setTime else firstRing + 30 * 60_000L
        val left = deadline - now
        if (left < 30_000L) return 0
        return ((left / 2 + 59_999L) / 60_000L).toInt().coerceIn(1, 15)
    }

    /**
     * Snore nudge: buzz once snoring has filled at least 10 s of each of the last 2 minutes, at most every 10 min,
     * and not in the first 20 min after tracking starts (while falling asleep).
     */
    fun shouldNudge(snoreSecs: List<Double>, start: Long, lastNudge: Long, now: Long): Boolean {
        if (now - start < 20 * 60_000L || now - lastNudge < 10 * 60_000L || snoreSecs.size < 2) return false
        return snoreSecs.takeLast(2).all { it >= 10.0 }
    }

    /** Next Monday at [h]:[m] (wall-clock time in [tz]) at least a minute after [now], for the weekly summary notice. */
    fun nextMonday(now: Long, h: Int, m: Int, tz: TimeZone = TimeZone.getDefault()): Long {
        val c = Calendar.getInstance(tz)
        c.timeInMillis = now
        c.set(Calendar.HOUR_OF_DAY, h)
        c.set(Calendar.MINUTE, m)
        c.set(Calendar.SECOND, 0)
        c.set(Calendar.MILLISECOND, 0)
        while (c.get(Calendar.DAY_OF_WEEK) != Calendar.MONDAY || c.timeInMillis <= now + 60_000L) {
            c.add(Calendar.DAY_OF_YEAR, 1)
            c.set(Calendar.HOUR_OF_DAY, h)
            c.set(Calendar.MINUTE, m)
        }
        return c.timeInMillis
    }

    /** True when the latest logged night ([date], yyyy-MM-dd) was within [days] days of [now]. */
    fun recentlyLogged(date: String, now: Long, days: Int, tz: TimeZone = TimeZone.getDefault()): Boolean {
        val p = Regex("(\\d{4})-(\\d{2})-(\\d{2})").matchEntire(date.trim()) ?: return false
        val c = Calendar.getInstance(tz)
        c.clear()
        c.set(p.groupValues[1].toInt(), p.groupValues[2].toInt() - 1, p.groupValues[3].toInt())
        val age = (now - c.timeInMillis) / 86_400_000.0
        return age >= -1 && age < days + 1
    }

    /** Weekday (0 = Sunday) of the evening a bedtime belongs to; a 00:30 bedtime belongs to the evening before. */
    fun eveningDow(t: Long, tz: TimeZone = TimeZone.getDefault()): Int {
        val c = Calendar.getInstance(tz)
        c.timeInMillis = t - 12 * 3_600_000L
        return c.get(Calendar.DAY_OF_WEEK) - 1
    }

    /** How long after the planned lights-out plugging in the phone still starts tracking by itself. */
    const val AUTO_WINDOW_MS = 4 * 3_600_000L

    /** How often to look for the charger inside that window. */
    const val AUTO_STEP_MS = 5 * 60_000L

    /** The latest lights-out at [h]:[m] (wall-clock time in [tz]) at or before [now]. */
    fun bedAtOrBefore(now: Long, h: Int, m: Int, tz: TimeZone = TimeZone.getDefault()): Long {
        val c = Calendar.getInstance(tz)
        c.timeInMillis = now
        c.set(Calendar.HOUR_OF_DAY, h)
        c.set(Calendar.MINUTE, m)
        c.set(Calendar.SECOND, 0)
        c.set(Calendar.MILLISECOND, 0)
        if (c.timeInMillis > now) {
            c.add(Calendar.DAY_OF_YEAR, -1)
            c.set(Calendar.HOUR_OF_DAY, h)
            c.set(Calendar.MINUTE, m)
        }
        return c.timeInMillis
    }

    /** The first lights-out at [h]:[m] (wall-clock time in [tz]) after [now]: when the watch's bedtime buzz goes off. */
    fun nextBedAfter(now: Long, h: Int, m: Int, tz: TimeZone = TimeZone.getDefault()): Long {
        val c = Calendar.getInstance(tz)
        c.timeInMillis = bedAtOrBefore(now, h, m, tz)
        c.add(Calendar.DAY_OF_YEAR, 1)
        c.set(Calendar.HOUR_OF_DAY, h)
        c.set(Calendar.MINUTE, m)
        return c.timeInMillis
    }

    /**
     * True when [handledBed] (the lights-out a night was started or skipped for) is the same night as [bed]. The plan
     * moves lights-out by a few minutes as it adapts, so this compares nights, not exact times.
     */
    fun sameNight(handledBed: Long, bed: Long): Boolean = handledBed > 0L && kotlin.math.abs(handledBed - bed) < 12 * 3_600_000L

    /**
     * Whether Monday's "your week in sleep" notice has a summary to point at. [counts] is what the app last sent:
     * "yyyy-MM-dd:n,…", nights logged in the week starting that Monday (0 once that week's summary was dismissed).
     * The summary needs 3 nights; a night still being tracked ([pending]) is saved when the app opens, so it counts.
     * Null when the app hasn't sent anything yet, or nothing for the week that just ended.
     */
    fun weekReady(counts: String, now: Long, pending: Boolean, tz: TimeZone = TimeZone.getDefault()): Boolean? {
        if (counts.isBlank()) return null
        val c = Calendar.getInstance(tz)
        c.timeInMillis = now
        c.set(Calendar.HOUR_OF_DAY, 12)
        while (c.get(Calendar.DAY_OF_WEEK) != Calendar.MONDAY) c.add(Calendar.DAY_OF_YEAR, -1)
        c.add(Calendar.DAY_OF_YEAR, -7)
        val key = String.format(java.util.Locale.US, "%04d-%02d-%02d", c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH))
        val n = counts.split(',').map { it.trim().split(':') }.firstOrNull { it.size == 2 && it[0] == key }?.get(1)?.toIntOrNull() ?: return null
        return n >= 3 || (n == 2 && pending)
    }

    /** How late the bedtime buzz may still go off (e.g. after the phone was off at lights-out). */
    const val NUDGE_LATE_MS = 20 * 60_000L

    /**
     * Start tracking on charge: when to look next. Inside the window after tonight's lights-out (and if tonight
     * isn't [handledBed] already) every [AUTO_STEP_MS]; otherwise at the next lights-out.
     */
    fun autoCheckAt(now: Long, h: Int, m: Int, handledBed: Long, tz: TimeZone = TimeZone.getDefault()): Long {
        val bed = bedAtOrBefore(now, h, m, tz)
        if (now < bed + AUTO_WINDOW_MS && !sameNight(handledBed, bed)) return minOf(now + AUTO_STEP_MS, bed + AUTO_WINDOW_MS)
        val c = Calendar.getInstance(tz)
        c.timeInMillis = bed
        c.add(Calendar.DAY_OF_YEAR, 1)
        c.set(Calendar.HOUR_OF_DAY, h)
        c.set(Calendar.MINUTE, m)
        return c.timeInMillis
    }

    /**
     * Watch heart-rate samples (time ms, bpm) averaged into [stepMs] bins from [start] to [end], rounded to whole bpm,
     * 0 where a bin has no samples. Samples outside the night or outside 25..230 bpm are ignored. At most 400 bins.
     */
    fun binMeans(samples: List<Pair<Long, Double>>, start: Long, end: Long, stepMs: Long = 300_000L): IntArray {
        if (end <= start || stepMs <= 0) return IntArray(0)
        val n = ((end - start + stepMs - 1) / stepMs).coerceAtMost(400L).toInt()
        val sum = DoubleArray(n); val cnt = IntArray(n)
        for ((t, v) in samples) {
            if (t < start || t >= end || v.isNaN() || v < 25.0 || v > 230.0) continue
            val i = ((t - start) / stepMs).toInt()
            if (i >= n) continue
            sum[i] += v; cnt[i]++
        }
        return IntArray(n) { if (cnt[it] > 0) Math.round(sum[it] / cnt[it]).toInt() else 0 }
    }

    /** A mono 16-bit PCM WAV file. */
    fun wav(pcm: ShortArray, rate: Int): ByteArray {
        val data = pcm.size * 2
        val b = ByteBuffer.allocate(44 + data).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()); b.putInt(36 + data); b.put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()); b.putInt(16); b.putShort(1); b.putShort(1); b.putInt(rate); b.putInt(rate * 2); b.putShort(2); b.putShort(16)
        b.put("data".toByteArray()); b.putInt(data)
        for (v in pcm) b.putShort(v)
        return b.array()
    }

    /** True for pure digital silence: Android feeds zeros when it withholds the microphone (privacy switch, another app). */
    fun silenced(buf: ShortArray): Boolean {
        for (v in buf) if (v.toInt() != 0) return false
        return true
    }
}
