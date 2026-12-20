package com.nightwise.app

import android.graphics.Color
import android.os.Bundle
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/**
 * The privacy policy. Health Connect opens this screen when someone asks how Nightwise uses their sleep data,
 * and the app links to it from Journal → Privacy.
 */
class PrivacyActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (24 * resources.displayMetrics.density).toInt()
        val t = TextView(this)
        t.setTextColor(Color.parseColor("#E8EEE9"))
        t.textSize = 16f
        t.setLineSpacing(0f, 1.2f)
        t.setPadding(pad, pad, pad, pad)
        t.text = POLICY
        val s = ScrollView(this)
        s.setBackgroundColor(Color.parseColor("#0B1418"))
        s.addView(t)
        setContentView(s)
        ViewCompat.setOnApplyWindowInsetsListener(s) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            WindowInsetsCompat.CONSUMED
        }
    }

    companion object {
        const val POLICY = "Nightwise privacy policy\n\n" +
            "Nightwise keeps your sleep data on your phone. It has no accounts, no ads and no analytics, " +
            "and it never sends your data to the developer or anyone else. Its only use of the internet is checking for updates: " +
            "a copy installed from GitHub (not from Google Play) asks GitHub, at most twice a day, whether a newer version exists. " +
            "That request carries nothing about you or your sleep, and you can turn it off in Journal → Your data.\n\n" +
            "What Nightwise stores on your phone\n" +
            "• The nights you log or track: bed and wake times, time to fall asleep, wakings, morning ratings, energy check-ins, sleep notes and naps.\n" +
            "• Movement during tracked nights, from the phone's motion sensor.\n" +
            "• If you turn on \"Listen while I sleep\": a summary of the sounds heard (snoring, talking, coughs, movement) and, if you keep recordings, short audio clips of those moments. Sound is analysed on the phone. Clips are kept for your latest 14 tracked nights and you can delete them at any time.\n" +
            "• Your alarms, settings, commitments, experiments and questionnaire answers (including the sleep apnoea check).\n" +
            "• Files you import from Sleep Cycle.\n\n" +
            "Health Connect\n" +
            "If you allow it, Nightwise reads sleep sessions (including sleep stages and past data) from Health Connect, so it can learn your sleep need and body clock from apps such as Samsung Health. " +
            "If you allow heart rate, heart rate variability, blood oxygen and respiratory rate, Nightwise reads those readings from the hours you were asleep, to sharpen its sleep stages and to tell you in the morning how well you recovered. " +
            "If you turn on \"Save nights I track here\", nights recorded by Nightwise are written to Health Connect so your other apps can use them. If a watch or another app later saves the same night, Nightwise removes its own copy so the night isn't counted twice; it never changes or removes other apps' data. " +
            "Nightwise uses this data only to provide its sleep tracking, insights and planning, never for advertising, and doesn't transfer it to anyone. " +
            "You can change these permissions in Health Connect at any time.\n\n" +
            "Permissions\n" +
            "Notifications (alarms and reminders), exact alarms (so alarms ring on time), full-screen alarms (to show the alarm on the lock screen), " +
            "motion sensors and a foreground service (to track overnight), microphone (only if you turn on listening), starting after a restart (to keep alarms set), and internet (only to check GitHub for updates, on copies not installed from Google Play).\n\n" +
            "Backups and deleting your data\n" +
            "Nightwise keeps 14 daily backups on the phone. If Android's own phone backup is on, it includes your journal and settings but never the sound recordings. " +
            "You can export a backup file (Journal → Your data → Export backup file; a daily copy is also kept in Downloads › Nightwise), and delete everything with Journal → Your data → Delete everything, or by uninstalling the app.\n\n" +
            "Children\n" +
            "Nightwise is not directed at children under 13.\n\n" +
            "Not medical advice\n" +
            "Nightwise is a wellness tool. It doesn't diagnose or treat any condition.\n\n" +
            "Changes and contact\n" +
            "If this policy changes, the new version will be shown here and on the Google Play listing. " +
            "Questions: use the developer email address on Nightwise's Google Play listing."
    }
}
