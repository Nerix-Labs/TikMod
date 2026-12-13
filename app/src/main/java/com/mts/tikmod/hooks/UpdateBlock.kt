package com.mts.tikmod.hooks

import android.content.Context
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Binder
import com.mts.tikmod.Prefs
import com.mts.tikmod.utils.XLog
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers

/**
 * "Keep this TikTok version": the Play Store may not update TikTok while the switch is on.
 *
 * Two places, whichever the user enabled in LSPosed (both use only public / long-stable names):
 *  - Android itself ("System Framework" scope): PackageInstallerService.createSession refuses a session for TikTok
 *    asked for by the Play Store. Catches every update path, including Play's background auto-updates.
 *  - The Play Store app (its scope): PackageInstaller.createSession throws for TikTok, same effect.
 * Installing a TikTok APK by hand (another installer) stays possible: that's the way back to a version on purpose.
 * The switch is read from TikMod (its provider answers Android and the Play Store this one question), cached for
 * 30 s; if TikMod can't be asked, nothing is blocked.
 */
object UpdateBlock {
    private const val VENDING = "com.android.vending"
    @Volatile private var cachedAt = 0L
    @Volatile private var cached: Pair<Boolean, Set<String>> = false to emptySet()

    private fun state(ctx: Context?): Pair<Boolean, Set<String>> {
        val now = System.currentTimeMillis()
        if (now - cachedAt < 30_000) return cached
        cachedAt = now
        val c = ctx ?: return cached
        val id = Binder.clearCallingIdentity()
        try {
            val b = c.contentResolver.call(Uri.parse(Prefs.PROVIDER_URI), "update_block", null, null)
            if (b != null) cached = b.getBoolean("block") to (b.getStringArrayList("packages")?.toSet() ?: emptySet())
        } catch (t: Throwable) {
            XLog.log("UpdateBlock: TikMod not reachable (${t.javaClass.simpleName}), not blocking")
        } finally {
            Binder.restoreCallingIdentity(id)
        }
        return cached
    }

    private fun systemContext(): Context? = runCatching {
        val at = XposedHelpers.callStaticMethod(Class.forName("android.app.ActivityThread"), "currentActivityThread")
        XposedHelpers.callMethod(at, "getSystemContext") as Context
    }.getOrNull()

    private fun targetOf(params: Any?): String? = runCatching { XposedHelpers.getObjectField(params, "appPackageName") as? String }.getOrNull()

    /** In system_server. */
    fun hookSystem(classLoader: ClassLoader) {
        val cls = XposedHelpers.findClassIfExists("com.android.server.pm.PackageInstallerService", classLoader) ?: run {
            XLog.log("UpdateBlock: PackageInstallerService not found"); return
        }
        val hooks = XposedBridge.hookAllMethods(cls, "createSession", object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                runCatching {
                    val params = param.args.firstOrNull { it is PackageInstaller.SessionParams } ?: return
                    val target = targetOf(params) ?: return
                    val uid = Binder.getCallingUid()
                    val ctx = systemContext()
                    val fromPlay = runCatching { ctx?.packageManager?.getPackagesForUid(uid)?.contains(VENDING) == true }.getOrDefault(false)
                    if (!fromPlay) return
                    val (block, pkgs) = state(ctx)
                    if (block && target in pkgs) {
                        XLog.log("UpdateBlock: refused Play Store update of $target")
                        param.throwable = SecurityException("TikMod keeps this TikTok version (updates blocked in TikMod)")
                    }
                }
            }
        })
        XLog.log("UpdateBlock: system hook on ${hooks.size} createSession method(s)")
    }

    /** In the Play Store's process. */
    fun hookPlayStore(classLoader: ClassLoader) {
        XposedBridge.hookAllMethods(PackageInstaller::class.java, "createSession", object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                runCatching {
                    val target = targetOf(param.args.firstOrNull()) ?: return
                    val ctx = runCatching {
                        XposedHelpers.callMethod(XposedHelpers.callStaticMethod(Class.forName("android.app.ActivityThread"), "currentActivityThread"), "getApplication") as Context
                    }.getOrNull()
                    val (block, pkgs) = state(ctx)
                    if (block && target in pkgs) {
                        XLog.log("UpdateBlock: Play Store update of $target stopped")
                        param.throwable = java.io.IOException("TikMod keeps this TikTok version")
                    }
                }
            }
        })
        XLog.log("UpdateBlock: Play Store hook in")
    }
}
