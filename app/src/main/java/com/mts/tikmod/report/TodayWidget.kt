package com.mts.tikmod.report

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.mts.tikmod.MainActivity
import com.mts.tikmod.R
import com.mts.tikmod.utils.L

/** Home-screen widget: today in TikTok (videos, minutes, downloads). Tap opens the watch history. */
class TodayWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) = render(ctx, mgr, ids)

    companion object {
        @Volatile private var lastRefresh = 0L

        /** Called when TikTok reports a watched video: at most once a minute. */
        fun refresh(ctx: Context, force: Boolean = false) {
            val now = System.currentTimeMillis()
            if (!force && now - lastRefresh < 60_000) return
            lastRefresh = now
            val mgr = AppWidgetManager.getInstance(ctx) ?: return
            val ids = runCatching { mgr.getAppWidgetIds(ComponentName(ctx, TodayWidget::class.java)) }.getOrNull() ?: return
            if (ids.isNotEmpty()) render(ctx, mgr, ids)
        }

        private fun render(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
            val p = runCatching { Stats.since(ctx, Stats.startOfToday()) }.getOrNull() ?: Period(0, 0, 0, emptyList())
            val open = PendingIntent.getActivity(ctx, 7600,
                Intent(ctx, MainActivity::class.java).putExtra("tab", "watch").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            for (id in ids) {
                val v = RemoteViews(ctx.packageName, R.layout.widget_today)
                v.setTextViewText(R.id.w_title, L.t(R.string.widget_title))
                v.setTextViewText(R.id.w_videos, p.videos.toString())
                v.setTextViewText(R.id.w_minutes, (p.watchedMs / 60_000).toString())
                v.setTextViewText(R.id.w_downloads, p.downloads.toString())
                v.setTextViewText(R.id.w_videos_label, L.t(R.string.widget_videos))
                v.setTextViewText(R.id.w_minutes_label, L.t(R.string.widget_minutes))
                v.setTextViewText(R.id.w_downloads_label, L.t(R.string.widget_downloads))
                v.setOnClickPendingIntent(R.id.w_root, open)
                runCatching { mgr.updateAppWidget(id, v) }
            }
        }
    }
}
