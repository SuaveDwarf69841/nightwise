package com.nightwise.wear

import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.text.format.DateFormat
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import java.lang.ref.WeakReference
import java.util.Date

/**
 * The ringing screen on the watch: a gentle buzz that grows stronger, "Hold to turn off" (so a sleepy
 * brush of the wrist can't do it) and Snooze. Alarms with a challenge can only be snoozed here.
 */
class RingActivity : ComponentActivity() {
    companion object {
        @Volatile var live: WeakReference<RingActivity>? = null
        private const val RAMP_MS = 60_000L
        private const val GIVE_UP_MS = 15 * 60_000L
    }

    private val handler = Handler(Looper.getMainLooper())
    private var vibrator: Vibrator? = null
    private var started = 0L
    private var gentle = true
    private lateinit var root: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        live = WeakReference(this)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { /* Turn off or Snooze */ }
        })
        vibrator = if (android.os.Build.VERSION.SDK_INT >= 31) {
            getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Vibrator::class.java)
        }
        root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.gravity = Gravity.CENTER
        root.setBackgroundColor(Color.parseColor("#0B1418"))
        val pad = (resources.displayMetrics.widthPixels * 0.12f).toInt()
        root.setPadding(pad, pad / 2, pad, pad / 2)
        setContentView(root)
        val info = Ringing.current
        if (info == null) { finish(); return }
        show(info)
    }

    /** Draws the screen for [info] and (re)starts the buzz. */
    fun show(info: RingInfo) {
        Ringing.quieten(this)
        val dp = resources.displayMetrics.density
        val cream = Color.parseColor("#F2EAD0")
        root.removeAllViews()

        val time = TextView(this)
        time.text = DateFormat.getTimeFormat(this).format(Date())
        time.textSize = 34f
        time.setTextColor(cream)
        time.gravity = Gravity.CENTER
        root.addView(time)

        val sub = TextView(this)
        sub.text = if (info.smart) "Light sleep, a good moment to wake" else info.label
        sub.textSize = 13f
        sub.setTextColor(Color.parseColor("#B3F2EAD0"))
        sub.gravity = Gravity.CENTER
        sub.setPadding(0, 0, 0, (8 * dp).toInt())
        root.addView(sub)

        val wide = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (44 * dp).toInt())
        if (info.canOff) {
            val off = Button(this)
            off.text = "Hold to turn off"
            pill(off, filled = true)
            off.setOnClickListener { sub.text = "Press and hold to turn off" }
            off.setOnLongClickListener { Ringing.act(this, Ringing.OFF); true }
            root.addView(off, wide)
        } else {
            val note = TextView(this)
            note.text = "Solve it on your phone to turn off"
            note.textSize = 13f
            note.setTextColor(cream)
            note.gravity = Gravity.CENTER
            root.addView(note)
        }
        if (info.snoozeMin > 0) {
            val snz = Button(this)
            snz.text = "Snooze ${info.snoozeMin} min"
            pill(snz, filled = false)
            snz.setOnClickListener { Ringing.act(this, Ringing.SNOOZE) }
            val lp = LinearLayout.LayoutParams(wide)
            lp.topMargin = (6 * dp).toInt()
            root.addView(snz, lp)
        }

        gentle = info.gentle
        started = SystemClock.elapsedRealtime()
        handler.removeCallbacksAndMessages(null)
        handler.post(buzz)
    }

    /**
     * Draws a button as a rounded pill in Nightwise's colours. Without this, One UI Watch shows plain
     * Buttons as white boxes with unreadable text.
     */
    private fun pill(b: Button, filled: Boolean) {
        val dp = resources.displayMetrics.density
        val cream = Color.parseColor("#F2EAD0")
        val shape = android.graphics.drawable.GradientDrawable()
        shape.cornerRadius = 22 * dp
        if (filled) shape.setColor(cream)
        else {
            shape.setColor(Color.parseColor("#1F2C31"))
            shape.setStroke((1 * dp).toInt().coerceAtLeast(1), Color.parseColor("#66F2EAD0"))
        }
        val pressed = android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(Color.parseColor("#550B1418")), shape, null
        )
        b.background = pressed
        b.backgroundTintList = null
        b.stateListAnimator = null
        b.isAllCaps = false
        b.textSize = 15f
        b.setTextColor(if (filled) Color.parseColor("#0B1418") else cream)
        b.setPadding((12 * dp).toInt(), 0, (12 * dp).toInt(), 0)
    }

    /** A soft double tap every 2.5 s that grows longer and stronger over a minute (straight to full if not gentle). */
    private val buzz = object : Runnable {
        override fun run() {
            val t = SystemClock.elapsedRealtime() - started
            if (t > GIVE_UP_MS) { finishRing(); return }
            val f = if (gentle) (t.toFloat() / RAMP_MS).coerceIn(0f, 1f) else 1f
            val on = (120 + 380 * f).toLong()
            val amp = (60 + 195 * f).toInt().coerceIn(1, 255)
            val v = vibrator
            if (v != null) {
                val amps = if (v.hasAmplitudeControl()) intArrayOf(0, amp, 0, amp) else intArrayOf(0, 255, 0, 255)
                v.vibrate(VibrationEffect.createWaveform(longArrayOf(0L, on, 180L, on), amps, -1))
            }
            handler.postDelayed(this, 2_500L)
        }
    }

    fun finishRing() {
        handler.removeCallbacksAndMessages(null)
        vibrator?.cancel()
        finish()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        vibrator?.cancel()
        if (live?.get() === this) live = null
        super.onDestroy()
    }
}
