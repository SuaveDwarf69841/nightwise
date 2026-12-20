package com.nightwise.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.webkit.JavascriptInterface
import androidx.core.content.ContextCompat

/** Methods the web UI calls as window.Android.* */
class Bridge(private val act: MainActivity) {
    private val ctx: Context = act.applicationContext

    @JavascriptInterface
    fun isNative(): Boolean = true

    @JavascriptInterface
    fun trackingState(): String = Store.state(ctx)

    @JavascriptInterface
    fun startTracking(alarmEnd: Double, windowMin: Int) {
        TrackingService.start(ctx, alarmEnd.toLong(), windowMin)
    }

    @JavascriptInterface
    fun stopTracking(): String {
        TrackingService.stop(ctx)
        return Store.endSession(ctx)
    }

    @JavascriptInterface
    fun setBedtimeReminder(on: Boolean, hour: Int, minute: Int, leadMin: Int) {
        Store.prefs(ctx).edit()
            .putBoolean("remOn", on)
            .putInt("remH", hour)
            .putInt("remM", minute)
            .putInt("remLead", leadMin)
            .apply()
        Bedtime.schedule(ctx)
        AutoTrack.schedule(ctx)
        WatchNudge.schedule(ctx)
    }

    /** A gentle buzz on the watch at the planned lights-out. */
    @JavascriptInterface
    fun setWatchNudge(on: Boolean) {
        Store.prefs(ctx).edit().putBoolean("watchNudge", on).apply()
        WatchNudge.schedule(ctx)
    }

    /** Start tracking by itself when the phone goes on charge after the planned lights-out. */
    @JavascriptInterface
    fun setAutoTrack(on: Boolean) {
        Store.prefs(ctx).edit().putBoolean("autoTrack", on).apply()
        AutoTrack.schedule(ctx)
    }

    /** Per-weekday extras, e.g. {"0":{"x":30,"why":"..."}} keyed by the evening's weekday (0 = Sunday). */
    @JavascriptInterface
    fun setReminderExtras(json: String) {
        Store.prefs(ctx).edit().putString("remExtra", json.take(4000)).apply()
        Bedtime.schedule(ctx)
    }

    /** Bedtime soundscape played natively so it keeps going with the screen off. */
    @JavascriptInterface
    fun playSleepSound(kind: String, volume: Int, minutes: Int) = SleepSounds.start(ctx, kind, volume, minutes)

    /** Volume slider moved while a sound plays. */
    @JavascriptInterface
    fun setSleepSoundVolume(volume: Int) = SleepSounds.setVolume(volume)

    @JavascriptInterface
    fun stopSleepSound() = SleepSounds.stop(ctx)

    /** {"kind": "" when silent, "until": fade-out time in ms or 0}. */
    @JavascriptInterface
    fun sleepSoundState(): String = SleepSounds.stateJson()

    /** "granted", "ask" or "denied" for the microphone (listening is optional). */
    @JavascriptInterface
    fun micState(): String = act.micState()

    @JavascriptInterface
    fun requestMic() = act.requestMic()

    /** Listen while tracking, and whether to keep short clips of snoring, talking, coughs and loud noises. */
    @JavascriptInterface
    fun setListen(on: Boolean, keepClips: Boolean) {
        Store.prefs(ctx).edit().putBoolean("listen", on).putBoolean("keepClips", keepClips).apply()
    }

    /** Snore nudges: a short buzz when snoring keeps up for 2 minutes (only while listening). */
    @JavascriptInterface
    fun setSnoreNudge(on: Boolean) {
        Store.prefs(ctx).edit().putBoolean("snoreNudge", on).apply()
    }

    /** Deletes one clip, or a whole night's clips when [name] is empty. Names are checked so nothing outside clips/ can be touched. */
    @JavascriptInterface
    fun deleteClip(dir: String, name: String) {
        if (!dir.matches(Regex("\\d{1,16}")) || (name.isNotEmpty() && !name.matches(Regex("[0-9]+_[a-z]+\\.wav")))) return
        val d = java.io.File(Store.clipsRoot(ctx), dir)
        if (name.isEmpty()) d.deleteRecursively() else java.io.File(d, name).delete()
    }

