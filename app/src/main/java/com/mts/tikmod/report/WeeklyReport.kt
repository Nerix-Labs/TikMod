package com.mts.tikmod.report

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.mts.tikmod.MainActivity
import com.mts.tikmod.Prefs
import com.mts.tikmod.R
import com.mts.tikmod.utils.L

/**
 * Once a week, a notification with the week in TikTok: videos, time, favourite creators, downloads, ads removed.
 * No alarm or background job: it's checked when TikTok reports a watched video, so it comes the first time you
 * use TikTok after a week has passed.
 */
object WeeklyReport {
    private const val CHANNEL = "tikmod_weekly"
    private const val NOTIF_ID = 7500
    private const val WEEK = 7L * 24 * 3600_000
    private const val KEY_LAST = "weekly_report_last"
    private const val KEY_ADS_AT = "weekly_report_ads"

    fun maybeSend(ctx: Context) {
        if (!Prefs.bool(ctx, Prefs.KEY_WEEKLY_REPORT)) return
        val sp = ctx.getSharedPreferences("tikmod_report", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val last = sp.getLong(KEY_LAST, 0L)
        val ads = Prefs.readStat(ctx, Prefs.STAT_ADS_BLOCKED)
        if (last == 0L) { sp.edit().putLong(KEY_LAST, now).putLong(KEY_ADS_AT, ads).apply(); return }
        if (now - last < WEEK) return
        val adsBefore = sp.getLong(KEY_ADS_AT, ads)
        sp.edit().putLong(KEY_LAST, now).putLong(KEY_ADS_AT, ads).apply()
        send(ctx, Stats.since(ctx, now - WEEK), (ads - adsBefore).coerceAtLeast(0).toInt())
    }

    fun text(p: Period, ads: Int): String = buildString {
        val minutes = p.watchedMs / 60_000
        append(L.t(R.string.weekly_line_watch, p.videos, minutes / 60, minutes % 60))
        if (p.creators.isNotEmpty()) append('\n').append(L.t(R.string.weekly_line_top, p.creators.joinToString(", ") { "@${it.first}" }))
        if (p.downloads > 0) append('\n').append(L.t(R.string.weekly_line_downloads, p.downloads))
        if (ads > 0) append('\n').append(L.t(R.string.weekly_line_ads, ads))
    }

    fun send(ctx: Context, p: Period, ads: Int) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(
            NotificationChannel(CHANNEL, L.t(R.string.weekly_channel), NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(ctx, NOTIF_ID,
            Intent(ctx, MainActivity::class.java).putExtra("tab", "watch").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val body = text(p, ads)
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_focus_tile)
            .setContentTitle(L.t(R.string.weekly_title))
            .setContentText(body.lineSequence().first())
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(NOTIF_ID, n) }
    }
}
