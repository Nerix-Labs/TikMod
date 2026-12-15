package com.mts.tikmod.utils

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Minimal client for TikTok's public web endpoint that tells whether a user is live and, if so,
 * hands out the pull URLs. No login needed:
 *   GET https://www.tiktok.com/api-live/user/room/?aid=1988&uniqueId=<handle>&sourceType=54
 * data.user.status / data.liveRoom.status == 2 means live.
 * data.liveRoom.streamData.pull_data.stream_data is a JSON string: data.<quality>.main.flv
 */
object LiveApi {

    data class Room(
        val handle: String,
        val nickname: String,
        val live: Boolean,
        val roomId: String,
        val title: String,
        val viewers: Int,
        val avatar: String,
        /**
         * FLV pull URLs for recording, best first. The broadcaster's own stream first (what the TikTok app plays:
         * H.265, full resolution, about 10 s ahead), then TikTok's H.264 copy. The copy is re-encoded on TikTok's
         * servers, lags behind, and is not always the same picture (an effect or a placeholder can show in it
         * while the room itself looks clean).
         */
        val flvUrls: List<String>,
        /** HLS pull URLs, H.264 only: what TikMod's own player plays. */
        val hlsUrls: List<String> = emptyList(),
        /** FLV pull URLs, H.264 only (TikMod's own player can't read H.265 in FLV). */
        val playUrls: List<String> = flvUrls
    )

    private val QUALITY_ORDER = listOf("origin", "uhd_60", "uhd", "hd_60", "hd", "sd", "ld")

    /** Whether this phone can decode H.265 (every phone of the last years can; checked once). */
    private val hevcOk: Boolean by lazy {
        runCatching {
            android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).codecInfos
                .any { !it.isEncoder && it.supportedTypes.any { t -> t.equals("video/hevc", true) } }
        }.getOrDefault(false)
    }

    private val accountLookups = java.util.concurrent.ConcurrentHashMap<String, Long>()
    /** A channel is looked up with the user's own sign-in at most this often. */
    private const val ACCOUNT_LOOKUP_GAP_MS = 15 * 60_000L

    /**
     * The lookup everything in TikMod uses. Anonymous first: that's enough for every public account. The user's
     * TikTok sign-in (if they agreed to it) is added only when the anonymous answer can't be used (a private
     * account, or a LIVE whose stream is only given to followers), at most once per channel per 15 minutes, and
     * never while TikTok is asking this account to verify itself ([com.mts.tikmod.Prefs.liveQuietUntil]).
     *
     * Why: hundreds of web requests an hour carrying the account's cookie, from an app rather than a browser, are
     * what TikTok's risk control reacts to with "verify you're not a robot" on LIVE. Keeping the account out of
     * routine checks removes that cause; nothing here hides, answers or skips a check.
     */
    fun lookup(ctx: android.content.Context, handle: String, preferredQuality: String = "origin"): Room? {
        val anon = fetch(handle, preferredQuality, null)
        if (anon != null && !(anon.live && anon.flvUrls.isEmpty())) return anon
        val cookie = com.mts.tikmod.utils.SessionVault.get(ctx) ?: return anon
        val now = System.currentTimeMillis()
        if (now < com.mts.tikmod.Prefs.liveQuietUntil(ctx)) return anon
        val key = handle.trim().removePrefix("@").lowercase()
        if (now - (accountLookups[key] ?: 0L) < ACCOUNT_LOOKUP_GAP_MS) return anon
        accountLookups[key] = now
        return runCatching { fetch(handle, preferredQuality, cookie) }.getOrNull() ?: anon
    }

    /** Throws on network/HTTP errors; returns null if the user doesn't exist. */
    /** [cookie]: the user's own TikTok sign-in (with consent): then private accounts the user follows show their LIVE too. */
    fun fetch(handle: String, preferredQuality: String = "origin", cookie: String? = null): Room? {
        val clean = handle.trim().removePrefix("@")
        val url = "https://www.tiktok.com/api-live/user/room/?aid=1988&uniqueId=${URLEncoder.encode(clean, "UTF-8")}&sourceType=54"
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 15_000
        conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36")
        conn.setRequestProperty("Accept", "application/json")
        conn.setRequestProperty("Referer", "https://www.tiktok.com/@$clean/live")
        if (!cookie.isNullOrBlank()) conn.setRequestProperty("Cookie", cookie)
        try {
            if (conn.responseCode !in 200..299) throw IllegalStateException("HTTP ${conn.responseCode}")
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            // A check page instead of JSON means "slow down": the caller backs off.
            if (!body.trimStart().startsWith("{")) throw IllegalStateException("not JSON (rate limited?)")
            val data = JSONObject(body).optJSONObject("data") ?: return null
            val user = data.optJSONObject("user") ?: return null
            val room = data.optJSONObject("liveRoom")
            val live = user.optInt("status") == 2 || room?.optInt("status") == 2
            val h264 = if (live) streamUrls(room?.optJSONObject("streamData"), preferredQuality) else emptyList()
            // "ao" (audio only, captions) needs no picture: the H.264 list is enough there.
            val source = if (live && hevcOk && preferredQuality != "ao") streamUrls(room?.optJSONObject("hevcStreamData"), preferredQuality) else emptyList()
            val urls = (source + h264).distinct()
            val hls = if (live) streamUrls(room?.optJSONObject("streamData"), preferredQuality, "hls") else emptyList()
            return Room(
                handle = user.optString("uniqueId", clean),
                nickname = user.optString("nickname", clean),
                live = live,
                roomId = user.optString("roomId"),
                title = room?.optString("title").orEmpty(),
                viewers = room?.optJSONObject("liveRoomStats")?.optInt("userCount") ?: 0,
                avatar = user.optString("avatarThumb"),
                flvUrls = urls,
                hlsUrls = hls,
                playUrls = h264
            )
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    /** [stream]: the room's streamData (H.264) or hevcStreamData (H.265; its "ao" entry is H.264 audio). */
    private fun streamUrls(stream: JSONObject?, preferred: String, kind: String = "flv"): List<String> {
        val raw = stream?.optJSONObject("pull_data")?.optString("stream_data").orEmpty()
        if (raw.isBlank()) return emptyList()
        val qualities = runCatching { JSONObject(raw).optJSONObject("data") }.getOrNull() ?: return emptyList()
        val start = QUALITY_ORDER.indexOf(preferred).let { if (it < 0) QUALITY_ORDER.indexOf(preferred.removeSuffix("_60")) else it }.coerceAtLeast(0)
        // Preferred quality first, then the next higher ones up to the broadcaster's own stream ("origin"), and only
        // then lower ones: a missing quality never quietly turns into a worse recording.
        // "ao" is the audio-only variant some streams have (captions): then the lightest video.
        val order = if (preferred == "ao") listOf("ao") + QUALITY_ORDER.reversed()
        else listOf(QUALITY_ORDER[start]) + (start - 1 downTo 0).map { QUALITY_ORDER[it] } + QUALITY_ORDER.drop(start + 1)
        return order.mapNotNull { q -> qualities.optJSONObject(q)?.optJSONObject("main")?.optString(kind)?.takeIf { it.startsWith("http") } }
            .distinct()
    }
}