    /** Deletes every saved clip. */
    @JavascriptInterface
    fun deleteAllClips() {
        Store.clipsRoot(ctx).listFiles()?.forEach { it.deleteRecursively() }
    }

    /** Date (yyyy-MM-dd) of the latest logged night, so the morning reminder knows whether to ask. */
    @JavascriptInterface
    fun setLoggedDate(d: String) { Store.prefs(ctx).edit().putString("loggedDate", d.take(10)).apply() }

    /** When an alarm last rang (ms), for the morning quick log. */
    @JavascriptInterface
    fun lastRang(): Long = Store.prefs(ctx).getLong("lastRang", 0L)

    @JavascriptInterface
    fun setLightReminder(on: Boolean, hour: Int, minute: Int) {
        Store.prefs(ctx).edit()
            .putBoolean("lightOn", on)
            .putInt("lightH", hour)
            .putInt("lightM", minute)
            .apply()
        LightNudge.schedule(ctx)
    }

    /** Monday summary notification on or off, and its time. */
    @JavascriptInterface
    fun setWeeklyNote(on: Boolean, hour: Int, minute: Int) {
        Store.prefs(ctx).edit()
            .putBoolean("weekOn", on)
            .putInt("weekH", hour.coerceIn(0, 23))
            .putInt("weekM", minute.coerceIn(0, 59))
            .apply()
        WeeklyNudge.schedule(ctx)
    }

    /** Nights logged per week, "yyyy-MM-dd:n,…" keyed by the week's Monday, so the Monday notice only comes when there's a summary. */
    @JavascriptInterface
    fun setWeekNights(counts: String) {
        Store.prefs(ctx).edit().putString("weekNights", counts.take(200)).apply()
    }

    @JavascriptInterface
    fun canExactAlarms(): Boolean = Alarm.canExact(ctx)

    @JavascriptInterface
    fun openExactAlarmSettings() {
        if (Build.VERSION.SDK_INT < 31) return
        act.runOnUiThread {
            try {
                act.startActivity(
                    Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:" + ctx.packageName))
                )
            } catch (_: Exception) { }
        }
    }

    @JavascriptInterface
    fun setAlarms(json: String) = Alarms.saveJson(ctx, json)

    @JavascriptInterface
    fun getAlarms(): String = Alarms.toJson(Alarms.load(ctx))

    @JavascriptInterface
    fun pickSound(current: String) = act.pickSound(current)

    @JavascriptInterface
    fun reliability(): String {
        val nm = ctx.getSystemService(android.app.NotificationManager::class.java)
        val pm = ctx.getSystemService(android.os.PowerManager::class.java)
        return org.json.JSONObject()
            .put("exact", Alarm.canExact(ctx))
            .put("notif", androidx.core.app.NotificationManagerCompat.from(ctx).areNotificationsEnabled())
            .put("fullscreen", if (Build.VERSION.SDK_INT >= 34) nm.canUseFullScreenIntent() else true)
            .put("battery", pm.isIgnoringBatteryOptimizations(ctx.packageName))
            // "Total silence" Do Not Disturb mutes alarms as well; Priority and Alarms-only let them through.
            .put("dnd", nm.currentInterruptionFilter != android.app.NotificationManager.INTERRUPTION_FILTER_NONE)
            .toString()
    }

