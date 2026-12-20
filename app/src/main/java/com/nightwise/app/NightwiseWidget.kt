package com.nightwise.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.widget.RemoteViews
import java.util.Calendar
import java.util.Date

/** Home-screen widget: tonight's lights-out, the next alarm and last night's quality score. Tapping opens the app. */
class NightwiseWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        update(context)
    }

    companion object {
        private const val DAY = 24 * 3_600_000L

        fun update(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx)
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, NightwiseWidget::class.java))
            if (ids.isEmpty()) return
            val p = Store.prefs(ctx)
            val now = System.currentTimeMillis()
            val timeFmt = DateFormat.getTimeFormat(ctx)
            val v = RemoteViews(ctx.packageName, R.layout.widget)

            // Lights-out, sent by the web app as minutes after midnight.
            val bed = p.getInt("wBed", -1)
            if (bed >= 0) {
                val c = Calendar.getInstance().apply {
                    set(Calendar.HOUR_OF_DAY, bed / 60); set(Calendar.MINUTE, bed % 60)
                }
                v.setTextViewText(R.id.w_bed, timeFmt.format(c.time))
                v.setTextViewText(R.id.w_bed_sub, p.getString("wDebt", ""))
            } else {
                v.setTextViewText(R.id.w_bed, "–")
                v.setTextViewText(R.id.w_bed_sub, "Open Nightwise")
            }

            // Next alarm within a week, with its day when it isn't today or tomorrow morning.
            val next = Alarms.next(ctx)?.takeIf { it.second - now < 7 * DAY }
            if (next != null) {
                val (spec, at) = next
                v.setTextViewText(R.id.w_alarm, timeFmt.format(Date(at)))
                val day = when {
                    DateUtils.isToday(at) -> "Today"
                    DateUtils.isToday(at - DAY) -> "Tomorrow"
                    else -> DateFormat.format("EEEE", at).toString()
                }
                v.setTextViewText(R.id.w_alarm_sub, if (spec.label.isNotBlank()) "$day · ${spec.label}" else day)
            } else {
                v.setTextViewText(R.id.w_alarm, "Off")
                v.setTextViewText(R.id.w_alarm_sub, "Tap to set")
            }

            // Last night's score, only while it's still last night (woke in the past 36 hours).
            val score = p.getInt("wScore", -1)
            val woke = p.getLong("wWoke", 0L)
            if (score >= 0 && now - woke < 36 * 3_600_000L) {
                v.setTextViewText(R.id.w_score, "$score%")
                v.setTextColor(R.id.w_score, scoreColor(score))
                v.setTextViewText(R.id.w_score_sub, p.getString("wSlept", ""))
            } else {
                v.setTextViewText(R.id.w_score, "–")
                v.setTextColor(R.id.w_score, Color.parseColor("#F2EAD0"))
                v.setTextViewText(R.id.w_score_sub, "Not tracked")
            }

            v.setOnClickPendingIntent(R.id.widget_root, open(ctx, 30, null))
            // The alarm column opens the Alarms tab.
            v.setOnClickPendingIntent(R.id.w_alarm_col, open(ctx, 31, "alarms"))
            mgr.updateAppWidget(ids, v)
        }

        /** Same colours as the score in the app: green from 80, sand from 60, coral below. */
        private fun scoreColor(s: Int) = Color.parseColor(
            when {
                s >= 80 -> "#5CB6A8"
                s >= 60 -> "#C9C2A8"
                else -> "#E2725B"
            }
        )

        private fun open(ctx: Context, code: Int, tab: String?): PendingIntent {
            val i = Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            if (tab != null) i.putExtra("tab", tab)
            return PendingIntent.getActivity(ctx, code, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
    }
}
