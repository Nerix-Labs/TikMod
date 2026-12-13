package com.mts.tikmod.utils

import android.content.Context

/**
 * The TikTok builds TikMod hooks. One list for the whole app (provider whitelist, opening links, restarting TikTok,
 * the LSPosed scope in res/values/arrays.xml and the <queries> in the manifest must match it).
 *
 *  - com.zhiliaoapp.musically      TikTok (global)
 *  - com.ss.android.ugc.trill      TikTok (Asia build, same code)
 *  - com.zhiliaoapp.musically.go   TikTok Lite (separate, smaller code base: hooks that can't find their targets
 *                                  there are reported as such on the Health screen, nothing breaks)
 */
object TikTokApps {
    const val GLOBAL = "com.zhiliaoapp.musically"
    const val TRILL = "com.ss.android.ugc.trill"
    const val LITE = "com.zhiliaoapp.musically.go"

    val ALL = listOf(GLOBAL, TRILL, LITE)

    fun isTikTok(pkg: String?): Boolean = pkg != null && pkg in ALL

    /** Installed TikTok builds, the main one first. */
    fun installed(ctx: Context): List<String> = ALL.filter { p ->
        runCatching { ctx.packageManager.getPackageInfo(p, 0); true }.getOrDefault(false)
    }

    /** The build to open links in (the first installed, TikTok itself when none is found). */
    fun main(ctx: Context): String = installed(ctx).firstOrNull() ?: GLOBAL
}
