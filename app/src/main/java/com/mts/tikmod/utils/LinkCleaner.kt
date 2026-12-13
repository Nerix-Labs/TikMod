package com.mts.tikmod.utils

/**
 * Strips tracking from TikTok links before they leave the app: `?_t=…&_r=1`, `sender_device`, `share_app_id`,
 * `u_code`, `utm_*`… Only the parameters a link needs to open are kept (none, for a video or profile link).
 * Short links (vm.tiktok.com/XXXX/) carry no parameters and pass unchanged.
 */
object LinkCleaner {
    private val LINK = Regex("""https?://(?:[a-z0-9-]+\.)*(?:tiktok\.com|tiktokv\.com|tiktokcdn\.com)/[^\s"'<>]*""", RegexOption.IGNORE_CASE)
    /** Parameters some links need to keep working (a LIVE event, a playlist, a sound…). */
    private val KEEP = setOf("lang", "item_id", "music_id", "room_id", "playlist_id", "mix_id")

    fun clean(text: String): String = LINK.replace(text) { m -> cleanUrl(m.value) }

    fun cleanUrl(url: String): String {
        val q = url.indexOf('?')
        if (q < 0) return url
        val hash = url.indexOf('#', q).let { if (it < 0) url.length else it }
        val base = url.substring(0, q)
        val kept = url.substring(q + 1, hash).split('&').filter { p ->
            p.substringBefore('=').lowercase() in KEEP
        }
        return base + (if (kept.isEmpty()) "" else "?" + kept.joinToString("&")) + url.substring(hash)
    }
}
