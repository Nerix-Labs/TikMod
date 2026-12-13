package com.mts.tikmod.guard

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.mts.tikmod.Prefs
import com.mts.tikmod.utils.XLog
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Crash guard, inside TikTok. Makes sure no TikTok or TikMod update can leave TikTok crashing on start:
 *
 *  - every start is recorded in TikTok's files dir, before any hook goes in; a start that keeps TikTok up with a
 *    screen on for 20 s is marked healthy;
 *  - a crash handler records why TikTok died and which TikMod hook (if any) was on the stack;
 *  - a crash in one of TikMod's own background threads is swallowed: TikTok keeps running;
 *  - [GuardPolicy] turns that history into hooks to leave out, finding an unattributed culprit by bisection;
 *  - the remote config (fetched by the TikMod app from GitHub) can switch a hook off for a TikTok version that is
 *    known to break it, before any user hits the crash.
 * What the guard did is handed to the TikMod app, which shows it as a notification and on the Health screen.
 */
object Guard {
    private const val FILE = "tikmod_guard.json"
    private const val REMOTE_FILE = "tikmod_remote.json"

    @Volatile private var dir: File? = null
    @Volatile private var policy: GuardPolicy = GuardPolicy()
    @Volatile private var main = false
    @Volatile private var hostVersionCode = 0L
    @Volatile private var remote: JSONObject? = null
    @Volatile private var started = false
    @Volatile private var healthyScheduled = false
    private val lock = Any()

    /** Hook ids that the remote config switches off for this TikTok build. */
    @Volatile private var remoteOff: Set<String> = emptySet()

    val tiktokVersionCode: Long get() = hostVersionCode

    /**
     * [dataDir] is TikTok's data dir (known before its Application exists); [isMainProcess]: only the main process
     * keeps the start history (TikTok's other processes only follow the decisions).
     */
    fun init(dataDir: String?, versionCode: Long, isMainProcess: Boolean, hookIds: List<String>) {
        if (started) return
        started = true
        main = isMainProcess
        hostVersionCode = versionCode
        dir = dataDir?.let { File(it, "files") }
        runCatching {
            synchronized(lock) {
                policy = GuardPolicy(read(FILE) ?: JSONObject())
                if (main) {
                    policy.onStart("$versionCode:${com.mts.tikmod.BuildConfig.VERSION_CODE}", hookIds, System.currentTimeMillis())
                    save()
                }
            }
            remote = read(REMOTE_FILE)
            remoteOff = RemoteConfig.disabledFor(remote, versionCode)
            val off = policy.disabled().keys + remoteOff
            if (off.isNotEmpty() || policy.bisecting) {
                XLog.log("Guard: left out $off${if (policy.bisecting) " — bisecting, suspects ${policy.suspects()}, on this start ${policy.trial()}" else ""}")
            }
        }.onFailure { XLog.log("Guard init failed: ${it.message}") }
        if (main) installHandler()
    }

    fun allowed(id: String): Boolean = id !in remoteOff && runCatching { policy.allowed(id) }.getOrDefault(true)

    /** Why [id] is left out: "crash", "bisect", "remote", or null when it isn't. */
    fun reason(id: String): String? = when {
        id in remoteOff -> "remote"
        else -> policy.disabled()[id] ?: if (!policy.allowed(id)) "bisect" else null
    }

    /** Resolver hints the remote config has for this TikTok build. */
    fun remoteHints(): Map<String, List<String>> = RemoteConfig.hintsFor(remote, hostVersionCode)

    /** A TikTok screen came up: this start can now be judged, and is healthy if it lasts. */
    fun onUi() {
        if (!main || healthyScheduled) return
        healthyScheduled = true
        synchronized(lock) { policy.markUi(); save() }
        installHandler() // TikTok sets its own crash handler during startup; ours goes back on top of it.
        Handler(Looper.getMainLooper()).postDelayed({
            synchronized(lock) { policy.markHealthy(); save() }
            XLog.log("Guard: start marked healthy")
        }, GuardPolicy.HEALTHY_MS)
    }

