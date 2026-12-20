package com.nightwise.app

import android.app.PendingIntent
import android.app.Service
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.text.format.DateFormat
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.io.File
import java.util.Date
import kotlin.math.abs

/**
 * Records phone movement once a minute through the night (actigraphy) and, if listening is on, the night's
 * sound (see SoundAnalyzer): movement heard from the bedside, snoring, talking, coughs and noises.
 * Inside the wake window it rings the alarm as soon as movement (felt or heard) shows light sleep.
 */
class TrackingService : Service(), SensorEventListener {
    private var sm: SensorManager? = null
    private var wl: PowerManager.WakeLock? = null
    private var lx = 0f
    private var ly = 0f
    private var lz = 0f
    private var have = false
    private var acc = 0.0
    private var minuteStart = 0L
    private val recent = ArrayList<Double>()
    private val night = ArrayList<Double>()
    private var audioThread: Thread? = null
    @Volatile private var listening = false
    private var analyzer: SoundAnalyzer? = null
    private var clipCount = 0

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        /** Starts a tracking session that ends with the alarm at [alarmEnd] (0 = no alarm). */
        fun start(ctx: android.content.Context, alarmEnd: Long, windowMin: Int) {
            Store.startSession(ctx, alarmEnd, windowMin)
            try { ContextCompat.startForegroundService(ctx, Intent(ctx, TrackingService::class.java)) } catch (_: Exception) { Store.markStopped(ctx) }
            TrackTile.refresh(ctx)
        }

        /** Starts tracking with the next alarm in the coming 16 hours, as the Track dialog does. */
        fun startWithNextAlarm(ctx: android.content.Context) {
            val next = Alarms.next(ctx)?.takeIf { it.second - System.currentTimeMillis() < 16 * 3_600_000L }
            start(ctx, next?.second ?: 0L, next?.first?.win ?: 0)
        }

        /** Stops recording; the app finishes and saves the night when it's next opened. */
        fun stop(ctx: android.content.Context) {
            Store.markStopped(ctx)
            ctx.stopService(Intent(ctx, TrackingService::class.java))
            TrackTile.refresh(ctx)
        }

