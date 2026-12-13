package com.mts.tikmod.guard

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.mts.tikmod.MainActivity
import com.mts.tikmod.R
import com.mts.tikmod.model.HookStatus
import com.mts.tikmod.utils.L
import com.mts.tikmod.utils.XLog
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * TikMod's side of the health report: what the last TikTok start installed (per feature: ok / partial / failed /
 * off / left out), what the crash guard did, and whether the TikTok build is one the team verified.
 *
 * When TikTok updates itself and features stop finding their targets, the user hears it from TikMod — once per
 * TikTok + TikMod pair, with the names of the features — instead of finding out from a feature that silently
 * does nothing.
 */
object Health {
    private const val FILE = "health.json"
    private const val PREFS = "tikmod_health"
    private const val CHANNEL = "tikmod_health"
    private const val NOTIF_ID = 7300

    fun latest(ctx: Context): JSONObject? = runCatching {
        File(ctx.filesDir, FILE).takeIf { it.exists() }?.let { JSONObject(it.readText()) }
    }.getOrNull()

    fun hooks(report: JSONObject?): List<JSONObject> {
        val a = report?.optJSONArray("hooks") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
    }

    /** Features that should work but don't (fully). Off-in-settings and left-out ones aren't problems. */
    fun problems(report: JSONObject?): List<JSONObject> =
        hooks(report).filter { it.optString("state") == HookStatus.FAILED || it.optString("state") == HookStatus.PARTIAL }

    fun leftOut(report: JSONObject?): List<JSONObject> = hooks(report).filter { it.optString("state") == HookStatus.DISABLED }

    /** A report from TikTok's main process (see ModuleManager.reportDiagnostics). */
    fun onReport(ctx: Context, json: String?) {
        if (json.isNullOrBlank()) return
        runCatching {
            val report = JSONObject(json)
            File(ctx.filesDir, FILE).writeText(report.toString())
            val code = report.optLong("code")
            val pair = "$code:${report.optInt("tikmod")}"
            val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val problems = problems(report)
            // A TikTok build TikMod hasn't seen in the config yet: fetch the newest one (it may already have hints).
            Thread({ runCatching { RemoteConfig.refresh(ctx, force = RemoteConfig.isVerified(RemoteConfig.cached(ctx), code) != true) } }, "TikMod-Remote").start()
            if (problems.isEmpty()) { sp.edit().remove("notified").apply(); cancel(ctx); return }
            if (sp.getString("notified", "") == pair) return
            sp.edit().putString("notified", pair).apply()
            val names = problems.map { featureName(it.optString("id"), it.optString("name")) }
            notify(ctx, NOTIF_ID, L.t(R.string.health_notif_title, report.optString("tiktok")),
                L.t(R.string.health_notif_text, names.joinToString(", ")))
        }.onFailure { XLog.log("Health: report failed: ${it.message}") }
    }

    /** What the crash guard did inside TikTok. */
    fun onGuardEvents(ctx: Context, json: String?) {
        if (json.isNullOrBlank()) return
        runCatching {
            val arr = JSONArray(json)
            for (i in 0 until arr.length()) {
                val e = arr.optJSONObject(i) ?: continue
                val hook = e.optString("hook")
                when (e.optString("type")) {
                    GuardPolicy.EV_DISABLED -> notify(ctx, NOTIF_ID + 1 + (hook.hashCode() and 0x3F), L.t(R.string.guard_disabled_title, featureName(hook, hook)), L.t(R.string.guard_disabled_text))
                    GuardPolicy.EV_SAFE_MODE -> notify(ctx, NOTIF_ID + 100, L.t(R.string.guard_safe_title), L.t(R.string.guard_safe_text))
                    GuardPolicy.EV_EXTERNAL -> notify(ctx, NOTIF_ID + 101, L.t(R.string.guard_external_title), L.t(R.string.guard_external_text))
                    GuardPolicy.EV_RECOVERED -> XLog.log("Guard: recovered without a culprit")
                }
                appendEvent(ctx, e)
            }
        }.onFailure { XLog.log("Health: guard events failed: ${it.message}") }
    }

    fun events(ctx: Context): List<JSONObject> = runCatching {
        val a = JSONArray(ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("events", "[]"))
        (0 until a.length()).mapNotNull { a.optJSONObject(it) }
    }.getOrDefault(emptyList())

    private fun appendEvent(ctx: Context, e: JSONObject) {
        val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val a = runCatching { JSONArray(sp.getString("events", "[]")) }.getOrDefault(JSONArray())
        a.put(JSONObject(e.toString()).put("at", System.currentTimeMillis()))
        while (a.length() > 20) a.remove(0)
        sp.edit().putString("events", a.toString()).apply()
    }

    // ------------------------------------------------------------------ give switched-off features another chance

    /** Asked from the Health screen; TikTok picks it up on its next start (through the provider). */
    fun requestGuardReset(ctx: Context) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("guard_reset", true).apply()
    }

    /** Read once by TikTok. */
    fun takeGuardReset(ctx: Context): Boolean {
        val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val v = sp.getBoolean("guard_reset", false)
        if (v) sp.edit().putBoolean("guard_reset", false).apply()
        return v
    }

    // ------------------------------------------------------------------ names

    /** The feature's name in the app's language (hooks report an English name). */
    fun featureName(id: String, fallback: String): String = when (id) {
        "SharePanelInjector" -> L.t(R.string.hk_share_panel)
        "ShareInterceptHook" -> L.t(R.string.hk_smart_share)
        "SettingsHook" -> L.t(R.string.hk_settings_entry)
        "DownloadHook" -> L.t(R.string.hk_download)
        "AntiRecallHook" -> L.t(R.string.hk_anti_recall)
        "AdsHook" -> L.t(R.string.hk_ads)
        "ChatPrivacyHook" -> L.t(R.string.hk_chat_privacy)
        "PresenceHook" -> L.t(R.string.hk_presence)
        "StoryHook" -> L.t(R.string.hk_stories)
        "WatchHistoryHook" -> L.t(R.string.hk_watch_history)
        "LiveCaptionHook" -> L.t(R.string.hk_live_captions)
        "LiveChatHook" -> L.t(R.string.hk_live_chat)
        "TweaksHook" -> L.t(R.string.hk_tweaks)
        "RegionHook" -> L.t(R.string.hk_region)
        "VideoControlHook" -> L.t(R.string.hk_video_control)
        "FocusHook" -> L.t(R.string.hk_focus)
        "PlayerHook" -> L.t(R.string.hk_player)
        "PrivacyGuardHook" -> L.t(R.string.hk_privacy_guard)
        else -> fallback.ifBlank { id }
    }

    // ------------------------------------------------------------------ notification

    private fun notify(ctx: Context, id: Int, title: String, text: String) {
        runCatching {
            if (!NotificationManagerCompat.from(ctx).areNotificationsEnabled()) return
            val nm = ctx.getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(NotificationChannel(CHANNEL, L.t(R.string.channel_health), NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = L.t(R.string.channel_health_desc)
                })
            }
            val open = PendingIntent.getActivity(ctx, NOTIF_ID,
                Intent(ctx, MainActivity::class.java).putExtra("tab", "health").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            nm.notify(id, NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_warning)
                .setContentTitle(title).setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(open).setAutoCancel(true).build())
        }.onFailure { XLog.log("Health: notify failed: ${it.message}") }
    }

    private fun cancel(ctx: Context) = runCatching { ctx.getSystemService(NotificationManager::class.java).cancel(NOTIF_ID) }
}
