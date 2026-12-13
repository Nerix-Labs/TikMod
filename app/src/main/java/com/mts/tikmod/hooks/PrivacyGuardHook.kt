package com.mts.tikmod.hooks

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentResolver
import android.content.Context
import android.database.MatrixCursor
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import com.mts.tikmod.Prefs
import com.mts.tikmod.utils.LinkCleaner
import com.mts.tikmod.utils.XLog
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge

/**
 * What TikTok may read from the phone, at the Android API it has to go through (nothing of TikTok's own code, so
 * no TikTok update can move it):
 *  - clipboard: TikTok reads it when it opens, to find links. Blocked, except when you paste into a text field;
 *  - location: no last-known location, no updates, no current fix;
 *  - contacts: queries to the contacts provider come back empty;
 *  - clean links: a TikTok link TikTok copies or shares loses its tracking parameters.
 */
class PrivacyGuardHook : BaseHook() {
    override val name: String = "Privacy guard (clipboard, location, contacts, clean links)"

    @Volatile private var logged = HashSet<String>()

    private fun once(what: String) { if (logged.add(what)) XLog.log("PrivacyGuard: blocked $what") }

    override fun apply(classLoader: ClassLoader, context: Context?) {
        tryHook {
            part("clipboard", clipboard(context))
            part("location", location(context))
            part("contacts", contacts(context))
            status = status.copy(foundClass = "Android APIs")
        }
    }

    // ------------------------------------------------------------------ clipboard

    /** A paste the user asked for goes through TextView's paste path; anything else is TikTok peeking. */
    private fun userPaste(): Boolean = Throwable().stackTrace.any {
        it.className.startsWith("android.widget.TextView") || it.className.startsWith("android.widget.Editor") ||
            it.className.contains("TextFieldSelection") || it.methodName.contains("paste", ignoreCase = true)
    }

    private fun clipboard(context: Context?): Boolean {
        val read = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (!Prefs.bool(context, Prefs.KEY_BLOCK_CLIPBOARD) || userPaste()) return
                once("clipboard read")
                param.result = when ((param.method as java.lang.reflect.Method).returnType) {
                    Boolean::class.javaPrimitiveType -> false
                    else -> null
                }
            }
        }
        var n = 0
        for (m in listOf("getPrimaryClip", "getPrimaryClipDescription", "hasPrimaryClip", "getText", "hasText")) {
            n += XposedBridge.hookAllMethods(ClipboardManager::class.java, m, read).size
        }
        // Copy link: tracking parameters off.
        n += XposedBridge.hookAllMethods(ClipboardManager::class.java, "setPrimaryClip", object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (!Prefs.bool(context, Prefs.KEY_CLEAN_LINKS)) return
                val clip = param.args.firstOrNull() as? ClipData ?: return
                if (clip.itemCount != 1) return
                val text = clip.getItemAt(0).text?.toString() ?: return
                val clean = LinkCleaner.clean(text)
                if (clean != text) param.args[0] = ClipData.newPlainText(clip.description?.label, clean)
            }
        }).size
        return n > 0
    }

    // ------------------------------------------------------------------ location

    private fun location(context: Context?): Boolean {
        fun on() = Prefs.bool(context, Prefs.KEY_BLOCK_LOCATION)
        var n = XposedBridge.hookAllMethods(LocationManager::class.java, "getLastKnownLocation", object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) { if (on()) { once("last location"); param.result = null } }
        }).size
        val noop = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (!on()) return
                once("location ${param.method.name}")
                param.result = if ((param.method as java.lang.reflect.Method).returnType == Boolean::class.javaPrimitiveType) false else null
            }
        }
        for (m in listOf("requestLocationUpdates", "requestSingleUpdate", "getCurrentLocation", "addGpsStatusListener", "registerGnssStatusCallback")) {
            n += XposedBridge.hookAllMethods(LocationManager::class.java, m, noop).size
        }
        // Google Play services' fused provider hands TikTok a Location object: its coordinates are zeroed.
        val zero = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) { if (on()) param.result = 0.0 }
        }
        n += XposedBridge.hookAllMethods(Location::class.java, "getLatitude", zero).size
        n += XposedBridge.hookAllMethods(Location::class.java, "getLongitude", zero).size
        return n > 0
    }

    // ------------------------------------------------------------------ contacts

    private fun contacts(context: Context?): Boolean {
        return XposedBridge.hookAllMethods(ContentResolver::class.java, "query", object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val uri = param.args.firstOrNull() as? Uri ?: return
                if (uri.authority != "com.android.contacts" && uri.authority != "contacts") return
                if (!Prefs.bool(context, Prefs.KEY_BLOCK_CONTACTS)) return
                once("contacts")
                @Suppress("UNCHECKED_CAST")
                val projection = (param.args.getOrNull(1) as? Array<String>) ?: arrayOf("_id")
                param.result = MatrixCursor(projection)
            }
        }).size > 0
    }
}