    @JavascriptInterface
    fun openSetting(kind: String) {
        act.runOnUiThread {
            val pkg = Uri.parse("package:" + ctx.packageName)
            val i = when (kind) {
                "exact" -> if (Build.VERSION.SDK_INT >= 31) Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, pkg) else null
                "notif" -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
                "fullscreen" -> if (Build.VERSION.SDK_INT >= 34) Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, pkg) else null
                "battery" -> Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                "dnd" -> Intent("android.settings.ZEN_MODE_SETTINGS")
                "app" -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg)
                else -> null
            }
            if (i != null) {
                try { act.startActivity(i) } catch (_: Exception) {
                    try { act.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg)) } catch (_: Exception) { }
                }
            }
        }
    }

    /** The journal (nights, check-ins, settings) as JSON, kept in the app's own files instead of the WebView's 5 MB storage. */
    @JavascriptInterface
    fun loadData(): String = synchronized(Store) { Logic.readJournal(Store.journalFile(ctx)) }

    @JavascriptInterface
    fun saveData(json: String): Boolean = synchronized(Store) { Logic.writeJournal(Store.journalFile(ctx), json) }

    /** Daily automatic backup into the app's private storage; keeps the newest 14. */
    @JavascriptInterface
    fun saveBackup(json: String) {
        try {
            val dir = java.io.File(ctx.filesDir, "backups")
            dir.mkdirs()
            val day = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
            java.io.File(dir, "nightwise-$day.json").writeText(json)
            dir.listFiles()?.filter { it.name.startsWith("nightwise-") }?.sortedByDescending { it.name }
                ?.drop(14)?.forEach { it.delete() }
        } catch (_: Exception) { }
    }

    /** Opens Android's save screen for an export file. The result comes back through window.nwSaved. */
    @JavascriptInterface
    fun saveFile(name: String, text: String) = act.saveFile(name.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80), text)

    /**
     * Daily copy of the export in Downloads/Nightwise, which survives uninstalling the app.
     * Keeps the newest 7 of the files this install wrote. Android 10 and later only (no storage permission needed).
     */
    @JavascriptInterface
    fun saveToDownloads(name: String, text: String): Boolean {
        if (android.os.Build.VERSION.SDK_INT < 29) return false
        if (!Regex("^nightwise-backup-\\d{4}-\\d{2}-\\d{2}\\.csv$").matches(name)) return false
        return try {
            val res = ctx.contentResolver
            val coll = android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI
            val dir = android.os.Environment.DIRECTORY_DOWNLOADS + "/Nightwise/"
            val proj = arrayOf(android.provider.MediaStore.MediaColumns._ID, android.provider.MediaStore.MediaColumns.DISPLAY_NAME)
            val sel = android.provider.MediaStore.MediaColumns.RELATIVE_PATH + "=?"
            val mine = ArrayList<Pair<Long, String>>()
            res.query(coll, proj, sel, arrayOf(dir), null)?.use { c ->
                while (c.moveToNext()) mine.add(c.getLong(0) to (c.getString(1) ?: ""))
            }
            val same = mine.firstOrNull { it.second == name }
            val uri = if (same != null) android.content.ContentUris.withAppendedId(coll, same.first) else {
                val v = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "text/csv")
                    put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, dir)
                }
                res.insert(coll, v) ?: return false
            }
            res.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray(Charsets.UTF_8)) } ?: return false
            mine.filter { it.second.startsWith("nightwise-backup-") && it.second != name }
                .sortedByDescending { it.second }.drop(6)
                .forEach { try { res.delete(android.content.ContentUris.withAppendedId(coll, it.first), null, null) } catch (_: Exception) { } }
            true
        } catch (_: Exception) { false }
    }

    @JavascriptInterface
    fun listBackups(): String {
        val arr = org.json.JSONArray()
        val dir = java.io.File(ctx.filesDir, "backups")
        dir.listFiles()?.filter { it.name.startsWith("nightwise-") && it.name.endsWith(".json") }
            ?.sortedByDescending { it.name }
            ?.forEach { arr.put(org.json.JSONObject().put("name", it.name).put("size", it.length())) }
        return arr.toString()
    }

    @JavascriptInterface
    fun readBackup(name: String): String {
        if (!Regex("^nightwise-\\d{4}-\\d{2}-\\d{2}\\.json$").matches(name)) return ""
        val f = java.io.File(java.io.File(ctx.filesDir, "backups"), name)
        return try { if (f.exists()) f.readText() else "" } catch (_: Exception) { "" }
    }

    @JavascriptInterface
    fun hcAvailable(): Boolean = Health.available(ctx)

    @JavascriptInterface
    fun hcImport() = act.healthImport()

    @JavascriptInterface
    fun hcRequest() = act.healthRequest()

    @JavascriptInterface
    fun hcWrite(start: Double, end: Double, id: String) = act.healthWrite(start.toLong(), end.toLong(), id)

    /** Saves a tracked night with its sleep stages ([[startMs, endMs, stage], …], Health Connect stage codes). */
    @JavascriptInterface
    fun hcWriteStages(start: Double, end: Double, id: String, stages: String) = act.healthWrite(start.toLong(), end.toLong(), id, stages)

    /** Update status for copies installed from GitHub (see Updates.kt). */
    @JavascriptInterface
    fun updateInfo(): String = Updates.info(ctx)

    /** "Check now": the result arrives through window.nwUpdate(). */
    @JavascriptInterface
    fun checkUpdate() = Updates.check(ctx, true) { act.runOnUiThread { act.jsUpdate() } }

    @JavascriptInterface
    fun setUpdateChecks(on: Boolean) = Updates.setEnabled(ctx, on)

    @JavascriptInterface
    fun openUpdate() = Updates.openDownload(ctx)

    /** The live picture for the sleep screen: recent loudness, movement and recognised sounds. */
    @JavascriptInterface
    fun liveLevels(): String = Live.json()

    /** Keeps the screen on (and dim) while the sleep screen is showing, like a bedside clock. */
    @JavascriptInterface
    fun keepScreenOn(on: Boolean) = act.keepScreenOn(on)

    /** Opens the privacy policy screen. */
    @JavascriptInterface
    fun openPrivacy() {
        act.runOnUiThread { try { act.startActivity(android.content.Intent(act, PrivacyActivity::class.java)) } catch (_: Exception) { } }
    }

    /** Opens Android's print screen for the current page (print or save as PDF). */
    @JavascriptInterface
    fun printPage(title: String) = act.printPage(title)

    /** Heart rate, HRV, SpO2 and breathing rate for nights ([[id, startMs, endMs], …]); replies through nwVitals. */
    @JavascriptInterface
    fun hcVitals(windows: String) = act.healthVitals(windows)

    /** Asks for heart and breathing data in Health Connect; replies through nwVitalsPerm. */
    @JavascriptInterface
    fun hcAskVitals() = act.healthAskVitals()

    /** Quietly reads the last [days] days if reading is already allowed; replies through nwHealthSync. */
    @JavascriptInterface
    fun hcSync(days: Int) = act.healthSync(days)

    /**
     * Home-screen widget data: lights-out in minutes after midnight, the sleep-debt line, last night's
     * quality score (-1 for none), when that night ended, and how long it was.
     */
    @JavascriptInterface
    fun setWidgetInfo(bedMin: Int, debt: String, score: Int, wokeMs: Double, slept: String) {
        Store.prefs(ctx).edit()
            .putInt("wBed", bedMin).putString("wDebt", debt)
            .putInt("wScore", score).putLong("wWoke", wokeMs.toLong()).putString("wSlept", slept)
            .remove("wTitle").remove("wSub")
            .apply()
        Widgets.updateAll(ctx)
    }

    /** Week widget data as JSON: {d:[[dayLetter, score]…], avg, slept, debt}. */
    @JavascriptInterface
    fun setWidgetWeek(json: String) {
        Store.prefs(ctx).edit().putString("wWeek", json).apply()
        WeekWidget.update(ctx)
    }

    @JavascriptInterface
    fun share(text: String) {
        act.runOnUiThread {
            val send = Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, "Nightwise backup")
                .putExtra(Intent.EXTRA_TEXT, text)
            act.startActivity(Intent.createChooser(send, "Save or send your backup"))
        }
    }
}
