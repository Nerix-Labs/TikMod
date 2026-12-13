package com.mts.tikmod.utils

import android.content.Context
import java.io.File

/**
 * Posts already shown in the feed, kept in TikTok's own files (the last [MAX] ids). "Skip what I've seen" drops a
 * post TikTok recommends again only when it was seen in an *earlier* TikTok session: pages of the current session
 * are handed out several times, and dropping the post on screen would make the feed jump.
 */
object SeenStore {
    private const val FILE = "tikmod_seen.txt"
    private const val MAX = 5000
    private val lock = Any()
    @Volatile private var earlier: Set<String>? = null
    private val now = LinkedHashSet<String>()
    private var pending = 0

    private fun file(ctx: Context) = File(ctx.filesDir, FILE)

    private fun load(ctx: Context): Set<String> = earlier ?: synchronized(lock) {
        earlier ?: runCatching { file(ctx).readLines().filter { it.isNotBlank() }.toHashSet() }.getOrDefault(HashSet()).also { earlier = it }
    }

    fun seenBefore(ctx: Context, aid: String): Boolean = aid.isNotBlank() && aid in load(ctx)

    fun add(ctx: Context, aid: String) {
        if (aid.isBlank()) return
        load(ctx)
        synchronized(lock) {
            if (!now.add(aid)) return
            if (++pending >= 10) flush(ctx)
        }
    }

    fun flush(ctx: Context) = synchronized(lock) {
        if (pending == 0) return@synchronized
        pending = 0
        runCatching {
            val all = LinkedHashSet<String>()
            runCatching { file(ctx).readLines().filterTo(all) { it.isNotBlank() } }
            all.addAll(now)
            val keep = all.toList().takeLast(MAX)
            val tmp = File(ctx.filesDir, "$FILE.tmp")
            tmp.writeText(keep.joinToString("\n"))
            tmp.renameTo(file(ctx))
        }
    }
}
