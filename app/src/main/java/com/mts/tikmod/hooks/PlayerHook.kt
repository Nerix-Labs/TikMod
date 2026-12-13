package com.mts.tikmod.hooks

import android.app.Activity
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewTreeObserver
import com.mts.tikmod.Prefs
import com.mts.tikmod.R
import com.mts.tikmod.utils.DevProbe
import com.mts.tikmod.utils.L
import com.mts.tikmod.utils.XLog
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.util.Collections
import java.util.WeakHashMap

/**
 * TikTok's video player, at its native layer: `com.ss.ttm.player.TTPlayer`'s static JNI functions
 * (`_start`, `_pause`, `_setVolume`, `_setFloatValue`, `_getCurrentPosition`, …). Their names are bound in TikTok's
 * native library, so unlike the Java player API above them (fully obfuscated since 48.x) they keep their names from
 * one TikTok version to the next. Every feature here hangs off them, plus two readable feed views:
 *  - default speed: option 60 of `_setFloatValue` (what TikTok's own speed menu sets, seen on 48.1.4);
 *  - keep muted: `_setVolume` forced to 0;
 *  - background playback: when TikTok leaves the screen and pauses, the player is started again, with a
 *    notification to pause it;
 *  - hands-free scrolling: the playing video's position wraps (it looped) → the feed's `VerticalViewPager` moves on;
 *  - clean screen: the feed's overlay (`InteractAreaRootLayout`: avatar, buttons, caption, music) is hidden.
 *
 * Native handles are freed by `_release`/`_close` on TikTok's media threads, so every call made from outside those
 * threads holds [lock], which the free hooks take too: a handle is never used after it's gone.
 */
class PlayerHook : BaseHook() {
    override val name: String = "Player (speed, mute, background, auto-scroll, clean screen)"

    companion object {
        const val TTPLAYER = "com.ss.ttm.player.TTPlayer"
        const val PAGER = "com.ss.android.ugc.aweme.common.widget.VerticalViewPager"
        const val OVERLAY = "com.ss.android.ugc.feed.platform.componentmanager.view.InteractAreaRootLayout"
        /** `_setFloatValue` key of the playback speed (TikTok's long-press menu, 48.1.4). */
        const val OPT_SPEED = 60
        private const val ACTION_PAUSE = "com.mts.tikmod.PLAYER_PAUSE"
        private const val NOTIF_ID = 7400
        private const val CHANNEL = "tikmod_background_play"
    }

    private val lock = Any()
    /** Live native handles, most recently started last. */
    private val handles = LinkedHashSet<Long>()
    /** Handles whose speed the user picked in TikTok's own menu: left alone. */
    private val userSpeed = HashSet<Long>()
    private val self = ThreadLocal<Boolean>()

    private var mStart: Method? = null
    private var mPause: Method? = null
    private var mVolume: Method? = null
    private var mSetFloat: Method? = null
    private var mPos: Method? = null
    private var mDur: Method? = null
    private var mPlaying: Method? = null

    private val main by lazy { Handler(Looper.getMainLooper()) }
    @Volatile private var started = 0          // visible TikTok activities
    @Volatile private var bgHandle = 0L         // the player kept going in the background
    @Volatile private var userPausedBg = false
    @Volatile private var appCtx: Context? = null
    private val pagers = ArrayList<WeakReference<View>>()
    private val hiddenByUs: MutableSet<View> = Collections.newSetFromMap(WeakHashMap())

