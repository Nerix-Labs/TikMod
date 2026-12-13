package com.mts.tikmod.guard

import android.content.Context
import com.mts.tikmod.BuildConfig
import com.mts.tikmod.utils.XLog
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * `remote.json` in the repository: what's known about each TikTok build, so TikMod adapts to a new TikTok without a
 * new APK.
 *
 *     {
 *       "schema": 1, "updated": "2026-12-13",
 *       "verified": [ { "code": 2024801040, "name": "48.1.4" } ],
 *       "hints":   { "2024801040": { "im.message": ["X.0DaS"] }, "*": { … } },
 *       "disable": { "2024900000-2024999999": ["RegionHook"] }
 *     }
 *
 * Keys are a TikTok version code, a range "from-to", or "*". A hint is only a first guess: the Resolver still checks
 * every class / method it names against the target's structure before using it, so a wrong or tampered hint can't
 * break anything — it is simply skipped and the normal search runs. "disable" leaves hooks out before they can crash
 * a TikTok build that is known to break them.
 *
 * Fetched by the TikMod app (once a day, with the update check), handed to TikTok through the provider and cached in
 * TikTok's files dir for its next start.
 */
object RemoteConfig {
    private const val URL_MAIN = "https://raw.githubusercontent.com/Nerix-Labs/TikMod/main/remote.json"
    private const val FILE = "remote.json"
    private const val MAX_AGE = 12 * 60 * 60 * 1000L

    // ------------------------------------------------------------------ parsing (both processes)

    private fun matches(key: String, code: Long): Boolean {
        if (key == "*") return true
        key.toLongOrNull()?.let { return it == code }
        val parts = key.split('-')
        if (parts.size == 2) {
            val a = parts[0].trim().toLongOrNull() ?: return false
            val b = parts[1].trim().toLongOrNull() ?: return false
            return code in a..b
        }
        return false
    }

    /** Hook ids the config switches off for TikTok build [code]. */
    fun disabledFor(json: JSONObject?, code: Long): Set<String> {
        val d = json?.optJSONObject("disable") ?: return emptySet()
        val out = HashSet<String>()
        d.keys().forEach { k -> if (matches(k, code)) d.optJSONArray(k)?.let { a -> for (i in 0 until a.length()) out += a.optString(i) } }
        return out.filter { it.isNotBlank() }.toSet()
    }

    /** Resolver hints for TikTok build [code]: target key -> candidate names (exact build first, then ranges, then "*"). */
    fun hintsFor(json: JSONObject?, code: Long): Map<String, List<String>> {
        val h = json?.optJSONObject("hints") ?: return emptyMap()
        val keys = h.keys().asSequence().filter { matches(it, code) }
            .sortedBy { if (it == "*") 2 else if (it.contains('-')) 1 else 0 }.toList()
        val out = LinkedHashMap<String, MutableList<String>>()
        for (k in keys) {
            val o = h.optJSONObject(k) ?: continue
            o.keys().forEach { target ->
                val v = o.opt(target)
                val list = out.getOrPut(target) { ArrayList() }
                when (v) {
                    is JSONArray -> for (i in 0 until v.length()) v.optString(i).takeIf { it.isNotBlank() && it !in list }?.let { list += it }
                    is String -> if (v.isNotBlank() && v !in list) list += v
                }
            }
        }
        return out
    }

    /** Is TikTok build [code] one the TikMod team checked (null = no config yet). */
    fun isVerified(json: JSONObject?, code: Long): Boolean? {
        val v = json?.optJSONArray("verified") ?: return null
        return (0 until v.length()).any { v.optJSONObject(it)?.optLong("code") == code }
    }

    fun verifiedNames(json: JSONObject?): List<String> {
        val v = json?.optJSONArray("verified") ?: return emptyList()
        return (0 until v.length()).mapNotNull { v.optJSONObject(it)?.optString("name")?.takeIf { n -> n.isNotBlank() } }
    }

    // ------------------------------------------------------------------ TikMod app

    fun cached(ctx: Context): JSONObject? = runCatching {
        val f = File(ctx.filesDir, FILE)
        if (f.exists()) JSONObject(f.readText()) else null
    }.getOrNull()

    /** Downloads the config when it's older than 12 h (or [force]). Never throws. */
    fun refresh(ctx: Context, force: Boolean = false): JSONObject? {
        val f = File(ctx.filesDir, FILE)
        if (!force && f.exists() && System.currentTimeMillis() - f.lastModified() < MAX_AGE) return cached(ctx)
        return runCatching {
            val conn = URL(URL_MAIN).openConnection() as HttpURLConnection
            conn.connectTimeout = 15_000; conn.readTimeout = 15_000; conn.useCaches = false
            conn.setRequestProperty("User-Agent", "TikMod/${BuildConfig.VERSION_NAME}")
            try {
                if (conn.responseCode !in 200..299) error("HTTP ${conn.responseCode}")
                val text = conn.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(text)
                if (json.optInt("schema") < 1) error("bad schema")
                val tmp = File(ctx.filesDir, "$FILE.tmp")
                tmp.writeText(json.toString())
                tmp.renameTo(f)
                XLog.log("RemoteConfig: updated (${json.optString("updated")})")
                json
            } finally { runCatching { conn.disconnect() } }
        }.onFailure { XLog.log("RemoteConfig: fetch failed: ${it.message}") }.getOrNull() ?: cached(ctx)
    }
}
