package com.mts.tikmod.report

import android.content.Context
import com.mts.tikmod.Prefs
import com.mts.tikmod.history.WatchHistory

/** What a period looked like, from TikMod's own records (nothing is asked from TikTok). */
data class Period(
    val videos: Int,
    val watchedMs: Long,
    val downloads: Int,
    val creators: List<Pair<String, Int>>,
)

object Stats {
    fun since(ctx: Context, from: Long): Period {
        val watched = WatchHistory.list(ctx).filter { it.optLong("time") >= from }
        val top = watched.map { it.optString("handle") }.filter { it.isNotBlank() }
            .groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(3).map { it.key to it.value }
        return Period(
            videos = watched.sumOf { it.optInt("count", 1).coerceAtLeast(1) },
            watchedMs = watched.sumOf { it.optLong("watched") },
            downloads = Prefs.readHistory(ctx).count { it.optLong("time") >= from },
            creators = top,
        )
    }

    fun startOfToday(): Long = java.util.Calendar.getInstance().apply {
        set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0)
        set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
    }.timeInMillis
}
