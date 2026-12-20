// Offline tests for Logic.kt (pure Kotlin). Run: sh tools/kt-tests/run.sh
import com.nightwise.app.AlarmSpec
import com.nightwise.app.Logic
import java.util.Calendar
import java.util.TimeZone

var failed = 0
fun check(name: String, ok: Boolean, detail: String = "") { println((if (ok) "ok   " else "FAIL ") + name + (if (detail.isNotEmpty()) "  ($detail)" else "")); if (!ok) failed++ }
fun at(tz: String, y: Int, mo: Int, d: Int, h: Int, mi: Int): Long { val c = Calendar.getInstance(TimeZone.getTimeZone(tz)); c.clear(); c.set(y, mo - 1, d, h, mi); return c.timeInMillis }
fun local(tz: String, t: Long): String { val c = Calendar.getInstance(TimeZone.getTimeZone(tz)); c.timeInMillis = t
    return String.format("%04d-%02d-%02d %02d:%02d", c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH), c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE)) }
fun alarm(h: Int, m: Int, days: Set<Int> = emptySet(), on: Boolean = true) = AlarmSpec("a", h, m, days, "", on, 0, 9, "none", true, true)

fun main() {
    val per = "Australia/Perth"; val syd = "Australia/Sydney"; val lon = "Europe/London"
    // Weekday alarm on a Friday morning after it rang → Monday 07:00
    val wk = alarm(7, 0, setOf(1, 2, 3, 4, 5))
    var t = Logic.occurrence(wk, at(per, 2026, 12, 4, 8, 0), TimeZone.getTimeZone(per))
    check("weekday alarm skips the weekend", t != null && local(per, t) == "2026-12-07 07:00", local(per, t ?: 0))
    // Same alarm before it rings today → today
    t = Logic.occurrence(wk, at(per, 2026, 12, 4, 6, 30), TimeZone.getTimeZone(per))
    check("rings later today if not yet passed", t != null && local(per, t) == "2026-12-04 07:00", local(per, t ?: 0))
    // Daylight saving starts in Sydney on Sun 4 Oct 2026 (02:00 → 03:00): 07:00 stays 07:00 local
    val daily = alarm(7, 0, (0..6).toSet())
    t = Logic.occurrence(daily, at(syd, 2026, 10, 3, 8, 0), TimeZone.getTimeZone(syd))
    check("07:00 stays 07:00 across a DST change", t != null && local(syd, t) == "2026-10-04 07:00" && (t - at(syd, 2026, 10, 3, 7, 0)) == 23 * 3_600_000L, local(syd, t ?: 0))
    // After flying to London the same alarm is 07:00 London time
    t = Logic.occurrence(daily, at(lon, 2026, 12, 4, 9, 0), TimeZone.getTimeZone(lon))
    check("follows the new time zone", t != null && local(lon, t) == "2026-12-05 07:00", local(lon, t ?: 0))
    // One-off alarm after it has passed → tomorrow; switched off → null
    t = Logic.occurrence(alarm(6, 15), at(per, 2026, 12, 2, 7, 0), TimeZone.getTimeZone(per))
    check("one-off alarm moves to tomorrow", t != null && local(per, t) == "2026-12-03 06:15", local(per, t ?: 0))
    check("alarm that's off never rings", Logic.occurrence(alarm(6, 15, on = false), 0L) == null)
    check("alarm with no valid day returns null", Logic.occurrence(alarm(6, 15, setOf(9)), at(per, 2026, 12, 2, 7, 0), TimeZone.getTimeZone(per)) == null)

    // Smart alarm
    val calm = List(40) { 1.0 }
    check("light sleep when movement jumps", Logic.lightSleep(calm, listOf(5.0, 5.0, 5.0), emptyList(), emptyList()))
    check("not light sleep when still", !Logic.lightSleep(calm, listOf(1.0, 1.2, 0.9), emptyList(), emptyList()))
    check("needs 30 minutes of history", !Logic.lightSleep(List(20) { 1.0 }, listOf(9.0, 9.0, 9.0), emptyList(), emptyList()))
    check("phone on the table: heard movement counts", Logic.lightSleep(List(40) { 0.02 }, listOf(0.02, 0.02, 0.02), List(40) { 0.5 }, listOf(4.0, 4.0, 4.0)))
    check("phone on the table: quiet stays asleep", !Logic.lightSleep(List(40) { 0.02 }, listOf(0.02, 0.02, 0.02), List(40) { 0.5 }, listOf(0.6, 0.4, 0.5)))

    // Stale tracking sessions
    val h = 3_600_000L
    check("session not stale an hour after the alarm", Logic.staleEnd(0, 8 * h, 9 * h) == null)
    check("stale session ends 30 min after its alarm", Logic.staleEnd(0, 8 * h, 12 * h) == 8 * h + 30 * 60_000L)
    check("no alarm: ends 12 h after starting", Logic.staleEnd(0, 0, 16 * h) == 12 * h)

    // Bedtime weekday: 00:30 on Saturday belongs to Friday evening
    check("00:30 Saturday is Friday's bedtime", Logic.eveningDow(at(per, 2026, 12, 5, 0, 30), TimeZone.getTimeZone(per)) == 5)
    check("22:30 Sunday is Sunday's bedtime", Logic.eveningDow(at(per, 2026, 12, 6, 22, 30), TimeZone.getTimeZone(per)) == 0)

    // Smart snooze: halves the time left; ends at the set time after an early (smart window) ring
    val m = 60_000L
    check("smart snooze from a normal ring: 15 min", Logic.smartSnoozeMin(0, 0, 0) == 15)
    check("smart snooze sequence 15, 8, 4, 2, 1, none", listOf(0L, 15 * m, 23 * m, 27 * m, 29 * m, 30 * m).map { Logic.smartSnoozeMin(0, 0, it) } == listOf(15, 8, 4, 2, 1, 0),
        listOf(0L, 15 * m, 23 * m, 27 * m, 29 * m, 30 * m).map { Logic.smartSnoozeMin(0, 0, it) }.toString())
    check("rang 20 min early: snoozes until the set time", Logic.smartSnoozeMin(0, 20 * m, 0) == 10 && Logic.smartSnoozeMin(0, 20 * m, 19 * m) == 1 && Logic.smartSnoozeMin(0, 20 * m, 20 * m) == 0)
    check("rang 2 min early counts as on time", Logic.smartSnoozeMin(0, 2 * m, 0) == 15)

    // Snore nudge
    check("nudge after 2 snoring minutes", Logic.shouldNudge(listOf(0.0, 12.0, 20.0), 0, 0, 30 * m))
    check("no nudge for one snoring minute", !Logic.shouldNudge(listOf(0.0, 3.0, 20.0), 0, 0, 30 * m))
    check("no nudge while falling asleep", !Logic.shouldNudge(listOf(20.0, 20.0), 0, 0, 15 * m))
    check("no nudge within 10 min of the last", !Logic.shouldNudge(listOf(20.0, 20.0), 0, 25 * m, 30 * m))

    // WAV header
    val w = Logic.wav(ShortArray(8000) { (it % 100).toShort() }, 8000)
    val le = { o: Int -> (w[o].toInt() and 255) or ((w[o + 1].toInt() and 255) shl 8) or ((w[o + 2].toInt() and 255) shl 16) or ((w[o + 3].toInt() and 255) shl 24) }
    check("WAV header and size", String(w, 0, 4) == "RIFF" && String(w, 8, 4) == "WAVE" && w.size == 44 + 16000 && le(24) == 8000 && le(40) == 16000 && le(4) == 36 + 16000)

    // Sleep sounds volume follows hearing; gentle alarm swells evenly in dB over 3 minutes.
    check("volume 0 is silent, 100 is full, 50 is a quarter", Logic.soundGain(0) == 0.0 && Logic.soundGain(100) == 1.0 && Math.abs(Logic.soundGain(50) - 0.25) < 1e-9)
    check("volume out of range is clamped", Logic.soundGain(-5) == 0.0 && Logic.soundGain(140) == 1.0)
    val g0 = Logic.alarmGain(0); val g1 = Logic.alarmGain(60_000); val g2 = Logic.alarmGain(120_000); val g3 = Logic.alarmGain(180_000)
    val db = { g: Float -> 20 * Math.log10(g.toDouble()) }
    check("gentle alarm starts at a whisper (-45 dB)", Math.abs(db(g0) + 45) < 0.1, "%.1f dB".format(db(g0)))
    check("gentle alarm rises 15 dB a minute", Math.abs(db(g1) - db(g0) - 15) < 0.1 && Math.abs(db(g2) - db(g1) - 15) < 0.1)
    check("gentle alarm is full at 3 minutes and after", g3 == 1f && Logic.alarmGain(600_000) == 1f)
    var prev = 0f; var mono = true; var maxStep = 0.0
    for (ms in 0L..180_000L step 500L) { val g = Logic.alarmGain(ms); if (g < prev) mono = false; if (prev > 0) maxStep = maxOf(maxStep, db(g) - db(prev)); prev = g }
    check("gentle alarm never jumps (≤0.2 dB per half-second step)", mono && maxStep <= 0.2, "%.3f dB".format(maxStep))

    // A watch night synced later replaces Nightwise's copy in Health Connect; a nap or the evening before doesn't.
    val hr = 3_600_000L
    check("watch night covering ours counts as a duplicate", Logic.coveredByOther(0, 8 * hr, hr / 2, 8 * hr + hr / 4))
    check("watch night covering half of ours counts", Logic.coveredByOther(0, 8 * hr, 4 * hr, 12 * hr))
    check("a 1 h nap inside our night doesn't count", !Logic.coveredByOther(0, 8 * hr, 2 * hr, 3 * hr))
    check("a separate night doesn't count", !Logic.coveredByOther(0, 8 * hr, 20 * hr, 28 * hr))
    check("empty sessions never count", !Logic.coveredByOther(0, 0, 0, 8 * hr) && !Logic.coveredByOther(0, 8 * hr, 5 * hr, 5 * hr))
    // Journal file: atomic save, falls back to the previous copy, refuses broken text
    val dir = java.nio.file.Files.createTempDirectory("nwj").toFile(); val jf = java.io.File(dir, "journal.json")
    check("no journal yet reads as empty", Logic.readJournal(jf) == "")
    val big = "{\"nights\":[" + (1..20000).joinToString(",") { "{\"id\":\"n$it\",\"note\":\"ünïcode ☾\"}" } + "]}"
    check("large journal saves and reads back exactly", Logic.writeJournal(jf, big) && Logic.readJournal(jf) == big, "${big.length} chars")
    check("second save keeps the first as .bak", Logic.writeJournal(jf, "{\"v\":2}") && Logic.readJournal(jf) == "{\"v\":2}" && java.io.File(dir, "journal.json.bak").readText() == big)
    check("empty or cut-short text is refused", !Logic.writeJournal(jf, "") && !Logic.writeJournal(jf, "{\"nights\":[") && Logic.readJournal(jf) == "{\"v\":2}")
    jf.writeText("{\"nights\":[{\"id\""); check("a damaged journal falls back to .bak", Logic.readJournal(jf) == big)
    jf.delete(); check("a missing journal falls back to .bak", Logic.readJournal(jf) == big)
    check("no temp file left behind", !java.io.File(dir, "journal.json.tmp").exists())
    dir.deleteRecursively()
    // Microphone withheld
    check("all-zero frame is a silenced mic", Logic.silenced(ShortArray(400)))
    check("a quiet but real frame is not", !Logic.silenced(ShortArray(400) { if (it == 399) 1 else 0 }))
    // Start tracking on charge after lights-out (22:00 here)
    val pt = TimeZone.getTimeZone(per)
    var b = Logic.bedAtOrBefore(at(per, 2026, 12, 4, 23, 10), 22, 0, pt)
    check("lights-out tonight when it's past", local(per, b) == "2026-12-04 22:00", local(per, b))
    b = Logic.bedAtOrBefore(at(per, 2026, 12, 5, 0, 40), 22, 0, pt)
    check("after midnight it's still last night's lights-out", local(per, b) == "2026-12-04 22:00", local(per, b))
    b = Logic.bedAtOrBefore(at(per, 2026, 12, 4, 22, 0), 22, 0, pt)
    check("exactly at lights-out counts", local(per, b) == "2026-12-04 22:00", local(per, b))
    var c = Logic.autoCheckAt(at(per, 2026, 12, 4, 15, 0), 22, 0, 0L, pt)
    check("in the afternoon, look at lights-out", local(per, c) == "2026-12-04 22:00", local(per, c))
    c = Logic.autoCheckAt(at(per, 2026, 12, 4, 22, 0), 22, 0, 0L, pt)
    check("inside the window, look every 5 min", local(per, c) == "2026-12-04 22:05", local(per, c))
    c = Logic.autoCheckAt(at(per, 2026, 12, 5, 1, 58), 22, 0, 0L, pt)
    check("never past the end of the window", local(per, c) == "2026-12-05 02:00", local(per, c))
    c = Logic.autoCheckAt(at(per, 2026, 12, 5, 2, 0), 22, 0, 0L, pt)
    check("after the window, wait for tomorrow's lights-out", local(per, c) == "2026-12-05 22:00", local(per, c))
    c = Logic.autoCheckAt(at(per, 2026, 12, 4, 22, 30), 22, 0, at(per, 2026, 12, 4, 22, 0), pt)
    check("once tonight is handled, wait for tomorrow", local(per, c) == "2026-12-05 22:00", local(per, c))
    c = Logic.autoCheckAt(at(syd, 2026, 10, 3, 23, 0), 22, 30, at(syd, 2026, 10, 3, 22, 30), TimeZone.getTimeZone(syd))
    check("lights-out stays put across a DST change", local(syd, c) == "2026-10-04 22:30", local(syd, c))
    // Bedtime buzz on the watch: the next lights-out
    var nb = Logic.nextBedAfter(at(per, 2026, 12, 4, 15, 0), 22, 0, pt)
    check("bedtime buzz: tonight's lights-out", local(per, nb) == "2026-12-04 22:00", local(per, nb))
    nb = Logic.nextBedAfter(at(per, 2026, 12, 4, 22, 0), 22, 0, pt)
    check("bedtime buzz: once it's gone off, tomorrow's", local(per, nb) == "2026-12-05 22:00", local(per, nb))
    nb = Logic.nextBedAfter(at(per, 2026, 12, 4, 23, 0), 0, 30, pt)
    check("bedtime buzz: a lights-out after midnight", local(per, nb) == "2026-12-05 00:30", local(per, nb))
    nb = Logic.nextBedAfter(at(syd, 2026, 10, 3, 23, 0), 22, 30, TimeZone.getTimeZone(syd))
    check("bedtime buzz: stays put across a DST change", local(syd, nb) == "2026-10-04 22:30", local(syd, nb))
    // Watch heart rate averaged into 5-minute bins for the sleep curve
    val h0 = 1_000_000_000_000L; val m5 = 300_000L
    val hb = Logic.binMeans(listOf(h0 to 50.0, h0 + 60_000 to 54.0, h0 + m5 * 2 + 1 to 61.0, h0 + m5 * 2 + 2 to 300.0, h0 - 1 to 70.0, h0 + m5 * 3 to 80.0), h0, h0 + m5 * 3)
    check("heart rate bins: averages, gaps are 0, junk and outside samples ignored", hb.toList() == listOf(52, 0, 61), hb.toList().toString())
    check("heart rate bins: a partial last bin counts, empty night gives none", Logic.binMeans(emptyList(), h0, h0 + m5 + 1).size == 2 && Logic.binMeans(emptyList(), h0, h0).isEmpty())

    // Weekly summary notice: next Monday at 06:30, and only for people still logging
    var wm = Logic.nextMonday(at(per, 2026, 12, 20, 12, 0), 6, 30, pt)
    check("weekly notice: Sunday points at Monday morning", local(per, wm) == "2026-12-21 06:30", local(per, wm))
    wm = Logic.nextMonday(at(per, 2026, 12, 21, 6, 0), 6, 30, pt)
    check("weekly notice: early Monday is still today", local(per, wm) == "2026-12-21 06:30", local(per, wm))
    wm = Logic.nextMonday(at(per, 2026, 12, 21, 6, 30), 6, 30, pt)
    check("weekly notice: once it fires, next week", local(per, wm) == "2026-12-28 06:30", local(per, wm))
    wm = Logic.nextMonday(at(syd, 2026, 10, 1, 12, 0), 7, 0, TimeZone.getTimeZone(syd))
    check("weekly notice: keeps its time across a DST change", local(syd, wm) == "2026-10-05 07:00", local(syd, wm))
    val nowW = at(per, 2026, 12, 21, 6, 30)
    check("weekly notice: logged yesterday counts", Logic.recentlyLogged("2026-12-20", nowW, 3, pt))
    check("weekly notice: a week ago doesn't", !Logic.recentlyLogged("2026-12-14", nowW, 3, pt))
    check("weekly notice: nothing logged doesn't", !Logic.recentlyLogged("", nowW, 3, pt))


    // 1.4.1 stability pass
    // Start on charge: the plan nudging lights-out by a few minutes mustn't make tonight look new again.
    c = Logic.autoCheckAt(at(per, 2026, 12, 4, 23, 0), 22, 15, at(per, 2026, 12, 4, 22, 0), pt)
    check("start on charge: lights-out moved 15 min, tonight still handled", c == at(per, 2026, 12, 5, 22, 15), local(per, c))
    c = Logic.autoCheckAt(at(per, 2026, 12, 5, 22, 20), 22, 15, at(per, 2026, 12, 4, 22, 0), pt)
    check("start on charge: last night's handling doesn't block tonight", c == at(per, 2026, 12, 5, 22, 25), local(per, c))
    check("same night: 15 min apart", Logic.sameNight(at(per, 2026, 12, 4, 22, 0), at(per, 2026, 12, 4, 22, 15)))
    check("same night: a day apart isn't", !Logic.sameNight(at(per, 2026, 12, 4, 22, 0), at(per, 2026, 12, 5, 22, 0)))
    check("same night: never handled isn't", !Logic.sameNight(0L, at(per, 2026, 12, 4, 22, 0)))
    // Monday notice only when Tonight has a summary: week of Mon 14 Dec, checked Mon 21 Dec 06:30.
    val mon = at(per, 2026, 12, 21, 6, 30)
    check("week ready: 5 nights", Logic.weekReady("2026-12-14:5,2026-12-21:0", mon, false, pt) == true)
    check("week ready: 2 nights isn't", Logic.weekReady("2026-12-14:2,2026-12-21:0", mon, false, pt) == false)
    check("week ready: 2 nights plus Sunday's still tracking", Logic.weekReady("2026-12-14:2,2026-12-21:0", mon, true, pt) == true)
    check("week ready: dismissed (0) isn't", Logic.weekReady("2026-12-14:0,2026-12-21:0", mon, true, pt) == false)
    check("week ready: late on Tuesday looks at the same week", Logic.weekReady("2026-12-14:4", at(per, 2026, 12, 22, 9, 0), false, pt) == true)
    check("week ready: counts from an older week are unknown", Logic.weekReady("2026-12-07:6,2026-12-14:1", at(per, 2026, 12, 28, 6, 30), false, pt) == null)
    check("week ready: nothing sent yet is unknown", Logic.weekReady("", mon, false, pt) == null)

    println(if (failed == 0) "KOTLIN TESTS OK" else "KOTLIN TESTS FAIL ($failed)")
    if (failed > 0) System.exit(1)
}
