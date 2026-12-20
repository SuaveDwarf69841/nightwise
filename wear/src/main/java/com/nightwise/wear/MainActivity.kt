package com.nightwise.wear

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity

/** The only other screen: says what the watch app does. Asks for notifications, which the ringing screen needs. */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dp = resources.displayMetrics.density
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.gravity = Gravity.CENTER
        root.setBackgroundColor(Color.parseColor("#0B1418"))
        val pad = (resources.displayMetrics.widthPixels * 0.14f).toInt()
        root.setPadding(pad, pad, pad, pad)

        val moon = ImageView(this)
        moon.setImageResource(R.drawable.ic_moon)
        moon.setColorFilter(Color.parseColor("#F2EAD0"))
        root.addView(moon, LinearLayout.LayoutParams((28 * dp).toInt(), (28 * dp).toInt()))

        val text = TextView(this)
        text.text = "Your watch buzzes when your Nightwise alarm rings, and gently at lights-out if you turn that on in the phone app."
        text.textSize = 14f
        text.setTextColor(Color.parseColor("#F2EAD0"))
        text.gravity = Gravity.CENTER
        text.setPadding(0, (8 * dp).toInt(), 0, 0)
        root.addView(text)
        setContentView(root)

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
    }
}
