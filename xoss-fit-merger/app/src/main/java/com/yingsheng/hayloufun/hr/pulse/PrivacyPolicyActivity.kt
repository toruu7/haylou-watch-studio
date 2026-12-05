package com.yingsheng.hayloufun.hr.pulse

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Required by Android Health Connect (API 33 & 34+) to explain local-only biometric usage.
 */
class PrivacyPolicyActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dp = resources.displayMetrics.density
        val pad = (24 * dp).toInt()

        val root = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#08090C"))
            setPadding(pad, (48 * dp).toInt(), pad, pad)
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        val title = TextView(this).apply {
            text = "XOSS + Pulse · Local Privacy"
            setTextColor(Color.WHITE)
            textSize = 22f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
        }
        val body = TextView(this).apply {
            text = "\n100% On-Device Biometrics\n\n" +
                "XOSS FIT Merger reads your Heart Rate, Resting Heart Rate, HRV, Sleep, SpO2, " +
                "Steps, and Exercise Sessions from Android Health Connect strictly to calculate " +
                "your local Sleep, Recovery, Strain, Energy Bank, Health Monitor, and Journal " +
                "correlations on your phone.\n\n" +
                "• No cloud account or remote analytics server is used for Pulse biometrics.\n" +
                "• When you merge a XOSS bike computer ride with Watch 4S heart rate, the app " +
                "can optionally write that cycling workout back into Health Connect.\n" +
                "• You can revoke any Health Connect permission at any time in Android Settings."
            setTextColor(Color.parseColor("#B8C0CC"))
            textSize = 14.5f
            setLineSpacing(4 * dp, 1.15f)
        }
        val btnClose = TextView(this).apply {
            text = "Close"
            setTextColor(Color.WHITE)
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#1C2029"))
            setPadding(0, (14 * dp).toInt(), 0, (14 * dp).toInt())
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.topMargin = (24 * dp).toInt()
            layoutParams = lp
            setOnClickListener { finish() }
        }

        col.addView(title)
        col.addView(body)
        col.addView(btnClose)
        root.addView(col)
        setContentView(root)
    }
}
