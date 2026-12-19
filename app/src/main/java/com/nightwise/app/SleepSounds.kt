package com.nightwise.app

import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import java.util.Random
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Bedtime soundscapes generated on the phone (nothing downloaded): pink, brown and white noise, rain, ocean and fan.
 * Plays from a small foreground service so it keeps going with the screen off, and fades out on a timer.
 * While it plays, sleep listening (SoundAnalyzer) pauses so the soundscape isn't mistaken for the room.
 */
class SleepSounds : Service() {
    companion object {
        private const val RATE = 22050
        const val NOTIF_ID = 9

        /** True while a soundscape is audible; TrackingService skips sound analysis then. */
        @Volatile var playing = false
            private set
        @Volatile var kind = ""
            private set
        @Volatile var until = 0L
            private set

        val KINDS = setOf("pink", "brown", "white", "rain", "ocean", "fan")

        /** Loudness the generator is heading for (0..1, already on the hearing curve); changed live by the volume slider. */
        @Volatile var gain = Logic.soundGain(45)
            private set

        /** The volume slider moved: takes effect within a tenth of a second, smoothly, without restarting the sound. */
        fun setVolume(volume: Int) { gain = Logic.soundGain(volume) }

        fun start(ctx: Context, kind: String, volume: Int, minutes: Int) {
            if (kind !in KINDS) return
            val i = Intent(ctx, SleepSounds::class.java).putExtra("kind", kind)
                .putExtra("vol", volume.coerceIn(0, 100)).putExtra("min", minutes.coerceIn(0, 240))
            try { if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i) } catch (_: Exception) { }
        }

        fun stop(ctx: Context) {
            try { ctx.startService(Intent(ctx, SleepSounds::class.java).putExtra("stop", true)) } catch (_: Exception) { }
        }

