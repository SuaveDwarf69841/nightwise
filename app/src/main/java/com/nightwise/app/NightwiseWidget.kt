package com.nightwise.app

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.graphics.Color
import android.text.format.DateFormat
import android.widget.RemoteViews
import java.util.Calendar

/** Home-screen widget: tonight's lights-out, the next alarm and last night's quality score. Tapping opens the app. */
class NightwiseWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        update(context)
    }

    companion object {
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

            // Next alarm within a week, with its day.
            val next = Widgets.nextAlarm(ctx)
            v.setTextViewText(R.id.w_alarm, next?.first ?: "Off")
            v.setTextViewText(R.id.w_alarm_sub, next?.second ?: "Tap to set")

            // Last night's score, only while it's still last night (woke in the past 36 hours).
            val score = p.getInt("wScore", -1)
            val woke = p.getLong("wWoke", 0L)
            if (score >= 0 && now - woke < 36 * 3_600_000L) {
                v.setTextViewText(R.id.w_score, "$score%")
                v.setTextColor(R.id.w_score, Widgets.scoreColor(score))
                v.setTextViewText(R.id.w_score_sub, p.getString("wSlept", ""))
            } else {
                v.setTextViewText(R.id.w_score, "–")
                v.setTextColor(R.id.w_score, Color.parseColor("#F2EAD0"))
                v.setTextViewText(R.id.w_score_sub, "Not tracked")
            }

            v.setOnClickPendingIntent(R.id.widget_root, Widgets.open(ctx, 30))
            // The alarm column opens the Alarms tab.
            v.setOnClickPendingIntent(R.id.w_alarm_col, Widgets.open(ctx, 31, "alarms"))
            mgr.updateAppWidget(ids, v)
        }
    }
}
