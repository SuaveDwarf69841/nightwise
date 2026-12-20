package com.nightwise.app

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.graphics.Color
import android.view.View
import android.widget.RemoteViews

/** Your week: the last 7 nights' scores as bars, the average score, time asleep and sleep debt. Tapping opens Rhythm. */
class WeekWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) = update(context)

    companion object {
        fun update(ctx: Context) {
            val ids = Widgets.ids(ctx, WeekWidget::class.java)
            if (ids.isEmpty()) return
            val v = RemoteViews(ctx.packageName, R.layout.widget_week)
            val w = Widgets.week(ctx)
            if (w != null && w.avg >= 0) {
                v.setTextViewText(R.id.ww_score, "${w.avg}%")
                v.setTextColor(R.id.ww_score, Widgets.scoreColor(w.avg))
                v.setTextViewText(R.id.ww_slept, w.slept)
            } else {
                v.setTextViewText(R.id.ww_score, "–")
                v.setTextColor(R.id.ww_score, Color.parseColor(Widgets.CREAM))
                v.setTextViewText(R.id.ww_slept, "No nights yet")
            }
            v.setTextViewText(R.id.ww_debt, w?.debt ?: "")
            if (w != null && w.days.isNotEmpty()) {
                v.setImageViewBitmap(R.id.ww_bars, Widgets.weekBars(ctx, w.days))
                v.setViewVisibility(R.id.ww_bars, View.VISIBLE)
            } else {
                v.setViewVisibility(R.id.ww_bars, View.GONE)
            }
            v.setOnClickPendingIntent(R.id.ww_root, Widgets.open(ctx, 35, "rhythm"))
            AppWidgetManager.getInstance(ctx).updateAppWidget(ids, v)
        }
    }
}