        fun stateJson(): String =
            org.json.JSONObject().put("kind", if (playing) kind else "").put("until", if (playing) until else 0L).toString()
    }

    @Volatile private var run = false
    @Volatile private var fadeOutAt = 0L // ms; 0 = no timer
    @Volatile private var stopNow = false
    private var thread: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.getBooleanExtra("stop", false) == true || intent == null) {
            if (run) stopNow = true else { stopForegroundCompat(); stopSelf() }
            return START_NOT_STICKY
        }
        val k = intent.getStringExtra("kind") ?: "pink"
        gain = Logic.soundGain(intent.getIntExtra("vol", 45))
        val mins = intent.getIntExtra("min", 30)
        until = if (mins > 0) System.currentTimeMillis() + mins * 60_000L else 0L
        fadeOutAt = until
        kind = k
        startForegroundCompat(k)
        // Restart the generator with the new sound.
        run = false
        thread?.join(500)
        stopNow = false
        run = true
        thread = Thread { play(k) }.also { it.name = "nightwise-sleepsounds"; it.isDaemon = true; it.start() }
        return START_NOT_STICKY
    }

    private fun startForegroundCompat(k: String) {
        val stopPi = PendingIntent.getService(this, 70, Intent(this, SleepSounds::class.java).putExtra("stop", true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val open = PendingIntent.getActivity(this, 71, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val name = mapOf("pink" to "Pink noise", "brown" to "Brown noise", "white" to "White noise", "rain" to "Rain", "ocean" to "Ocean", "fan" to "Fan")[k] ?: "Sleep sounds"
        val text = if (until > 0) "Fades out at " + android.text.format.DateFormat.getTimeFormat(this).format(java.util.Date(until)) else "Playing until you stop it"
        val n = NotificationCompat.Builder(this, App.CH_BED)
            .setSmallIcon(R.drawable.ic_moon)
            .setContentTitle(name)
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(open)
            .addAction(0, "Stop", stopPi)
            .build()
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
        try { ServiceCompat.startForeground(this, NOTIF_ID, n, type) } catch (_: Exception) { stopSelf() }
    }

    private fun stopForegroundCompat() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        getSystemService(NotificationManager::class.java)?.cancel(NOTIF_ID)
    }

    /** Generates audio in 100 ms blocks; fades in over 4 s and out over the last few minutes (or 1.5 s on Stop). */
    private fun play(k: String) {
        var vol = gain
        val min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val track = try {
            AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(max(min, RATE / 5 * 2))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (e: Exception) { finish(); return }
        val rnd = Random()
        val block = ShortArray(RATE / 10)
        // Pink noise (Paul Kellet's filter), brown noise, and simple one-pole filters.
        var b0 = 0.0; var b1 = 0.0; var b2 = 0.0; var b3 = 0.0; var b4 = 0.0; var b5 = 0.0; var b6 = 0.0
        var brown = 0.0; var lp = 0.0; var lp2 = 0.0
        val aRainLp = 1 - exp(-2 * PI * 900.0 / RATE) // rain: high-passed pink
        val aOcean = 1 - exp(-2 * PI * 700.0 / RATE)
        val aFan = 1 - exp(-2 * PI * 450.0 / RATE)
        var t = 0L
        val startMs = System.currentTimeMillis()
        playing = true
        try {
            track.play()
            while (run) {
                val now = System.currentTimeMillis()
                var g = min(1.0, (now - startMs) / 4000.0) // fade in
                val fo = fadeOutAt
                if (fo > 0) {
                    val fadeLen = min(5 * 60_000L, max(30_000L, (fo - startMs) / 3))
                    if (now >= fo) break
                    if (now > fo - fadeLen) g *= (fo - now).toDouble() / fadeLen
                }
                if (stopNow) break
                val target = gain
                val vFrom = vol
                for (i in block.indices) {
                    // Glide to a new slider position across this block so there's no click.
                    val vv = vFrom + (target - vFrom) * (i + 1) / block.size
                    val w = rnd.nextDouble() * 2 - 1
                    b0 = .99886 * b0 + w * .0555179; b1 = .99332 * b1 + w * .0750759; b2 = .969 * b2 + w * .153852
                    b3 = .8665 * b3 + w * .3104856; b4 = .55 * b4 + w * .5329522; b5 = -.7616 * b5 - w * .016898
                    val pink = (b0 + b1 + b2 + b3 + b4 + b5 + b6 + w * .5362) * .11; b6 = w * .115926
                    brown = (brown + .02 * w) / 1.02
                    val sec = t / RATE.toDouble()
                    val v = when (k) {
                        "white" -> w * .35
                        "brown" -> brown * 3.2
                        "rain" -> { lp += aRainLp * (pink - lp); (pink - lp) * 1.6 }
                        "ocean" -> { lp += aOcean * (brown * 3.2 - lp); lp * (0.6 + 0.4 * sin(2 * PI * 0.09 * sec)) * 1.4 }
                        "fan" -> { lp += aFan * (pink - lp); lp2 += aFan * (lp - lp2); lp2 * 2.2 + 0.02 * sin(2 * PI * 98.0 * sec) * (1 + 0.1 * sin(2 * PI * 0.7 * sec)) }
                        else -> pink
                    }
                    block[i] = (v.coerceIn(-1.0, 1.0) * vv * g * 0.9 * 32767).toInt().toShort()
                    t++
                }
                vol = target
                track.write(block, 0, block.size)
            }
            if (stopNow) { // short fade on Stop
                val steps = 15
                for (s in steps downTo 1) {
                    for (i in block.indices) block[i] = (block[i] * s / (steps + 1)).toShort()
                    track.write(block, 0, block.size)
                }
            }
        } catch (e: Exception) {
        } finally {
            try { track.stop() } catch (e: Exception) { }
            track.release()
            if (run) finish()
        }
    }

    private fun finish() {
        playing = false
        kind = ""
        until = 0L
        run = false
        Store.prefs(this).edit().putLong("sleepSoundsEnded", System.currentTimeMillis()).apply()
        stopForegroundCompat()
        stopSelf()
    }

    override fun onDestroy() {
        run = false
        playing = false
        super.onDestroy()
    }
}
