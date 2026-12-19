package com.nightwise.app

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Lets a copy installed from GitHub know when a newer version has been built.
 *
 * Every build of a new version on GitHub publishes a release with `nightwise.apk` and a tiny `update.json`
 * ({"versionCode":60,"versionName":"1.2.1","notes":"…"}). At most twice a day this fetches that file; nothing
 * about the user is sent. If it names a higher versionCode, the app shows an "Update available" card and one
 * notification per version, both opening the APK download. Android installs it over the old copy, keeping all
 * data, because every release is signed with the same key.
 *
 * Copies installed from Google Play never check: Play delivers their updates, and its policies don't allow an app
 * to update itself another way.
 */
object Updates {
    const val REPO = "SuaveDwarf69841/nightwise"
    private const val INFO_URL = "https://github.com/$REPO/releases/latest/download/update.json"
    const val APK_URL = "https://github.com/$REPO/releases/latest/download/nightwise.apk"
    const val PAGE_URL = "https://github.com/$REPO/releases/latest"
    private const val NOTIF_ID = 11
    private const val EVERY_MS = 12 * 3_600_000L

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("updates", Context.MODE_PRIVATE)

    fun installedCode(ctx: Context): Long = try {
        val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else @Suppress("DEPRECATION") pi.versionCode.toLong()
    } catch (_: Exception) { 0L }

    fun installedName(ctx: Context): String = try {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: ""
    } catch (_: Exception) { "" }

    fun fromPlay(ctx: Context): Boolean = try {
        val inst = if (Build.VERSION.SDK_INT >= 30) ctx.packageManager.getInstallSourceInfo(ctx.packageName).installingPackageName
        else @Suppress("DEPRECATION") ctx.packageManager.getInstallerPackageName(ctx.packageName)
        inst == "com.android.vending"
    } catch (_: Exception) { false }

    fun enabled(ctx: Context) = !fromPlay(ctx) && prefs(ctx).getBoolean("on", true)
    fun setEnabled(ctx: Context, on: Boolean) { prefs(ctx).edit().putBoolean("on", on).apply() }

    /** What the interface shows: {"can":true,"on":true,"current":"1.2.0","latest":"1.2.1","notes":"…","available":true,"checked":ms} */
    fun info(ctx: Context): String {
        val p = prefs(ctx)
        val latestCode = p.getLong("latestCode", 0L)
        return JSONObject()
            .put("can", !fromPlay(ctx))
            .put("on", enabled(ctx))
            .put("current", installedName(ctx))
            .put("latest", p.getString("latestName", "") ?: "")
            .put("notes", p.getString("notes", "") ?: "")
            .put("available", enabled(ctx) && latestCode > installedCode(ctx))
            .put("checked", p.getLong("checked", 0L))
            .put("error", p.getString("error", "") ?: "")
            .toString()
    }

    /** Checks in the background if it's been a while (or now, when [force]); [done] runs on that thread afterwards. */
    fun check(ctx: Context, force: Boolean, done: (() -> Unit)? = null) {
        if (!enabled(ctx) && !force) return
        if (fromPlay(ctx)) return
        val p = prefs(ctx)
        if (!force && System.currentTimeMillis() - p.getLong("checked", 0L) < EVERY_MS) return
        val app = ctx.applicationContext
        Thread {
            try {
                val o = JSONObject(fetch(INFO_URL))
                val code = o.optLong("versionCode", 0L)
                val name = o.optString("versionName", "")
                p.edit().putLong("latestCode", code).putString("latestName", name)
                    .putString("notes", o.optString("notes", "").take(600))
                    .putLong("checked", System.currentTimeMillis()).putString("error", "").apply()
                if (code > installedCode(app) && p.getLong("notified", 0L) < code) {
                    notifyUpdate(app, name)
                    p.edit().putLong("notified", code).apply()
                }
            } catch (e: Exception) {
                p.edit().putLong("checked", System.currentTimeMillis()).putString("error", "Couldn't reach GitHub").apply()
            }
            done?.invoke()
        }.apply { isDaemon = true; name = "nightwise-update-check" }.start()
    }

    private fun fetch(url: String, hops: Int = 0): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000; c.readTimeout = 10_000
        c.instanceFollowRedirects = false
        c.setRequestProperty("Accept", "application/json, application/octet-stream")
        c.setRequestProperty("User-Agent", "Nightwise-Android")
        try {
            val code = c.responseCode
            if (code in 300..399 && hops < 5) {
                val loc = c.getHeaderField("Location") ?: throw IllegalStateException("redirect")
                if (!loc.startsWith("https://")) throw IllegalStateException("insecure redirect")
                return fetch(loc, hops + 1)
            }
            if (code != 200) throw IllegalStateException("HTTP $code")
            return c.inputStream.bufferedReader().use { it.readText().take(20_000) }
        } finally { c.disconnect() }
    }

    fun openDownload(ctx: Context) {
        try {
            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(APK_URL)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) { }
        try { ctx.getSystemService(NotificationManager::class.java).cancel(NOTIF_ID) } catch (_: Exception) { }
    }

    private fun notifyUpdate(ctx: Context, name: String) {
        val pi = PendingIntent.getActivity(ctx, 80, Intent(Intent.ACTION_VIEW, Uri.parse(APK_URL)),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(ctx, App.CH_UPDATE)
            .setSmallIcon(R.drawable.ic_moon)
            .setContentTitle("Nightwise $name is available")
            .setContentText("Tap to download it. It installs over this version and keeps your nights.")
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        try { ctx.getSystemService(NotificationManager::class.java).notify(NOTIF_ID, n) } catch (_: SecurityException) { }
    }
}
