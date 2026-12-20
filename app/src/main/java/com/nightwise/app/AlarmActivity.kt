package com.nightwise.app

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.app.NotificationManager
import android.content.Intent
import android.graphics.Color
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.text.InputType
import android.text.format.DateFormat
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import java.util.Date
import kotlin.random.Random

/**
 * The ringing alarm: works over the lock screen, glows like a sunrise, rises in volume
 * (or rings at full volume), optional "solve a sum" challenge, snooze, and auto-silence after 15 min.
 */
class AlarmActivity : ComponentActivity(), SensorEventListener {
    private var player: MediaPlayer? = null
    private var vibrator: Vibrator? = null
    private val handler = Handler(Looper.getMainLooper())
    private var volume = Logic.alarmGain(0)
    private var ringStart = 0L
    private var sunriseAnim: ValueAnimator? = null
    private var spec: AlarmSpec? = null
    private val startedAt = System.currentTimeMillis()
    companion object {
        const val MISSED_ID = 7
        /** The alarm ringing right now, so the watch's Turn off / Snooze can reach it. */
        @Volatile var live: java.lang.ref.WeakReference<AlarmActivity>? = null
    }
    private var snoozeAction: (() -> Unit)? = null
    private var watchRinging = false
    private var sumsLeft = 0
    private var answer = 0
    private var mode = "none"
    private var shakes = 0
    private var lastShake = 0L
    private var sm: SensorManager? = null
    private var onShake: (() -> Unit)? = null
    private val phrases = listOf(
        "I am awake and ready for today",
        "Good morning, time to get up",
        "Today is going to be a good day"
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val a = Alarms.find(this, intent.getStringExtra("id"))
        spec = a
        // Morning quick log uses this as the wake time; not on a rebuild of the screen (e.g. rotation).
        if (savedInstanceState == null) Store.prefs(this).edit().putLong("lastRang", System.currentTimeMillis()).apply()
        val gentle = a?.gentle ?: true
        if (!gentle) volume = 1f
        mode = a?.chal ?: "none"
        sumsLeft = when (mode) { "math" -> 1; "math3" -> 3; else -> 0 }

        val dp = resources.displayMetrics.density
        val cream = Color.parseColor("#F2EAD0")
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.gravity = Gravity.CENTER
        root.setBackgroundColor(Color.parseColor("#0B1418"))
        val pad = (28 * dp).toInt()
        root.setPadding(pad, pad, pad, pad)

        val label = TextView(this)
        label.text = a?.label?.takeIf { it.isNotBlank() } ?: "Alarm"
        label.textSize = 20f
        label.setTextColor(cream)
        label.gravity = Gravity.CENTER

        val time = TextView(this)
        time.text = DateFormat.getTimeFormat(this).format(Date())
        time.textSize = 64f
        time.setTextColor(cream)
        time.gravity = Gravity.CENTER

        val smart = System.currentTimeMillis() - Store.prefs(this).getLong("smartAt", 0L) < 120_000L
        val sub = TextView(this)
        sub.text = if (smart) "Good morning. You were in light sleep, a good moment to wake." else "Good morning."
        sub.textSize = 17f
        sub.setTextColor(Color.parseColor("#E0F2EAD0"))
        sub.gravity = Gravity.CENTER
        sub.setPadding(0, (8 * dp).toInt(), 0, (28 * dp).toInt())

        val question = TextView(this)
        question.textSize = 26f
        question.setTextColor(cream)
        question.gravity = Gravity.CENTER
        val input = EditText(this)
        input.inputType = InputType.TYPE_CLASS_NUMBER
        input.textSize = 24f
        input.gravity = Gravity.CENTER
        input.setTextColor(cream)
        input.hint = "Answer"
        // Spoken by TalkBack when it changes (wrong answers, shake progress); hint text alone isn't announced.
        val feedback = TextView(this)
        feedback.textSize = 16f
        feedback.setTextColor(Color.parseColor("#FFE2725B"))
        feedback.gravity = Gravity.CENTER
        feedback.accessibilityLiveRegion = android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE

        val up = Button(this)
        up.textSize = 20f
        val snooze = Button(this)
        val used = Alarms.snoozesUsed(this, a?.id)
        val now0 = System.currentTimeMillis()
        if (used == 0 && savedInstanceState == null) Alarms.setFirstRing(this, a?.id, now0)
        val smartSnz = a?.snooze == -1
        val snoozeMin = if (smartSnz && a != null) {
            val first = Alarms.firstRing(this, a.id).takeIf { it > 0L } ?: now0
            val set = Logic.occurrence(a.copy(days = emptySet(), on = true, skip = 0L), first - 60_000L) ?: first
            Logic.smartSnoozeMin(first, set, now0)
        } else (a?.snooze ?: 9).coerceAtLeast(0)
        val limit = a?.snzMax ?: 0
        val snoozeLeft = limit == 0 || used < limit
        snooze.text = if (limit > 0) "Snooze $snoozeMin min (${limit - used} left)" else "Snooze $snoozeMin min"

        fun newSum() {
            val x = Random.nextInt(12, 60)
            val y = Random.nextInt(12, 60)
            answer = x + y
            question.text = "$x + $y = ?"
            input.setText("")
            input.contentDescription = "Answer to $x plus $y"
            up.text = if (sumsLeft > 1) "Check ($sumsLeft to go)" else "Check and turn off"
        }

        val phrase = phrases[Random.nextInt(phrases.size)]
        when {
            sumsLeft > 0 -> newSum()
            mode == "phrase" -> {
                question.text = "Type: \"$phrase\""
                question.textSize = 20f
                input.inputType = InputType.TYPE_CLASS_TEXT
                input.hint = "Type the phrase"
                up.text = "Check and turn off"
            }
            mode == "shake" -> {
                question.text = "Shake the phone: 0 / 30"
                up.text = "Keep shaking…"
                up.isEnabled = false
                onShake = {
                    question.text = "Shake the phone: $shakes / 30"
                    if (shakes % 10 == 0 && shakes > 0) feedback.text = if (shakes >= 30) "Done, tap Turn off" else "$shakes of 30 shakes"
                    if (shakes >= 30) { up.isEnabled = true; up.text = "Turn off" }
                }
                sm = getSystemService(SensorManager::class.java)
                sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { sm?.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
            }
            else -> {
                // Like Sleep Cycle: slide the button up to turn the alarm off, so a sleepy tap can't do it by accident.
                // Screen readers still activate it with a double tap.
                up.text = "↑  Slide up to turn off"
                up.contentDescription = "Turn off alarm"
                var startY = 0f
                up.setOnTouchListener { v, e ->
                    when (e.actionMasked) {
                        MotionEvent.ACTION_DOWN -> { startY = e.rawY; v.isPressed = true; true }
                        MotionEvent.ACTION_MOVE -> {
                            val dy = (e.rawY - startY).coerceAtMost(0f)
                            v.translationY = dy
                            v.alpha = 1f - (-dy / (root.height * 0.35f)).coerceIn(0f, 0.6f)
                            true
                        }
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                            v.isPressed = false
                            val far = -(e.rawY - startY) > root.height * 0.22f
                            if (far && e.actionMasked == MotionEvent.ACTION_UP) v.performClick()
                            else v.animate().translationY(0f).alpha(1f).setDuration(200).start()
                            true
                        }
                        else -> false
                    }
                }
            }
        }
        up.setOnClickListener {
            if (mode == "phrase") {
                if (input.text.toString().trim().trimEnd('.').equals(phrase, ignoreCase = true)) wakeUp()
                else { input.setText(""); input.hint = "Not quite, type it exactly"; feedback.text = "Not quite. Type the phrase exactly." }
            } else if (mode == "shake") {
                if (shakes >= 30) wakeUp()
            } else if (sumsLeft > 0) {
                if (input.text.toString().trim().toIntOrNull() == answer) {
                    sumsLeft--
                    if (sumsLeft == 0) wakeUp() else { newSum(); feedback.text = "Correct. Next sum: ${question.text}" }
                } else {
                    input.setText("")
                    input.hint = "Not quite, try again"
                    feedback.text = "Not quite, try again. ${question.text}"
                }
            } else wakeUp()
        }
        snooze.setOnClickListener {
            Alarms.setSnoozes(this, spec?.id, Alarms.snoozesUsed(this, spec?.id) + 1)
            Alarm.snooze(this, snoozeMin, spec?.id)
            stopAll()
            finish()
        }
        val canSnooze = snoozeMin > 0 && snoozeLeft
        if (canSnooze) snoozeAction = { snooze.performClick() }
        live = java.lang.ref.WeakReference(this)
        // The watch buzzes too (if the Nightwise watch app is installed). Not again on a rebuild of the screen.
        if (savedInstanceState == null) {
            Watch.ring(
                this, label.text.toString(), smart, if (canSnooze) snoozeMin else 0,
                canOff = sumsLeft == 0 && mode != "shake" && mode != "phrase", gentle = gentle
            )
        }
        watchRinging = true

        root.addView(label)
        root.addView(time)
        root.addView(sub)
        if (sumsLeft > 0 || mode == "shake" || mode == "phrase") {
            root.addView(question)
        }
        if (sumsLeft > 0 || mode == "phrase") {
            root.addView(input, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        if (sumsLeft > 0 || mode == "shake" || mode == "phrase") root.addView(feedback)
        root.addView(up, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (64 * dp).toInt()))
        if ((snoozeMin > 0 && !snoozeLeft) || (smartSnz && snoozeMin == 0)) {
            val none = TextView(this)
            none.text = if (smartSnz && snoozeMin == 0) "Time to get up: smart snooze has run out" else "No snoozes left for this alarm"
            none.textSize = 15f
            none.setTextColor(Color.parseColor("#B3F2EAD0"))
            none.gravity = Gravity.CENTER
            none.setPadding(0, (12 * dp).toInt(), 0, 0)
            root.addView(none)
        }
        if (snoozeMin > 0 && snoozeLeft) {
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (56 * dp).toInt())
            lp.topMargin = (12 * dp).toInt()
            root.addView(snooze, lp)
        }
        setContentView(root)

        // Sunrise: the screen glows from night blue to dawn and brightens over 90 seconds.
        val sunrise = ValueAnimator.ofObject(
            ArgbEvaluator(),
            Color.parseColor("#0B1418"), Color.parseColor("#2A2238"),
            Color.parseColor("#7A3B3A"), Color.parseColor("#B8583A")
        )
        sunrise.duration = if (gentle) Logic.GENTLE_RAMP_MS else 3_000L
        sunrise.addUpdateListener { anim ->
            root.setBackgroundColor(anim.animatedValue as Int)
            val lp = window.attributes
            lp.screenBrightness = 0.05f + 0.95f * anim.animatedFraction
            window.attributes = lp
        }
        sunrise.start()
        sunriseAnim = sunrise

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { /* choose I'm up or Snooze */ }
        })
        startSound(gentle, a?.vib ?: true)
        // Don't ring forever if nobody is there.
        handler.postDelayed({
            stopSoundOnly()
            sub.text = "Alarm silenced after 15 minutes."
            notifyMissed()
        }, 15 * 60_000L)
    }

    override fun onSensorChanged(event: SensorEvent) {
        val x = event.values[0]
        val y = event.values[1]
        val z = event.values[2]
        val g = kotlin.math.sqrt((x * x + y * y + z * z).toDouble())
        val now = System.currentTimeMillis()
        if (g > 17.0 && now - lastShake > 250L) {
            lastShake = now
            shakes++
            onShake?.invoke()
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun startSound(gentle: Boolean, vibrate: Boolean) {
        val custom = spec?.sound?.takeIf { it.isNotBlank() }?.let { Uri.parse(it) }
        val uri = custom ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        if (uri != null) {
            try {
                val mp = MediaPlayer()
                mp.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                try {
                    mp.setDataSource(this, uri)
                } catch (_: Exception) {
                    // the chosen sound may have been deleted: fall back to the default alarm sound
                    mp.reset()
                    mp.setAudioAttributes(
                        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
                    )
                    mp.setDataSource(this, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM))
                }
                mp.isLooping = true
                mp.setVolume(volume, volume)
                mp.prepare()
                mp.start()
                player = mp
            } catch (_: Exception) { }
        }
        if (gentle) {
            // A slow, even swell to full volume over three minutes (small steps, so it never jumps).
            ringStart = SystemClock.elapsedRealtime()
            handler.postDelayed(object : Runnable {
                override fun run() {
                    volume = Logic.alarmGain(SystemClock.elapsedRealtime() - ringStart)
                    player?.setVolume(volume, volume)
                    if (volume < 1f) handler.postDelayed(this, 500L)
                }
            }, 500L)
        }
        if (vibrate) {
            handler.postDelayed({
                val v = if (Build.VERSION.SDK_INT >= 31) {
                    getSystemService(VibratorManager::class.java).defaultVibrator
                } else {
                    @Suppress("DEPRECATION")
                    getSystemService(Vibrator::class.java)
                }
                vibrator = v
                v?.vibrate(VibrationEffect.createWaveform(longArrayOf(0L, 500L, 1000L), 0))
            }, if (gentle) 90_000L else 0L)
        }
    }

    /** Turn off from the watch: only for alarms without a challenge (the watch hides the button otherwise). */
    fun watchOff() {
        if (isFinishing || sumsLeft > 0 || mode == "shake" || mode == "phrase") return
        wakeUp()
    }

    fun watchSnooze() {
        if (!isFinishing) snoozeAction?.invoke()
    }

    private fun wakeUp() {
        stopAll()
        QuickLogReceiver.schedule(this)
        Alarms.setSnoozes(this, spec?.id, 0)
        if (spec?.check == true) CheckReceiver.start(this, spec?.id)
        Store.markStopped(this)
        stopService(Intent(this, TrackingService::class.java))
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }

    /** Leaves a normal notification so a missed alarm is noticed later; replaces the ringing one. */
    private fun notifyMissed() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.cancel(Alarm.NOTIF_ID)
        val label = spec?.label?.takeIf { it.isNotBlank() } ?: "Alarm"
        val open = android.app.PendingIntent.getActivity(
            this, 55, Intent(this, MainActivity::class.java), android.app.PendingIntent.FLAG_IMMUTABLE
        )
        val n = androidx.core.app.NotificationCompat.Builder(this, App.CH_BED)
            .setSmallIcon(R.drawable.ic_moon)
            .setContentTitle("Missed alarm: $label")
            .setContentText("It rang at " + DateFormat.getTimeFormat(this).format(Date(startedAt)) + " and stopped after 15 minutes.")
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        try { nm.notify(MISSED_ID, n) } catch (_: SecurityException) { }
    }

    private fun stopSoundOnly() {
        try { player?.stop() } catch (_: Exception) { }
        player?.release()
        player = null
        vibrator?.cancel()
        if (watchRinging && !isChangingConfigurations) {
            watchRinging = false
            Watch.stop(this)
        }
    }

    private fun stopAll() {
        sm?.unregisterListener(this)
        sm = null
        handler.removeCallbacksAndMessages(null)
        sunriseAnim?.cancel()
        stopSoundOnly()
        getSystemService(NotificationManager::class.java).cancel(Alarm.NOTIF_ID)
    }

    override fun onDestroy() {
        if (live?.get() === this) live = null
        stopAll()
        super.onDestroy()
    }
}