    /** New remote config from the TikMod app: kept for the next start (hooks are already in for this one). */
    fun storeRemote(json: String?) {
        if (json.isNullOrBlank()) return
        runCatching {
            val o = JSONObject(json)
            if (o.optInt("schema") < 1) return
            if (read(REMOTE_FILE)?.toString() == o.toString()) return
            write(REMOTE_FILE, o.toString())
            XLog.log("Guard: remote config ${o.optString("updated")} stored for the next start")
        }
    }

    /** Events (hook switched off, safe mode…) for the TikMod app; sent once. */
    fun takeEvents(): List<JSONObject> = synchronized(lock) { policy.takeEvents().also { if (it.isNotEmpty()) save() } }

    fun snapshot(): JSONObject = JSONObject().apply {
        put("disabled", JSONObject(policy.disabled()))
        put("remoteOff", JSONArray(remoteOff.toList()))
        put("bisecting", policy.bisecting)
        if (policy.bisecting) { put("suspects", JSONArray(policy.suspects())); put("trial", JSONArray(policy.trial())) }
    }

    /** The user asked (in the TikMod app) to give every switched-off hook another chance. */
    fun reset() { synchronized(lock) { policy.reset(); save() } }

    // ------------------------------------------------------------------ crash handler

    private class Handler2(val next: Thread.UncaughtExceptionHandler?) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(t: Thread, e: Throwable) {
            val culprit = runCatching { culpritOf(e) }.getOrNull()
            // One of TikMod's own threads: let it die, keep TikTok alive.
            if (t.name.startsWith("TikMod") && Looper.getMainLooper().thread !== t) {
                XLog.log("Guard: swallowed crash in ${t.name} (${culprit ?: "TikMod"}): ${e.stackTraceToString().take(1500)}")
                return
            }
            runCatching {
                synchronized(lock) {
                    policy.markCrash(e.stackTraceToString(), culprit)
                    save()
                }
                XLog.log("Guard: TikTok crashed${culprit?.let { " in $it" } ?: ""}: $e")
            }
            next?.uncaughtException(t, e)
        }
    }

    private fun installHandler() {
        runCatching {
            val cur = Thread.getDefaultUncaughtExceptionHandler()
            if (cur is Handler2) return
            Thread.setDefaultUncaughtExceptionHandler(Handler2(cur))
        }
    }

    /** The hook whose code is on the stack (com.mts.tikmod.hooks.<Id>…), through causes. */
    internal fun culpritOf(e: Throwable): String? {
        var t: Throwable? = e
        var depth = 0
        while (t != null && depth++ < 8) {
            for (f in t.stackTrace) {
                val c = f.className
                if (c.startsWith("com.mts.tikmod.hooks.")) {
                    val id = c.removePrefix("com.mts.tikmod.hooks.").substringBefore('$').substringBefore('.')
                    if (id.endsWith("Hook") || id.endsWith("Injector")) return id
                }
            }
            t = t.cause
        }
        return null
    }

    // ------------------------------------------------------------------ files

    private fun save() { if (main) write(FILE, policy.state.toString()) }

    private fun read(name: String): JSONObject? = runCatching {
        val f = File(dir ?: return null, name)
        if (!f.exists()) null else JSONObject(f.readText())
    }.getOrNull()

    private fun write(name: String, text: String) {
        runCatching {
            val d = dir ?: return
            d.mkdirs()
            val tmp = File(d, "$name.tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(File(d, name))) { File(d, name).writeText(text); tmp.delete() }
        }
    }

    /** For the diagnostics thread: deliver events and pick up a newer remote config. */
    fun sync(ctx: Context) {
        runCatching {
            val events = takeEvents()
            if (events.isNotEmpty()) {
                ctx.contentResolver.call(android.net.Uri.parse(Prefs.PROVIDER_URI), "guard_event", JSONArray(events).toString(), null)
            }
            val r = ctx.contentResolver.call(android.net.Uri.parse(Prefs.PROVIDER_URI), "remote_config", null, null)
            storeRemote(r?.getString("json"))
            if (r?.getBoolean("guard_reset") == true) { reset(); XLog.log("Guard: reset by the TikMod app") }
        }.onFailure { XLog.log("Guard sync failed: ${it.message}") }
    }
}
