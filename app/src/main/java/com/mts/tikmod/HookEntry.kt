package com.mts.tikmod

import android.app.Activity
import android.app.Application
import android.content.Context
import com.mts.tikmod.utils.XLog
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.io.File

class HookEntry : IXposedHookLoadPackage {

    private var isReceiverRegistered = false

    private fun registerSettingsReceiver(context: Context) {
        if (Prefs.hostContext == null) {
            Prefs.hostContext = context.applicationContext ?: context
            Prefs.refreshCache(Prefs.hostContext, force = true)
        }
        if (isReceiverRegistered) return
        runCatching {
            val filter = android.content.IntentFilter(Prefs.ACTION_SETTINGS_CHANGED)
            val receiver = object : android.content.BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: android.content.Intent?) {
                    XLog.log("TikMod: ACTION_SETTINGS_CHANGED received in TikTok! Refreshing cache in real time...")
                    Prefs.refreshCache(ctx, force = true)
                }
            }
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                context.registerReceiver(receiver, filter)
            }
            isReceiverRegistered = true
            XLog.log("TikMod: Settings BroadcastReceiver registered successfully in $context")
        }
    }

    private fun writePing(context: Context? = null) {
        runCatching {
            val file = File("/data/local/tmp/tikmod_active.ping")
            file.writeText(System.currentTimeMillis().toString())
        }
        if (context != null) {
            runCatching {
                Prefs.pingActive(context)
            }
        }
    }

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        try {
            val pkg = lpparam.packageName
            // "Keep this TikTok version": Android itself and the Play Store (only if enabled in LSPosed's scope).
            if (pkg == "android" && lpparam.processName == "android") {
                runCatching { com.mts.tikmod.hooks.UpdateBlock.hookSystem(lpparam.classLoader) }
                return
            }
            if (pkg == "com.android.vending") {
                runCatching { com.mts.tikmod.hooks.UpdateBlock.hookPlayStore(lpparam.classLoader) }
                return
            }
            val isTargetApp = com.mts.tikmod.utils.TikTokApps.isTikTok(pkg)

            if (!isTargetApp) {
                return
            }

            // Diagnostic kill switch: `adb shell setprop debug.tikmod.off 1` loads TikTok with no TikMod hooks at
            // all, to tell a TikMod problem apart from one caused by root / LSPosed itself.
            val off = runCatching {
                Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, "debug.tikmod.off") == "1"
            }.getOrDefault(false)
            if (off) {
                XLog.log("TikMod: disabled by debug.tikmod.off — no hooks installed in $pkg")
                return
            }

            XLog.log("==========================================")
            XLog.log("TikMod Loaded into $pkg (${lpparam.processName})")
            XLog.log("==========================================")

            writePing()
            ModuleManager.hostPackage = pkg
            // Crash guard first: it decides which hooks may go in on this start (see guard/Guard.kt).
            runCatching {
                val code = runCatching { XposedHelpers.getLongField(lpparam.appInfo, "longVersionCode") }.getOrNull()
                    ?: runCatching { XposedHelpers.getIntField(lpparam.appInfo, "versionCode").toLong() }.getOrDefault(0L)
                com.mts.tikmod.guard.Guard.init(lpparam.appInfo.dataDir, code, lpparam.processName == pkg, ModuleManager.hooks.map { it.id })
            }.onFailure { XLog.log("TikMod: guard init failed: ${it.message}") }
            com.mts.tikmod.discovery.Resolver.init(lpparam.appInfo.sourceDir, lpparam.appInfo.dataDir, lpparam.appInfo.splitSourceDirs)

            // 1. Immediate application attempt
            runCatching {
                ModuleManager.applyAllHooks(lpparam.classLoader, null)
            }

            // 2. Safely hook the specific Application class to avoid ART crashes on Android 15
            val appClassName = lpparam.appInfo.className
            if (appClassName != null) {
                runCatching {
                    XposedHelpers.findAndHookMethod(
                        appClassName,
                        lpparam.classLoader,
                        "attachBaseContext",
                        Context::class.java,
                        object : XC_MethodHook() {
                            override fun afterHookedMethod(param: MethodHookParam) {
                                runCatching {
                                    val ctx = param.args[0] as? Context ?: return
                                    val appClassLoader = ctx.classLoader ?: return
                                    XLog.log("TikMod: $appClassName.attachBaseContext fired in $pkg!")
                                    writePing(ctx)
                                    registerSettingsReceiver(ctx)
                                    ModuleManager.applyAllHooks(appClassLoader, ctx)
                                }
                            }
                        }
                    )
                }

                runCatching {
                    XposedHelpers.findAndHookMethod(
                        appClassName,
                        lpparam.classLoader,
                        "onCreate",
                        object : XC_MethodHook() {
                            override fun afterHookedMethod(param: MethodHookParam) {
                                runCatching {
                                    val app = param.thisObject as? Application ?: return
                                    val appClassLoader = app.classLoader ?: lpparam.classLoader
                                    XLog.log("TikMod: $appClassName.onCreate fired in $pkg!")
                                    writePing(app)
                                    registerSettingsReceiver(app)
                                    ModuleManager.applyAllHooks(appClassLoader, app)

                                    // Instead of hooking Activity.onResume globally (which crashes Android 15),
                                    // we use standard Android Application lifecycle callbacks!
                                    app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
                                        override fun onActivityCreated(activity: Activity, savedInstanceState: android.os.Bundle?) {}
                                        override fun onActivityStarted(activity: Activity) {}
                                        override fun onActivityResumed(activity: Activity) {
                                            runCatching {
                                                val classLoader = activity.classLoader
                                                writePing(activity)
                                                ModuleManager.onActivityResumed(activity, classLoader)
                                            }
                                        }
                                        override fun onActivityPaused(activity: Activity) { val c = activity.applicationContext; Thread { runCatching { com.mts.tikmod.utils.SeenStore.flush(c) } }.start() }
                                        override fun onActivityStopped(activity: Activity) { ModuleManager.onActivityStopped(activity) }
                                        override fun onActivitySaveInstanceState(activity: Activity, outState: android.os.Bundle) {}
                                        override fun onActivityDestroyed(activity: Activity) {}
                                    })
                                }
                            }
                        }
                    )
                }
            } else {
                // Fallback for missing Application class (very rare)
                runCatching {
                    XposedHelpers.findAndHookMethod(
                        "android.app.Instrumentation",
                        lpparam.classLoader,
                        "callApplicationOnCreate",
                        Application::class.java,
                        object : XC_MethodHook() {
                            override fun afterHookedMethod(param: MethodHookParam) {
                                runCatching {
                                    val app = param.args[0] as? Application ?: return
                                    val appClassLoader = app.classLoader ?: lpparam.classLoader
                                    XLog.log("TikMod: Instrumentation.callApplicationOnCreate fired in $pkg!")
                                    writePing(app)
                                    registerSettingsReceiver(app)
                                    ModuleManager.applyAllHooks(appClassLoader, app)

                                    app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
                                        override fun onActivityCreated(activity: Activity, savedInstanceState: android.os.Bundle?) {}
                                        override fun onActivityStarted(activity: Activity) {}
                                        override fun onActivityResumed(activity: Activity) {
                                            runCatching {
                                                val classLoader = activity.classLoader
                                                writePing(activity)
                                                ModuleManager.onActivityResumed(activity, classLoader)
                                            }
                                        }
                                        override fun onActivityPaused(activity: Activity) { val c = activity.applicationContext; Thread { runCatching { com.mts.tikmod.utils.SeenStore.flush(c) } }.start() }
                                        override fun onActivityStopped(activity: Activity) { ModuleManager.onActivityStopped(activity) }
                                        override fun onActivitySaveInstanceState(activity: Activity, outState: android.os.Bundle) {}
                                        override fun onActivityDestroyed(activity: Activity) {}
                                    })
                                }
                            }
                        }
                    )
                }
            }
        } catch (t: Throwable) {
            XLog.log("TikMod handleLoadPackage fatal catch: ${t.message}")
        }
    }
}
