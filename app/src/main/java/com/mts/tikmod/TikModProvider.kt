package com.mts.tikmod

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.os.Binder
import android.os.Process
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import com.mts.tikmod.discovery.Discovery
import org.json.JSONObject

/**
 * Cross-process bridge between the hooked TikTok process and the TikMod app.
 * - get_prefs      -> every setting from [Prefs.SPECS]
 * - ping_active    -> marks the module as alive
 * - add_history    -> appends a finished download to the in-app history
 * - reset_discovery
 */
class TikModProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    private companion object {
        /** The only apps besides TikMod that may use this provider: the TikTok builds TikMod hooks. */
        val HOST_PACKAGES = com.mts.tikmod.utils.TikTokApps.ALL.toSet()
    }

    /**
     * The provider is exported so the hooked TikTok can reach it, which means any app could call it too (read
     * settings, start recordings, reset discovery). Only TikMod itself and TikTok are answered.
     */
    /** Play Store and Android itself may only ask one thing: whether TikTok updates are blocked. */
    private fun updateAskerAllowed(): Boolean {
        val uid = Binder.getCallingUid()
        if (uid == Process.SYSTEM_UID) return true
        val pkgs = runCatching { context?.packageManager?.getPackagesForUid(uid) }.getOrNull() ?: return false
        return "com.android.vending" in pkgs
    }

    private fun callerAllowed(): Boolean {
        val uid = Binder.getCallingUid()
        if (uid == Process.myUid()) return true
        // Debug builds only: `adb shell content call` plays TikTok's part, so the app can be tested on an emulator.
        if (BuildConfig.DEBUG && uid == 2000 /* shell */) return true
        // An app calling our provider is always visible to us, so this works under Android 11 package visibility.
        val pkgs = runCatching { context?.packageManager?.getPackagesForUid(uid) }.getOrNull() ?: return false
        return pkgs.any { it in HOST_PACKAGES }
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        return try {
            val ctx = context ?: return Bundle()
            if (method == "update_block" && updateAskerAllowed()) {
                return Bundle().apply {
                    putBoolean("block", Prefs.bool(ctx, Prefs.KEY_BLOCK_TT_UPDATES))
                    putStringArrayList("packages", ArrayList(com.mts.tikmod.utils.TikTokApps.ALL))
                }
            }
            if (!callerAllowed()) {
                com.mts.tikmod.utils.XLog.log("Provider: refused '$method' from uid ${Binder.getCallingUid()}")
                return Bundle()
            }
            val prefs = ctx.getSharedPreferences(Prefs.PREF_NAME, Context.MODE_PRIVATE)

            when (method) {
                "get_prefs" -> {
                    context?.let { c -> runCatching { Prefs.migrateFocusMaster(c) } }
                    Prefs.initDefaultsIfNeeded(ctx, doRefresh = false)
                    Prefs.snapshotBundle(prefs).apply {
                        putString(Prefs.EXTRA_IPC_TOKEN, Prefs.ipcToken(ctx))
                        val lastPing = prefs.getLong("last_active_ping", 0L)
                        putBoolean("module_active", (System.currentTimeMillis() - lastPing) < 24 * 60 * 60 * 1000L)
                    }
                }
                // TikTok's sign-in, only with consent: kept encrypted in TikMod (utils/SessionVault). Never handed back.
                "session_put" -> {
                    val ok = Prefs.bool(ctx, Prefs.KEY_LIVE_USE_SESSION) && Binder.getCallingUid() != Process.myUid() &&
                        !arg.isNullOrBlank() && com.mts.tikmod.utils.SessionVault.filter(arg)?.let { com.mts.tikmod.utils.SessionVault.put(ctx, it) } == true
                    Bundle().apply { putBoolean("success", ok) }
                }
                "ping_active" -> {
                    prefs.edit().putLong("last_active_ping", System.currentTimeMillis()).apply()
                    Bundle().apply { putBoolean("success", true) }
                }
                "add_history" -> {
                    val json = arg ?: extras?.getString("entry")
                    if (!json.isNullOrBlank()) {
                        runCatching { Prefs.appendHistory(prefs, JSONObject(json)) }
                    }
                    Bundle().apply { putBoolean("success", true) }
                }
                "add_live_history" -> {
                    if (!arg.isNullOrBlank() && prefs.getBoolean(Prefs.KEY_LIVE_HISTORY, true)) {
                        runCatching { Prefs.appendLiveHistory(prefs, JSONObject(arg)) }
                    }
                    Bundle().apply { putBoolean("success", true) }
                }
                // Stories: TikTok hands over what you watch / what auto-save channels post; TikMod downloads and keeps it.
                "add_story" -> {
                    if (!arg.isNullOrBlank()) runCatching { com.mts.tikmod.stories.StoryStore.add(ctx, JSONObject(arg)) }
                    Bundle().apply { putBoolean("success", true) }
                }
                "story_list" -> {
                    if (!arg.isNullOrBlank()) runCatching { com.mts.tikmod.stories.StoryStore.onAuthorList(ctx, JSONObject(arg)) }
                    Bundle().apply { putBoolean("success", true) }
                }
                "story_deleted" -> {
                    if (!arg.isNullOrBlank()) runCatching { com.mts.tikmod.stories.StoryStore.markDeleted(ctx, arg) }
                    Bundle().apply { putBoolean("success", true) }
                }
                // Watch history: each post the feed puts on screen.
                "add_watch" -> {
                    if (!arg.isNullOrBlank()) runCatching { com.mts.tikmod.history.WatchHistory.add(ctx, JSONObject(arg)) }
                    runCatching { com.mts.tikmod.report.TodayWidget.refresh(ctx) }
                    runCatching { com.mts.tikmod.report.WeeklyReport.maybeSend(ctx) }
                    Bundle().apply { putBoolean("success", true) }
                }
                "add_stat" -> {
                    val key = arg
                    if (key != null && key.startsWith("stat_")) Prefs.addStat(prefs, key, extras?.getInt("n", 1) ?: 1)
                    Bundle().apply { putBoolean("success", true) }
                }
                // LIVE recordings run in TikMod's own service, so they survive TikTok being closed/swiped away.
                "live_recording" -> {
                    val st = Prefs.readAutoLiveState(ctx)
                    val running = com.mts.tikmod.live.LiveWatchService.isRunning
                    val handles = ArrayList<String>()
                    if (running) st.keys().forEach { k -> if (st.optJSONObject(k)?.optString("status") == "recording") handles.add(k) }
                    Bundle().apply { putStringArrayList("handles", handles) }
                }
                // TikTok asked this account for a human check: TikMod's own LIVE lookups pause for 30 minutes.
                "verify_seen" -> {
                    val until = System.currentTimeMillis() + 30 * 60_000L
                    if (until - Prefs.liveQuietUntil(ctx) > 60_000L) {
                        Prefs.setString(ctx, Prefs.KEY_LIVE_QUIET_UNTIL, until.toString())
                        com.mts.tikmod.utils.XLog.log("Provider: TikTok asked for a human check — LIVE lookups paused for 30 min")
                    }
                    Bundle().apply { putBoolean("success", true) }
                }
                "start_live_record" -> {
                    val ok = runCatching {
                        androidx.core.content.ContextCompat.startForegroundService(ctx,
                            android.content.Intent(ctx, com.mts.tikmod.live.LiveWatchService::class.java)
                                .setAction(if (extras?.getBoolean("auto") == true) com.mts.tikmod.live.LiveWatchService.ACTION_FOUND
                                    else com.mts.tikmod.live.LiveWatchService.ACTION_RECORD).putExtras(extras ?: Bundle())
                                .putExtra(Prefs.EXTRA_IPC_TOKEN, Prefs.ipcToken(ctx)))
                    }.isSuccess
                    Bundle().apply { putBoolean("success", ok) }
                }
                "stop_live_record" -> {
                    runCatching {
                        ctx.startService(android.content.Intent(ctx, com.mts.tikmod.live.LiveWatchService::class.java)
                            .setAction(com.mts.tikmod.live.LiveWatchService.ACTION_STOP_REC)
                            .putExtra(com.mts.tikmod.live.LiveWatchService.EXTRA_HANDLE, arg)
                            .putExtra(Prefs.EXTRA_IPC_TOKEN, Prefs.ipcToken(ctx)))
                    }
                    Bundle().apply { putBoolean("success", true) }
                }
                // Live captions: the recognizer and the translator run in TikMod's own process.
                "captions_start" -> {
                    com.mts.tikmod.captions.CaptionService.command(ctx, com.mts.tikmod.captions.CaptionService.ACTION_START, extras)
                    Bundle().apply { putBoolean("success", true) }
                }
                "captions_ping" -> {
                    com.mts.tikmod.captions.CaptionService.command(ctx, com.mts.tikmod.captions.CaptionService.ACTION_PING, null)
                    Bundle().apply { putBoolean("running", com.mts.tikmod.captions.CaptionService.isRunning) }
                }
                "captions_source" -> {
                    com.mts.tikmod.captions.CaptionService.command(ctx, com.mts.tikmod.captions.CaptionService.ACTION_SOURCE, extras)
                    Bundle().apply { putBoolean("success", true) }
                }
                "captions_download" -> {
                    com.mts.tikmod.captions.CaptionService.command(ctx, com.mts.tikmod.captions.CaptionService.ACTION_DOWNLOAD, null)
                    Bundle().apply { putBoolean("success", true) }
                }
                // A caption setting changed from the quick menu on the stream.
                "caption_pref" -> {
                    val key = extras?.getString("key")
                    val allowed = setOf(Prefs.KEY_LIVE_CAPTIONS, Prefs.KEY_CAPTION_TARGET, Prefs.KEY_CAPTION_ORIGINAL,
                        Prefs.KEY_CAPTION_SIZE, Prefs.KEY_CAPTION_BG, Prefs.KEY_CAPTION_LINES, Prefs.KEY_CAPTION_OUTLINE, Prefs.KEY_CAPTION_ALWAYS, Prefs.KEY_RECORD_CHAT)
                    if (key != null && key in allowed) {
                        if (extras.containsKey("bool")) Prefs.setBool(ctx, key, extras.getBoolean("bool"))
                        else Prefs.setString(ctx, key, extras.getString("value").orEmpty())
                        com.mts.tikmod.captions.CaptionService.command(ctx, com.mts.tikmod.captions.CaptionService.ACTION_REFRESH, null)
                    }
                    Bundle().apply { putBoolean("success", key != null && key in allowed) }
                }
                // Focus mode: what it kept / hid on each feed page (shown live in the TikMod app).
                "focus_log" -> {
                    if (!arg.isNullOrBlank()) runCatching { com.mts.tikmod.focus.FocusLog.append(ctx, org.json.JSONArray(arg)) }
                    Bundle().apply { putBoolean("success", true) }
                }
                "focus_profile_put" -> {
                    if (!arg.isNullOrBlank()) runCatching { com.mts.tikmod.focus.FocusLog.saveProfile(ctx, arg) }
                    Bundle().apply { putBoolean("success", true) }
                }
                "focus_profile_get" -> Bundle().apply { putString("profile", com.mts.tikmod.focus.FocusLog.profileJson(ctx)) }
                "chat_lines" -> {
                    if (!arg.isNullOrBlank()) runCatching { com.mts.tikmod.utils.ChatLog.append(ctx, arg) }
                    Bundle().apply { putBoolean("success", true) }
                }
                "gift_assets" -> {
                    if (!arg.isNullOrBlank()) runCatching { com.mts.tikmod.utils.ChatLog.addAssets(ctx, arg) }
                    Bundle().apply { putBoolean("success", true) }
                }
                "captions_transcript" -> Bundle().apply { putString("text", com.mts.tikmod.captions.CaptionService.transcript()) }
                "captions_stop" -> {
                    com.mts.tikmod.captions.CaptionService.command(ctx, com.mts.tikmod.captions.CaptionService.ACTION_STOP, null)
                    Bundle().apply { putBoolean("success", true) }
                }
                // What the last TikTok start hooked and resolved (see ModuleManager.reportDiagnostics).
                "diag_report" -> {
                    if (!arg.isNullOrBlank()) runCatching { java.io.File(ctx.filesDir, com.mts.tikmod.utils.BugReport.DIAG_FILE).writeText(arg.take(64_000)) }
                    extras?.getString("health")?.let { h -> Thread({ com.mts.tikmod.guard.Health.onReport(ctx, h) }, "TikMod-Health").start() }
                    Bundle().apply { putBoolean("success", true) }
                }
                // The crash guard inside TikTok switched something off (or started looking for a crash's cause).
                "guard_event" -> {
                    if (!arg.isNullOrBlank()) com.mts.tikmod.guard.Health.onGuardEvents(ctx, arg)
                    Bundle().apply { putBoolean("success", true) }
                }
                // remote.json for TikTok's next start, plus a one-shot "give switched-off features another chance".
                "remote_config" -> Bundle().apply {
                    com.mts.tikmod.guard.RemoteConfig.cached(ctx)?.let { putString("json", it.toString()) }
                    putBoolean("guard_reset", com.mts.tikmod.guard.Health.takeGuardReset(ctx))
                }
                "reset_discovery" -> {
                    Discovery.resetCache(ctx)
                    Bundle().apply { putBoolean("success", true) }
                }
                else -> Bundle()
            }
        } catch (t: Throwable) {
            Bundle()
        }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
