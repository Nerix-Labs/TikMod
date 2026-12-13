package com.mts.tikmod.utils

import android.content.Context
import com.mts.tikmod.Prefs

/**
 * Runs in TikTok (only with the user's consent): hands TikTok's own sign-in for tiktok.com to TikMod's provider,
 * which keeps it encrypted (see [SessionVault]). Only when it changed, at most every 10 minutes.
 */
object SessionShare {
    @Volatile private var lastAt = 0L
    @Volatile private var lastHash = 0

    fun maybeShare(ctx: Context) {
        if (!Prefs.bool(ctx, Prefs.KEY_LIVE_USE_SESSION)) return
        val now = System.currentTimeMillis()
        if (now - lastAt < 10 * 60_000L) return
        lastAt = now
        Thread({
            runCatching {
                val raw = android.webkit.CookieManager.getInstance().getCookie("https://www.tiktok.com") ?: return@runCatching
                val cookie = SessionVault.filter(raw) ?: return@runCatching
                if (cookie.hashCode() == lastHash) return@runCatching
                val ok = ctx.contentResolver.call(android.net.Uri.parse(Prefs.PROVIDER_URI), "session_put", cookie, null)
                    ?.getBoolean("success") == true
                if (ok) { lastHash = cookie.hashCode(); XLog.log("Session: sign-in handed to TikMod (encrypted there)") }
            }.onFailure { XLog.log("Session: ${it.javaClass.simpleName}") }
        }, "TikMod-Session").start()
    }
}
