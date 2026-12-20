package com.nightwise.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.text.format.DateFormat
import android.text.format.DateUtils
import org.json.JSONObject
import java.util.Date

/** Shared look and data for the home-screen widgets, and one call to redraw them all. */
object Widgets {
    const val DAY = 24 * 3_600_000L
    const val CREAM = "#F2EAD0"
    const val CORAL = "#FF8D6A"
    const val MUTED = "#93A7AA"

    /** Redraws every Nightwise widget on the home screen. */
    fun updateAll(ctx: Context) {
        try {
            NightwiseWidget.update(ctx)
            AlarmWidget.update(ctx)
            TrackWidget.update(ctx)
            WeekWidget.update(ctx)
        } catch (_: Exception) { }
    }

    fun ids(ctx: Context, cls: Class<*>): IntArray =
        AppWidgetManager.getInstance(ctx).getAppWidgetIds(ComponentName(ctx, cls))

    /** Same colours as the score in the app: green from 80, sand from 60, coral below. */
    fun scoreColor(s: Int) = Color.parseColor(
        when {
            s >= 80 -> "#5CB6A8"
            s >= 60 -> "#C9C2A8"
            else -> "#E2725B"
        }
    )

    /** Opens the app, on [tab] when given. */
    fun open(ctx: Context, code: Int, tab: String? = null): PendingIntent {
        val i = Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (tab != null) i.putExtra("tab", tab)
        return PendingIntent.getActivity(ctx, code, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    /** The next alarm within a week as (time, "Tomorrow · Work"), or null. */
    fun nextAlarm(ctx: Context): Pair<String, String>? {
        val (spec, at) = Alarms.next(ctx)?.takeIf { it.second - System.currentTimeMillis() < 7 * DAY } ?: return null
        val day = when {
            DateUtils.isToday(at) -> "Today"
            DateUtils.isToday(at - DAY) -> "Tomorrow"
            else -> DateFormat.format("EEEE", at).toString()
        }
        return Pair(DateFormat.getTimeFormat(ctx).format(Date(at)), if (spec.label.isNotBlank()) "$day · ${spec.label}" else day)
    }

    /** The week sent by the web app: day letters with scores (-1 = no night), average score, sleep and debt lines. */
    class Week(val days: List<Pair<String, Int>>, val avg: Int, val slept: String, val debt: String)

    fun week(ctx: Context): Week? {
        val raw = Store.prefs(ctx).getString("wWeek", null) ?: return null
        return try {
            val o = JSONObject(raw)
            val d = o.getJSONArray("d")
            Week(
                (0 until d.length()).map { d.getJSONArray(it).let { a -> Pair(a.getString(0), a.getInt(1)) } },
                o.optInt("avg", -1), o.optString("slept"), o.optString("debt")
            )
        } catch (_: Exception) { null }
    }

    /** Seven rounded bars, one per day, sized and coloured by score, with day letters underneath. */
    fun weekBars(ctx: Context, days: List<Pair<String, Int>>): Bitmap {
        val dp = ctx.resources.displayMetrics.density
        val w = (168 * dp).toInt()
        val h = (64 * dp).toInt()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val bar = Paint(Paint.ANTI_ALIAS_FLAG)
        val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 10 * dp; textAlign = Paint.Align.CENTER }
        val labelH = 14 * dp
        val top = 2 * dp
        val bottom = h - labelH
        val slot = w / 7f
        val bw = minOf(14 * dp, slot * 0.55f)
        days.forEachIndexed { i, (l, s) ->
            val cx = slot * i + slot / 2
            if (s >= 0) {
                val bh = maxOf(6 * dp, (bottom - top) * s / 100f)
                bar.color = scoreColor(s)
                c.drawRoundRect(RectF(cx - bw / 2, bottom - bh, cx + bw / 2, bottom), bw / 2, bw / 2, bar)
            } else {
                bar.color = Color.parseColor("#243B45")
                c.drawRoundRect(RectF(cx - bw / 2, bottom - 4 * dp, cx + bw / 2, bottom), 2 * dp, 2 * dp, bar)
            }
            txt.color = Color.parseColor(if (i == days.size - 1) CREAM else MUTED)
            c.drawText(l, cx, h - 2 * dp, txt)
        }
        return bmp
    }
}
