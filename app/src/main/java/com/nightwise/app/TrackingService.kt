package com.nightwise.app

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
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
 *
 * Dropouts: if Android kills the service, a watchdog alarm (and opening the app) starts it again, picking up the
 * night so far. If the microphone is refused or goes silent, tracking carries on with movement, the lost stretch is
 * logged as a "micoff" event, and opening Nightwise brings listening back.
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
    @Volatile private var audioThread: Thread? = null
    @Volatile private var listening = false
    /** The microphone is open but Android is feeding it silence. */
    @Volatile private var muted = false
    private var lastWatch = 0L
    private var analyzer: SoundAnalyzer? = null
    private var clipCount = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
    }

    private fun note(): Notification {
        val p = Store.prefs(this)
        val end = p.getLong("alarmEnd", 0L)
        val alarm = if (end > 0L) {
            "Alarm " + DateFormat.getTimeFormat(this).format(Date(end)) +
                (if (p.getInt("window", 0) > 0) " (smart window ${p.getInt("window", 0)} min)" else "")
        } else "No alarm set"
        val lost = p.getBoolean("listen", false) && Store.micLost(this)
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, App.CH_TRACK)
            .setSmallIcon(R.drawable.ic_moon)
            .setContentTitle(if (lost) "Tracking movement only" else "Tracking your sleep")
            .setContentText(if (lost) "Listening stopped. Tap to resume. $alarm" else alarm)
            .setOngoing(true)
            .setContentIntent(open)
            .build()
    }

    private fun refreshNote() {
        try { getSystemService(NotificationManager::class.java).notify(1, note()) } catch (_: Exception) { }
    }

    /**
     * Goes foreground, with the microphone if [mic] and Android allows it (it only does for a start from the app in
     * front). Returns null if Android refuses even movement tracking, else whether the microphone was granted.
     */
    private fun goForeground(n: Notification, mic: Boolean): Boolean? {
        if (Build.VERSION.SDK_INT >= 30) {
            val base = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH else 0
            if (mic) {
                try {
                    ServiceCompat.startForeground(this, 1, n, base or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
                    return true
                } catch (_: Exception) { }
            }
            return try { ServiceCompat.startForeground(this, 1, n, base); false } catch (_: Exception) { null }
        }
        ServiceCompat.startForeground(this, 1, n, 0)
        return mic
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val p = Store.prefs(this)
        val wantMic = p.getBoolean("listen", false) &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val first = sm == null
        val micOk = goForeground(note(), wantMic)
        if (micOk == null) {
            // Android refused (a restart from the background, say): stop cleanly instead of crashing.
            if (first) { stopSelf(); return START_NOT_STICKY }
            return START_STICKY
        }

        if (!Store.isActive(this) || Store.stopIfStale(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        val now = System.currentTimeMillis()
        if (wantMic && !micOk) { Store.micOff(this, now); refreshNote() }
        if (first) {
            // Picking up after a restart: carry on from the night so far, so the smart alarm still has its history.
            for ((_, a, heard) in Store.readSamples(this)) {
                night.add(a)
                if (heard >= 0) soundNight.add(heard)
            }
            night.takeLast(3).let { recent.addAll(it) }
            soundNight.takeLast(3).let { soundRecent.addAll(it) }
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
            minuteStart = now
            watch(this)
            lastWatch = now
        }
        if (micOk && audioThread == null) startListening()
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
        if (now - lastWatch >= 10 * 60_000L) { watch(this); lastWatch = now }
        val an = analyzer
        if (listening && muted && an != null) synchronized(an) { an.takeMinute() } // silenced: movement only
        if (listening && !muted && an != null) {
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
        listening = true
        muted = false
        Live.reset(); Live.listening = true
        val t = Thread {
            val min = AudioRecord.getMinBufferSize(SoundAnalyzer.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val rec = try {
                // VOICE_RECOGNITION skips automatic gain control, so quiet nights stay quiet.
                AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, SoundAnalyzer.RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, maxOf(min, SoundAnalyzer.FRAME * 8))
            } catch (e: SecurityException) { null } catch (e: Exception) { null }
            if (rec == null || rec.state != AudioRecord.STATE_INITIALIZED) {
                rec?.release()
                micLost()
                return@Thread
            }
            Store.prefs(this).edit().putBoolean("listening", true).apply()
            Store.micOn(this, System.currentTimeMillis())
            refreshNote()
            val buf = ShortArray(SoundAnalyzer.FRAME)
            var lost = false
            try {
                rec.startRecording()
                var t0 = System.currentTimeMillis()
                var frames = 0L
                var soundsFrom = 0L
                var errors = 0
                var zeros = 0
                var zeroFrom = 0L
                while (listening) {
                    var got = 0
                    while (got < buf.size && listening) {
                        val r = rec.read(buf, got, buf.size - got)
                        if (r <= 0) break
                        got += r
                    }
                    if (!listening) break
                    if (got < buf.size) {
                        // The microphone was taken away (read errors): give up after about two seconds of them.
                        if (++errors >= 40) { lost = true; break }
                        Thread.sleep(50)
                        continue
                    }
                    errors = 0
                    // Pure zeros mean Android is withholding the microphone; after 30 s of them, count it as lost
                    // until real sound comes back.
                    if (Logic.silenced(buf)) {
                        if (zeros == 0) zeroFrom = System.currentTimeMillis()
                        zeros++
                        if (zeros == 600) { muted = true; Live.listening = false; Store.micOff(this, zeroFrom); refreshNote() }
                    } else if (zeros > 0) {
                        zeros = 0
                        if (muted) {
                            muted = false
                            Live.listening = true
                            Store.micOn(this, System.currentTimeMillis())
                            refreshNote()
                            synchronized(an) { an.reset() }
                            t0 = System.currentTimeMillis(); frames = 0
                        }
                    }
                    if (muted) continue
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
                lost = listening
            } finally {
                try { rec.stop() } catch (e: Exception) { }
                rec.release()
            }
            if (lost) micLost()
        }
        t.name = "nightwise-sound"
        t.isDaemon = true
        audioThread = t
        t.start()
    }

    /** Listening ended mid-night: carry on with movement, and let a later start from the app try again. */
    private fun micLost() {
        listening = false
        muted = false
        Live.listening = false
        audioThread = null
        Store.micOff(this, System.currentTimeMillis())
        refreshNote()
    }

    override fun onDestroy() {
        running = false
        val p = Store.prefs(this)
        if (!Store.isActive(this) || p.getLong("stoppedAt", 0L) > 0L) unwatch(this)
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

    companion object {
        @Volatile var running = false
        private const val WATCH_MS = 20 * 60_000L

        /** Starts a tracking session that ends with the alarm at [alarmEnd] (0 = no alarm). */
        fun start(ctx: Context, alarmEnd: Long, windowMin: Int) {
            Store.startSession(ctx, alarmEnd, windowMin)
            try { ContextCompat.startForegroundService(ctx, Intent(ctx, TrackingService::class.java)) } catch (_: Exception) { Store.markStopped(ctx) }
            TrackTile.refresh(ctx)
        }

        /** Starts tracking with the next alarm in the coming 16 hours, as the Track dialog does. */
        fun startWithNextAlarm(ctx: Context) {
            val next = Alarms.next(ctx)?.takeIf { it.second - System.currentTimeMillis() < 16 * 3_600_000L }
            start(ctx, next?.second ?: 0L, next?.first?.win ?: 0)
        }

        /** Stops recording; the app finishes and saves the night when it's next opened. */
        fun stop(ctx: Context) {
            Store.markStopped(ctx)
            unwatch(ctx)
            ctx.stopService(Intent(ctx, TrackingService::class.java))
            TrackTile.refresh(ctx)
        }

        /** True while a night is being recorded (not yet stopped). */
        fun recording(ctx: Context): Boolean =
            Store.isActive(ctx) && Store.prefs(ctx).getLong("stoppedAt", 0L) == 0L

        /**
         * Starts tracking again if a night is under way but the service isn't running. From the app in front
         * ([fromApp]) it also brings back a lost microphone, which Android only allows then.
         */
        fun ensure(ctx: Context, fromApp: Boolean) {
            val p = Store.prefs(ctx)
            if (!Store.isActive(ctx) || p.getLong("stoppedAt", 0L) > 0L) return
            if (running && !(fromApp && p.getBoolean("listen", false) && Store.micLost(ctx))) return
            try { ContextCompat.startForegroundService(ctx, Intent(ctx, TrackingService::class.java)) } catch (_: Exception) { }
        }

        private fun watchIntent(ctx: Context) = PendingIntent.getBroadcast(
            ctx, 60, Intent(ctx, TrackingWatchdog::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        /** A check 20 minutes out, pushed back while tracking runs; it only fires if the service was killed. */
        fun watch(ctx: Context) {
            val am = ctx.getSystemService(AlarmManager::class.java)
            val at = System.currentTimeMillis() + WATCH_MS
            try {
                if (Alarm.canExact(ctx)) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, watchIntent(ctx))
                else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, watchIntent(ctx))
            } catch (_: Exception) { }
        }

        fun unwatch(ctx: Context) {
            ctx.getSystemService(AlarmManager::class.java).cancel(watchIntent(ctx))
        }
    }
}

/** Restarts overnight tracking if Android stopped it (see [TrackingService.watch]). */
class TrackingWatchdog : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (Store.isActive(context) && !TrackingService.running) TrackingService.ensure(context, false)
    }
}