        /** True while a night is being recorded (not yet stopped). */
        fun running(ctx: android.content.Context): Boolean =
            Store.isActive(ctx) && Store.prefs(ctx).getLong("stoppedAt", 0L) == 0L
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val p = Store.prefs(this)
        val end = p.getLong("alarmEnd", 0L)
        val text = if (end > 0L) {
            "Alarm " + DateFormat.getTimeFormat(this).format(Date(end)) +
                (if (p.getInt("window", 0) > 0) " (smart window ${p.getInt("window", 0)} min)" else "")
        } else "No alarm set"
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val wantMic = p.getBoolean("listen", false) &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val n = NotificationCompat.Builder(this, App.CH_TRACK)
            .setSmallIcon(R.drawable.ic_moon)
            .setContentTitle("Tracking your sleep")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(open)
            .build()
        var micOk = false
        if (Build.VERSION.SDK_INT >= 34) {
            if (wantMic) {
                // Android only allows a microphone service started from the app in front; after a system restart
                // that fails, so carry on with movement only.
                try {
                    ServiceCompat.startForeground(this, 1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
                    micOk = true
                } catch (e: Exception) { }
            }
            if (!micOk) {
                // If Android refuses (a restart from the background, say), stop cleanly instead of crashing.
                try { ServiceCompat.startForeground(this, 1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH) }
                catch (e: Exception) { stopSelf(); return START_NOT_STICKY }
            }
        } else if (Build.VERSION.SDK_INT >= 30 && wantMic) {
            ServiceCompat.startForeground(this, 1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            micOk = true
        } else {
            ServiceCompat.startForeground(this, 1, n, 0)
            micOk = wantMic
        }

        if (!Store.isActive(this) || Store.stopIfStale(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (sm == null) {
            val manager = getSystemService(SensorManager::class.java)
            sm = manager
            manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
                manager.registerListener(this, it, 200_000)
            }
            val lock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "nightwise:tracking")
            lock.setReferenceCounted(false)
            lock.acquire(14L * 3600L * 1000L)
            wl = lock
            minuteStart = System.currentTimeMillis()
            if (micOk) startListening()
        } else if (micOk && audioThread == null) {
            // Started by itself on charge (movement only); the app was opened since, so add the microphone now.
            startListening()
        }
        // Started in the background, Android may not allow the microphone: say how to add it.
        if (wantMic && !micOk) {
            try {
                getSystemService(android.app.NotificationManager::class.java).notify(1,
                    NotificationCompat.Builder(this, App.CH_TRACK)
                        .setSmallIcon(R.drawable.ic_moon)
                        .setContentTitle("Tracking your sleep")
                        .setContentText("$text · Tap to listen too")
                        .setOngoing(true)
                        .setContentIntent(open)
                        .build())
            } catch (_: SecurityException) { }
        }
        TrackTile.refresh(this)
        return START_STICKY
    }

    override fun onSensorChanged(event: SensorEvent) {
        val x = event.values[0]
        val y = event.values[1]
        val z = event.values[2]
        val now = System.currentTimeMillis()
        if (have) { val d = abs(x - lx) + abs(y - ly) + abs(z - lz); acc += d.toDouble(); Live.move(d, now) }
        lx = x; ly = y; lz = z; have = true
        if (now - minuteStart >= 60_000L) flushMinute(now)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun flushMinute(now: Long) {
        val a = acc
        acc = 0.0
        minuteStart = now
        val an = analyzer
        if (listening && an != null) {
            val (heard, snore) = synchronized(an) { an.takeMinute() }
            Store.appendSample(this, now, a, heard, snore)
            snoreMins.add(snore); while (snoreMins.size > 3) snoreMins.removeAt(0)
            maybeNudge(now)
            soundNight.add(heard); soundRecent.add(heard)
            while (soundRecent.size > 3) soundRecent.removeAt(0)
        } else Store.appendSample(this, now, a)
        night.add(a)
        recent.add(a)
        while (recent.size > 3) recent.removeAt(0)
        checkSmartAlarm(now)
    }

    private fun checkSmartAlarm(now: Long) {
        val p = Store.prefs(this)
        val next = Alarms.next(this) ?: return
        val end = next.second
        val win = next.first.win
        if (win <= 0) return
        if (now < end - win * 60_000L || now >= end) return
        // Light sleep shows as movement: felt through the mattress, or heard (rustling) when the phone is on the bedside table.
        if (Logic.lightSleep(night, recent, soundNight, soundRecent)) {
            p.edit().putBoolean("fired", true).putLong("smartAt", now).apply()
            Alarms.handled(this, next.first.id, end)
            Alarms.setSnoozes(this, next.first.id, 0)
            Alarm.fire(this, next.first.id)
        }
    }

    private val snoreMins = ArrayList<Double>()
    private var lastNudge = 0L

    /** Optional anti-snore nudge: a short double buzz, which often makes a sleeper shift position without waking. */
    private fun maybeNudge(now: Long) {
        val p = Store.prefs(this)
        if (!p.getBoolean("snoreNudge", false) || SleepSounds.playing) return
        if (!Logic.shouldNudge(snoreMins, p.getLong("start", now), lastNudge, now)) return
        lastNudge = now
        snoreMins.clear()
        try {
            val v: Vibrator? = if (Build.VERSION.SDK_INT >= 31) {
                getSystemService(VibratorManager::class.java).defaultVibrator
            } else {
                getSystemService(Vibrator::class.java)
            }
            v?.vibrate(VibrationEffect.createWaveform(longArrayOf(0L, 250L, 200L, 250L), -1))
            p.edit().putInt("nudges", p.getInt("nudges", 0) + 1).apply()
        } catch (_: Exception) { }
    }

    private val soundNight = ArrayList<Double>()
    private val soundRecent = ArrayList<Double>()

    private fun startListening() {
        if (audioThread != null) return
        val p = Store.prefs(this)
        val keepClips = p.getBoolean("keepClips", true)
        val dir = File(Store.clipsRoot(this), p.getLong("start", 0L).toString())
        Store.pruneClips(this)
        val perType = HashMap<String, Int>()
        val an = SoundAnalyzer(object : SoundAnalyzer.Listener {
            override fun onEvent(type: String, startMs: Long, durMs: Long, loudDb: Double, clip: ShortArray?) {
                Live.event(type, startMs)
                var name = ""
                // At most 40 clips a night, 15 of any one kind, so storage stays small (8 kHz, a few MB at most).
                val used = perType[type] ?: 0
                if (keepClips && clip != null && clipCount < 40 && used < 15) {
                    name = startMs.toString() + "_" + type + ".wav"
                    try { Store.writeWav(File(dir, name), clip, 8000); clipCount++; perType[type] = used + 1 } catch (e: Exception) { name = "" }
                }
                Store.appendSound(this@TrackingService, startMs, type, durMs, loudDb, name)
            }
        })
        analyzer = an
        p.edit().putBoolean("listening", true).apply()
        listening = true
        Live.reset(); Live.listening = true
        val t = Thread {
            val min = AudioRecord.getMinBufferSize(SoundAnalyzer.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val rec = try {
                // VOICE_RECOGNITION skips automatic gain control, so quiet nights stay quiet.
                AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, SoundAnalyzer.RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, maxOf(min, SoundAnalyzer.FRAME * 8))
            } catch (e: SecurityException) { null } catch (e: Exception) { null }
            if (rec == null || rec.state != AudioRecord.STATE_INITIALIZED) {
                listening = false
                Store.prefs(this).edit().putBoolean("listening", false).apply()
                rec?.release()
                return@Thread
            }
            val buf = ShortArray(SoundAnalyzer.FRAME)
            try {
                rec.startRecording()
                var t0 = System.currentTimeMillis()
                var frames = 0L
                var soundsFrom = 0L
                while (listening) {
                    var got = 0
                    while (got < buf.size && listening) {
                        val r = rec.read(buf, got, buf.size - got)
                        if (r <= 0) break
                        got += r
                    }
                    if (got < buf.size) { if (!listening) break else continue }
                    // While our own sleep sounds play, the microphone mostly hears them: pause analysis, log the gap,
                    // and start fresh (new noise floor) when they stop.
                    if (SleepSounds.playing) {
                        if (soundsFrom == 0L) soundsFrom = System.currentTimeMillis()
                        frames++
                        continue
                    } else if (soundsFrom != 0L) {
                        val now = System.currentTimeMillis()
                        Store.appendSound(this, soundsFrom, "sounds", now - soundsFrom, 0.0, "")
                        soundsFrom = 0L
                        synchronized(an) { an.reset() }
                    }
                    synchronized(an) { an.frame(buf, t0 + frames * 50L) }
                    Live.frame(buf)
                    frames++
                    if (frames % 1200L == 0L) { t0 = System.currentTimeMillis(); frames = 0 } // re-anchor once a minute
                }
            } catch (e: Exception) {
            } finally {
                try { rec.stop() } catch (e: Exception) { }
                rec.release()
            }
        }
        t.name = "nightwise-sound"
        t.isDaemon = true
        audioThread = t
        t.start()
    }

    override fun onDestroy() {
        listening = false
        Live.listening = false
        audioThread?.join(500)
        audioThread = null
        sm?.unregisterListener(this)
        sm = null
        wl?.let { if (it.isHeld) it.release() }
        wl = null
        TrackTile.refresh(this)
        super.onDestroy()
    }
}
