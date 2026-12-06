package com.yingsheng.hayloufun.hr.pulse

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import com.yingsheng.hayloufun.hr.MainActivity
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * Native on-device Morning Readiness briefing notification for VeloPulse.
 * Zero cloud / zero background polling — fires at most once per calendar day
 * when today's Sleep + Recovery scores are synced (or on-demand via Preview).
 */
object PulseNotificationHelper {
    private const val CHANNEL_ID = "velopulse_readiness"
    private const val NOTIF_ID = 7401

    private fun ensureChannel(ctx: Context): NotificationManager? {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return null
        if (Build.VERSION.SDK_INT >= 26) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "VeloPulse Morning Readiness",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Daily Sleep, Recovery, RHR, HRV, and Strain Target summary"
            }
            nm.createNotificationChannel(ch)
        }
        return nm
    }

    fun hasNotificationPermission(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < 33) return true
        return ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }

    fun maybePostMorningBriefing(ctx: Context, store: PulseStore, latest: PulseDailyScore, forcePreview: Boolean = false): Boolean {
        if (!forcePreview && !store.isMorningBriefingEnabled()) return false
        if (!hasNotificationPermission(ctx)) return false

        val todayIso = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)
        if (!forcePreview) {
            if (latest.dateIso != todayIso) return false
            if (latest.recoveryScore == null || latest.sleepTotalMin == null) return false
            if (store.getLastBriefingDate() == todayIso) return false
        }

        val nm = ensureChannel(ctx) ?: return false
        val rec = latest.recoveryScore
        val zone = when {
            rec == null -> "Calibrating"
            rec >= 67 -> "Green"
            rec >= 34 -> "Yellow"
            else -> "Red"
        }
        val title = if (rec != null) "VeloPulse · Recovery $rec% ($zone)" else "VeloPulse · Morning Readiness"
        val slp = latest.sleepTotalMin?.let { "${it / 60}h ${it % 60}m (${latest.sleepScore ?: "--"}%)" } ?: "--"
        val rhr = latest.rhrBpm?.let { "$it bpm" } ?: "--"
        val hrv = latest.hrvMs?.let { "${it}ms" } ?: "--"
        val alertSuffix = if (latest.healthAlerts.isNotEmpty()) {
            "\n⚠ ${latest.healthAlerts.size} vital(s) outside 30-night range"
        } else ""
        val body = "Sleep $slp · RHR $rhr · HRV $hrv\nTarget Strain: ${latest.strainTargetLowPct}–${latest.strainTargetHighPct}%$alertSuffix"

        val openIntent = Intent(ctx, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(MainActivity.EXTRA_OPEN_TAB, 3)
        }
        val pi = PendingIntent.getActivity(
            ctx, NOTIF_ID, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(ctx, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(ctx)
        }

        val notif = builder
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle(title)
            .setContentText("Sleep $slp · RHR $rhr · Target ${latest.strainTargetLowPct}–${latest.strainTargetHighPct}%")
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()

        nm.notify(NOTIF_ID, notif)
        if (!forcePreview) store.setLastBriefingDate(todayIso)
        return true
    }
}
