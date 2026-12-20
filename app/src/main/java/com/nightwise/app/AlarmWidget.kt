package com.nightwise.app

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.widget.RemoteViews

/** Small widget: just the next alarm. Tapping opens the Alarms tab. */
class AlarmWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) = update(context)

    companion object {
        fun update(ctx: Context) {
            val ids = Widgets.ids(ctx, AlarmWidget::class.java)
            if (ids.isEmpty()) return
            val v = RemoteViews(ctx.packageName, R.layout.widget_alarm)
            val next = Widgets.nextAlarm(ctx)
            v.setTextViewText(R.id.wa_time, next?.first ?: "Off")
            v.setTextViewText(R.id.wa_sub, next?.second ?: "Tap to set an alarm")
            v.setOnClickPendingIntent(R.id.wa_root, Widgets.open(ctx, 32, "alarms"))
            AppWidgetManager.getInstance(ctx).updateAppWidget(ids, v)
        }
    }
}