    override fun apply(classLoader: ClassLoader, context: Context?) {
        tryHook {
            val p = XposedHelpers.findClassIfExists(TTPLAYER, classLoader)
            if (!part("native player", p != null) || p == null) return@tryHook
            fun m(name: String): Method? = p.declaredMethods.firstOrNull { it.name == name }?.apply { isAccessible = true }
            mStart = m("_start"); mPause = m("_pause"); mVolume = m("_setVolume"); mSetFloat = m("_setFloatValue")
            mPos = m("_getCurrentPosition"); mDur = m("_getDuration"); mPlaying = m("_isPlaying")
            if (!part("player controls", listOf(mStart, mPause, mVolume, mSetFloat, mPos, mDur, mPlaying).all { it != null })) return@tryHook

            hookContext = context
            if (DevProbe.on) probe(::m)

            // Handles in and out.
            XposedBridge.hookMethod(mStart, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val h = param.args[0] as? Long ?: return
                    synchronized(lock) { handles.remove(h); handles.add(h) }
                    if (self.get() == true) return
                    onStarted(h, context)
                }
            })
            for (n in listOf("_release", "_close", "_prevClose")) m(n)?.let {
                XposedBridge.hookMethod(it, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val h = param.args[0] as? Long ?: return
                        synchronized(lock) { handles.remove(h); userSpeed.remove(h) }
                        if (h == bgHandle) stopBackground(context)
                    }
                })
            }

            // Speed: TikTok's own menu wins for its video.
            XposedBridge.hookMethod(mSetFloat, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (self.get() == true || param.args[1] != OPT_SPEED) return
                    val h = param.args[0] as? Long ?: return
                    synchronized(lock) { userSpeed.add(h) }
                }
            })

            // Mute.
            XposedBridge.hookMethod(mVolume, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (Prefs.bool(context, Prefs.KEY_MUTE_DEFAULT)) { param.args[1] = 0f; param.args[2] = 0f }
                }
            })

            // Background playback: let TikTok pause, then start again once it's really off screen.
            // Only the player that was really playing (TikTok also pauses preloaded ones).
            XposedBridge.hookMethod(mPause, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (self.get() == true || !Prefs.bool(context, Prefs.KEY_BACKGROUND_PLAY)) return
                    val h = param.args[0] as? Long ?: return
                    val playing = runCatching { (mPlaying?.invoke(null, h) as? Int ?: 0) != 0 }.getOrDefault(false)
                    if (!playing) return
                    pendingBg = h
                    main.removeCallbacks(resumeTask)
                    main.postDelayed(resumeTask, 700)
                }
            })
            main.post { lifecycle(context) }

            // Feed pager (auto-scroll) and overlay (clean screen): readable view classes.
            val pager = XposedHelpers.findClassIfExists(PAGER, classLoader)
            if (part("feed pager", pager != null) && pager != null) {
                hookAllMethodsSafely(pager, "onAttachedToWindow", object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val v = param.thisObject as View
                        synchronized(pagers) { pagers.removeAll { it.get() == null || it.get() === v }; pagers.add(WeakReference(v)) }
                    }
                })
            }
            val overlay = XposedHelpers.findClassIfExists(OVERLAY, classLoader)
            if (part("feed overlay", overlay != null) && overlay != null) {
                XposedBridge.hookAllConstructors(overlay, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) { cleanScreen(param.thisObject as View, context) }
                })
            }

            main.post(autoScroll(context))
            status = status.copy(foundClass = p.name)
        }
    }

    // ------------------------------------------------------------------ speed / mute

    private fun onStarted(h: Long, context: Context?) {
        // Runs on TikTok's media thread, the handle is live.
        val speed = Prefs.getPlaybackSpeed(context).toFloatOrNull() ?: 1f
        val manual = synchronized(lock) { h in userSpeed }
        if (speed != 1f && speed in 0.1f..4f && !manual) call { mSetFloat?.invoke(null, h, OPT_SPEED, speed) }
        if (Prefs.bool(context, Prefs.KEY_MUTE_DEFAULT)) call { mVolume?.invoke(null, h, 0f, 0f) }
    }

    private inline fun call(block: () -> Unit) {
        self.set(true)
        try { runCatching(block).onFailure { XLog.log("PlayerHook: ${it.message}") } } finally { self.set(false) }
    }

    /** Calls into a handle from any thread, only while it's alive. */
    private fun <T> withHandle(h: Long, block: () -> T): T? = synchronized(lock) {
        if (h !in handles) return null
        self.set(true)
        try { runCatching(block).getOrNull() } finally { self.set(false) }
    }

    private fun current(): Long? = synchronized(lock) {
        handles.reversed().firstOrNull { h -> runCatching { (mPlaying?.invoke(null, h) as? Int ?: 0) != 0 }.getOrDefault(false) }
    }

    // ------------------------------------------------------------------ background playback

    private fun lifecycle(context: Context?) {
        val app = (context?.applicationContext as? Application) ?: runCatching {
            Class.forName("android.app.ActivityThread").getMethod("currentApplication").invoke(null) as? Application
        }.getOrNull()
        if (app == null) { main.postDelayed({ lifecycle(context) }, 1000); return }
        appCtx = app
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(a: Activity) {
                started++
                if (bgHandle != 0L) stopBackground(app)
                userPausedBg = false
            }
            override fun onActivityStopped(a: Activity) { started = (started - 1).coerceAtLeast(0) }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityResumed(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                val h = bgHandle
                userPausedBg = true
                if (h != 0L) withHandle(h) { mPause?.invoke(null, h) }
                stopBackground(c)
            }
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(receiver, IntentFilter(ACTION_PAUSE), Context.RECEIVER_NOT_EXPORTED)
            else app.registerReceiver(receiver, IntentFilter(ACTION_PAUSE))
        }
    }

    @Volatile private var pendingBg = 0L
    private var hookContext: Context? = null
    private val resumeTask = Runnable { val h = pendingBg; pendingBg = 0L; if (h != 0L) resumeInBackground(h, hookContext) }

    private fun resumeInBackground(h: Long, context: Context?) {
        if (started > 0 || userPausedBg || bgHandle != 0L) return
        if (!Prefs.bool(context, Prefs.KEY_BACKGROUND_PLAY)) return
        val ok = withHandle(h) { mStart?.invoke(null, h); true } == true
        if (!ok) return
        bgHandle = h
        XLog.log("PlayerHook: playing on in the background")
        notifyBackground(appCtx ?: context ?: return)
    }

    private fun notifyBackground(ctx: Context) {
        runCatching {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(
                NotificationChannel(CHANNEL, L.t(R.string.bg_play_channel), NotificationManager.IMPORTANCE_LOW)
            )
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val pause = PendingIntent.getBroadcast(ctx, NOTIF_ID, Intent(ACTION_PAUSE).setPackage(ctx.packageName), flags)
            val open = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)?.let { PendingIntent.getActivity(ctx, NOTIF_ID + 1, it, flags) }
            @Suppress("DEPRECATION")
            val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(ctx, CHANNEL) else Notification.Builder(ctx)
            val n = b.setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle(L.t(R.string.bg_play_title))
                .setContentText(L.t(R.string.bg_play_text))
                .setContentIntent(open)
                .setOngoing(true)
                .addAction(Notification.Action.Builder(null, L.t(R.string.bg_play_pause), pause).build())
                .build()
            nm.notify(NOTIF_ID, n)
        }.onFailure { XLog.log("PlayerHook: background notification: ${it.message}") }
    }

    private fun stopBackground(ctx: Context?) {
        bgHandle = 0L
        runCatching { (appCtx ?: ctx)?.getSystemService(NotificationManager::class.java)?.cancel(NOTIF_ID) }
    }

    // ------------------------------------------------------------------ auto-scroll

    private fun autoScroll(context: Context?): Runnable = object : Runnable {
        var handle = 0L
        var last = -1
        var movedFor = 0L
        override fun run() {
            try {
                if (!Prefs.isAutoScroll(context) || started == 0) { last = -1; return }
                val h = current() ?: return
                if (h != handle) { handle = h; last = -1 }
                val pos = withHandle(h) { mPos?.invoke(null, h) as? Int } ?: return
                val dur = withHandle(h) { mDur?.invoke(null, h) as? Int } ?: return
                // Looped: the position jumped from the end back to the start.
                if (dur > 1500 && last > dur - 1500 && pos < last - 1000 && movedFor != h) {
                    movedFor = h
                    next()
                }
                last = pos
            } catch (_: Throwable) {
            } finally {
                main.postDelayed(this, 250)
            }
        }
    }

    private fun next() {
        val pager = synchronized(pagers) {
            pagers.mapNotNull { it.get() }.filter { it.isShown && it.isAttachedToWindow && it.height > 0 }.maxByOrNull { it.height }
        } ?: return
        runCatching {
            val cur = XposedHelpers.callMethod(pager, "getCurrentItem") as Int
            runCatching { XposedHelpers.callMethod(pager, "setCurrentItemWithDefaultVelocity", cur + 1) }
                .getOrElse { XposedHelpers.callMethod(pager, "setCurrentItem", cur + 1) }
            XLog.log("PlayerHook: auto-scroll → ${cur + 1}")
        }
    }

    // ------------------------------------------------------------------ clean screen

    private fun cleanScreen(v: View, context: Context?) {
        val listener = ViewTreeObserver.OnPreDrawListener {
            val pure = Prefs.isPureMode(context)
            if (pure && v.visibility == View.VISIBLE) { v.visibility = View.INVISIBLE; hiddenByUs.add(v) }
            else if (!pure && hiddenByUs.remove(v)) v.visibility = View.VISIBLE
            true
        }
        v.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) { view.viewTreeObserver.addOnPreDrawListener(listener) }
            override fun onViewDetachedFromWindow(view: View) { view.viewTreeObserver.removeOnPreDrawListener(listener) }
        })
    }

    // ------------------------------------------------------------------ dev

    private fun probe(m: (String) -> Method?) {
        for (n in listOf("_setFloatValue", "_setIntValue", "_setLongValue", "_setVolume", "_setAudioVolume", "_start", "_pause", "_seek", "_stop", "_reset", "_release", "_setLooping")) {
            m(n)?.let {
                XposedBridge.hookMethod(it, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (n == "_setIntValue" && param.args[1] == 16) return  // buffering percentage, noisy
                        DevProbe.player("$n(${param.args.joinToString()}) ${Thread.currentThread().name}")
                    }
                })
            }
        }
    }
}
