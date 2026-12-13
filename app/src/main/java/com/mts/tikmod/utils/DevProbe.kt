package com.mts.tikmod.utils

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup

/**
 * Developer probes, off unless switched on over adb (`adb shell setprop debug.tikmod.probe 1`):
 *  - a dump of the on-screen view tree (class, resource name, description, bounds) 4 s after each screen resumes;
 *  - every call TikTok makes into its native player's value setters (see PlayerHook), to learn option keys.
 * Used to find stable anchors on a new TikTok version; nothing is collected otherwise.
 */
object DevProbe {
    val on: Boolean by lazy {
        runCatching {
            Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, "debug.tikmod.probe") == "1"
        }.getOrDefault(false)
    }

    fun onResumed(activity: Activity) {
        if (!on) return
        Handler(Looper.getMainLooper()).postDelayed({ runCatching { dump(activity) } }, 4000)
    }

    private fun dump(activity: Activity) {
        val root = activity.window?.decorView ?: return
        val sb = StringBuilder("PROBE views of ${activity.javaClass.name}\n")
        fun walk(v: View, depth: Int) {
            if (v.visibility != View.VISIBLE || depth > 40) return
            val loc = IntArray(2); v.getLocationOnScreen(loc)
            val id = if (v.id != View.NO_ID) runCatching { v.resources.getResourceEntryName(v.id) }.getOrNull() else null
            val desc = v.contentDescription?.toString()?.take(30)
            val text = (v as? android.widget.TextView)?.text?.toString()?.take(24)
            if (v.width > 0 && v.height > 0) {
                sb.append(" ".repeat(depth.coerceAtMost(30))).append(v.javaClass.name.substringAfterLast('.'))
                    .append(" [").append(v.javaClass.name).append("]")
                if (id != null) sb.append(" #").append(id)
                if (desc != null) sb.append(" d=").append(desc)
                if (text != null) sb.append(" t=").append(text)
                sb.append(" @").append(loc[0]).append(',').append(loc[1]).append(' ').append(v.width).append('x').append(v.height).append('\n')
            }
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i), depth + 1)
        }
        walk(root, 0)
        // logcat truncates long lines: send in chunks.
        sb.toString().chunked(3500).forEach { XLog.log(it) }
    }

    fun player(what: String) { if (on) XLog.log("PROBE player $what") }

    /** Every click (view, its text, the listener's class) and every MediaStore insert (with the call chain). */
    fun hookClicks(cl: ClassLoader) {
        if (!on) return
        runCatching {
            de.robv.android.xposed.XposedHelpers.findAndHookMethod(View::class.java, "performClick", object : de.robv.android.xposed.XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val v = param.thisObject as View
                    val li = runCatching { de.robv.android.xposed.XposedHelpers.getObjectField(v, "mListenerInfo") }.getOrNull()
                    val l = li?.let { runCatching { de.robv.android.xposed.XposedHelpers.getObjectField(it, "mOnClickListener") }.getOrNull() }
                    XLog.log("PROBE click ${v.javaClass.name} #${idName(v)} '${label(v)}' listener=${l?.javaClass?.name}")
                }
            })
            de.robv.android.xposed.XposedHelpers.findAndHookMethod(android.content.ContentResolver::class.java, "insert",
                android.net.Uri::class.java, android.content.ContentValues::class.java, object : de.robv.android.xposed.XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    XLog.log("PROBE insert ${param.args[0]} ${param.args[1]}\n" + Throwable().stackTrace.take(40).joinToString("\n") { "  at $it" })
                }
            })
        }
    }

    private fun idName(v: View) = if (v.id != View.NO_ID) runCatching { v.resources.getResourceEntryName(v.id) }.getOrDefault("?") else "-"
    private fun label(v: View): String {
        val sb = StringBuilder()
        fun walk(x: View) {
            if (sb.length > 60) return
            (x as? android.widget.TextView)?.text?.let { if (it.isNotBlank()) sb.append(it).append('|') }
            if (x is ViewGroup) for (i in 0 until x.childCount) walk(x.getChildAt(i))
        }
        walk(v); x(v, sb)
        return sb.toString().take(80)
    }
    private fun x(v: View, sb: StringBuilder) { v.contentDescription?.let { sb.append(" d=").append(it) } }
}
