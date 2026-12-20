package com.nightwise.app

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** Quick Settings tile: one tap starts sleep tracking (and opens the sleep screen); another tap stops it. */
class TrackTile : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        draw()
    }

    override fun onClick() {
        super.onClick()
        if (TrackingService.recording(this)) {
            TrackingService.stop(this)
            draw()
            return
        }
        // Started from the app in front, so the microphone can be used, and the sleep screen shows straight away.
        if (isLocked) unlockAndRun { open() } else open()
    }

    private fun open() {
        val i = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra("track", true)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 61, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(i)
        }
    }

    private fun draw() {
        val t = qsTile ?: return
        val on = TrackingService.recording(this)
        t.state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.label = "Sleep tracking"
        t.icon = Icon.createWithResource(this, R.drawable.ic_moon)
        if (Build.VERSION.SDK_INT >= 29) t.subtitle = if (on) "Tracking" else "Tap to start"
        t.updateTile()
    }

    companion object {
        /** Asks Android to redraw the tile, and the tracking widget, after tracking starts or stops. */
        fun refresh(ctx: Context) {
            try { requestListeningState(ctx, ComponentName(ctx, TrackTile::class.java)) } catch (_: Exception) { }
            TrackWidget.update(ctx)
        }
    }
}
