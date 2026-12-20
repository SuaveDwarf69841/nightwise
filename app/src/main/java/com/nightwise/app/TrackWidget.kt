package com.nightwise.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews

/** One-tap sleep tracking: a tap starts tracking (opening the sleep screen), and a tap while tracking stops it. */
class TrackWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) = update(context)

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == STOP) {
            if (TrackingService.recording(context)) TrackingService.stop(context)
            update(context)
            return
        }
        super.onReceive(context, intent)
    }

    companion object {
        private const val STOP = "com.nightwise.app.WIDGET_STOP_TRACKING"

        fun update(ctx: Context) {
            val ids = Widgets.ids(ctx, TrackWidget::class.java)
            if (ids.isEmpty()) return
            val on = TrackingService.recording(ctx)
            val v = RemoteViews(ctx.packageName, R.layout.widget_track)
            v.setInt(R.id.wt_root, "setBackgroundResource", if (on) R.drawable.widget_bg_on else R.drawable.widget_bg)
            v.setTextViewText(R.id.wt_title, if (on) "Tracking" else "Sleep")
            v.setTextViewText(R.id.wt_sub, if (on) "Tap to stop" else "Tap to track")
            val tap = if (on) {
                PendingIntent.getBroadcast(
                    ctx, 34, Intent(ctx, TrackWidget::class.java).setAction(STOP),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
            } else {
                // Started from the app in front, so the microphone can be used and the sleep screen shows straight away.
                PendingIntent.getActivity(
                    ctx, 33,
                    Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra("track", true),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
            }
            v.setOnClickPendingIntent(R.id.wt_root, tap)
            AppWidgetManager.getInstance(ctx).updateAppWidget(ids, v)
        }
    }
}
