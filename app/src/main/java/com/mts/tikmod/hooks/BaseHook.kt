package com.mts.tikmod.hooks

import android.content.Context
import com.mts.tikmod.model.HookStatus
import com.mts.tikmod.utils.XLog
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers

abstract class BaseHook {
    abstract val name: String
    var status: HookStatus = HookStatus(name = "")

    /** Stable id (the class name): used by the crash guard, the remote config and `debug.tikmod.skip`. */
    val id: String get() = javaClass.simpleName

    private val foundParts = ArrayList<String>()
    private val missingParts = ArrayList<String>()

    /**
     * Records one target a feature depends on. Every hook reports its parts, so a TikTok update that renames one of
     * them is visible (state PARTIAL / FAILED, with the missing part named) instead of failing silently.
     */
    protected fun part(what: String, ok: Boolean): Boolean {
        synchronized(foundParts) {
            if (ok) { if (what !in foundParts) foundParts += what; missingParts.remove(what) }
            else if (what !in foundParts && what !in missingParts) missingParts += what
        }
        if (!ok) XLog.log("TikMod [$id]: part missing — $what")
        return ok
    }

    protected fun hookMethodSafely(
        clazz: Class<*>?,
        methodName: String,
        vararg parameterTypesAndHook: Any
    ): Boolean {
        if (clazz == null || parameterTypesAndHook.isEmpty()) return false
        val hook = parameterTypesAndHook.last() as? XC_MethodHook ?: return false
        val parameterTypes = parameterTypesAndHook.dropLast(1).toTypedArray()

        return runCatching {
            val method = XposedHelpers.findMethodExactIfExists(clazz, methodName, *parameterTypes)
            if (method != null) {
                XposedBridge.hookMethod(method, hook)
                XLog.log("TikMod [$name]: Hooked $clazz#$methodName")
                true
            } else {
                XLog.log("TikMod [$name]: Method $methodName not found in ${clazz.name}")
                false
            }
        }.getOrElse { e ->
            XLog.log("TikMod [$name]: Error hooking $methodName in ${clazz.name}: ${e.message}")
            false
        }
    }

    protected fun hookAllMethodsSafely(
        clazz: Class<*>?,
        methodName: String,
        hook: XC_MethodHook
    ): Int {
        if (clazz == null) return 0
        var count = 0
        runCatching {
            for (m in clazz.declaredMethods) {
                if (m.name == methodName) {
                    XposedBridge.hookMethod(m, hook)
                    count++
                }
            }
        }
        if (count > 0) {
            XLog.log("TikMod [$name]: Hooked $count overloads of $methodName in ${clazz.name}")
        }
        return count
    }

    protected fun tryHook(block: () -> Unit) {
        synchronized(foundParts) { foundParts.clear(); missingParts.clear() }
        status = HookStatus(name = name, success = false)
        try {
            block()
            val (f, m) = synchronized(foundParts) { foundParts.toList() to missingParts.toList() }
            val state = when {
                m.isEmpty() -> HookStatus.OK
                f.isEmpty() -> HookStatus.FAILED
                else -> HookStatus.PARTIAL
            }
            status = status.copy(success = state != HookStatus.FAILED, error = null, state = state, found = f, missing = m)
            XLog.log("TikMod Feature Applied: $name ($state${if (m.isNotEmpty()) ", missing: ${m.joinToString()}" else ""})")
        } catch (e: Throwable) {
            status = status.copy(success = false, error = e.message ?: e.toString(), state = HookStatus.FAILED)
            XLog.log("TikMod Feature Failed [$name]: ${e.message}")
        }
    }

    /** Not installed because its setting is off (a hook that only installs while enabled). */
    protected fun markOff() {
        status = HookStatus(name = name, success = true, state = HookStatus.OFF, foundClass = "off in settings")
    }

    abstract fun apply(classLoader: ClassLoader, context: Context?)
}
