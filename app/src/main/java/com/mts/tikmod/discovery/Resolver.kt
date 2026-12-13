package com.mts.tikmod.discovery

import com.mts.tikmod.utils.XLog
import de.robv.android.xposed.XposedHelpers
import org.json.JSONObject
import org.luckypray.dexkit.DexKitBridge
import java.io.File
import java.lang.reflect.Method

/**
 * Finds TikTok's obfuscated classes and methods so hooks survive app updates.
 *
 * TikTok renames its obfuscated classes (X.0CmB, X.19NP, …) on every release. For each target we try, in order:
 *  1. the result cached for this exact TikTok build (cache key = the installed APK path, which changes on update);
 *  2. the names known from the version we developed against;
 *  3. a structural search of TikTok's dex with DexKit (readable method names, parameter and field types),
 *     run once per TikTok build and then cached.
 * Every step fails quietly; a hook whose target can't be found is simply skipped.
 */
object Resolver {
    @Volatile private var apkPath: String? = null
    @Volatile private var cacheFile: File? = null
    private var cache: JSONObject? = null
    private var bridges: List<DexKitBridge>? = null
    private var bridgeFailed = false
    @Volatile private var apkPaths: List<String> = emptyList()

    /** [splitDirs]: TikTok ships as split APKs and part of its code lives outside base.apk. */
    fun init(sourceDir: String?, dataDir: String?, splitDirs: Array<String>? = null) {
        apkPath = sourceDir
        // Feature splits carry code; "config" splits (language, density, ABI) never do.
        apkPaths = listOfNotNull(sourceDir) + splitDirs.orEmpty().filter { !File(it).name.contains("config.") }
        cacheFile = dataDir?.let { File(it, "files/tikmod_resolver.json") }
    }

    /**
     * Debug switch: `adb shell setprop debug.tikmod.forcesearch 1` skips the cache and the known names, so the
     * structural search can be tested on a TikTok version whose names are already known.
     */
    private val forceSearch: Boolean by lazy {
        runCatching {
            Class.forName("android.os.SystemProperties").getMethod("get", String::class.java)
                .invoke(null, "debug.tikmod.forcesearch") == "1"
        }.getOrDefault(false)
    }

    /** How each target was found in this TikTok process, for diagnostics: key -> "cache|known|structure|MISSING: name". */
    val results = java.util.concurrent.ConcurrentHashMap<String, String>()

    private fun note(key: String, how: String, what: String) {
        results[key] = if (what.isEmpty()) how else "$how: $what"
        if (how == MISSING) XLog.log("Resolver: [$key] NOT FOUND")
    }

    const val MISSING = "MISSING"
    /** Bumped when entries written by an older TikMod can't be trusted any more (2: entries are now verified). */
    private const val CACHE_VERSION = 2

    /** One line per target, sorted; targets that were not found are marked. */
    fun summary(): String = results.toSortedMap().entries.joinToString("\n") { (k, v) ->
        (if (v.startsWith(MISSING)) "  ✗ " else "  ✓ ") + "$k → $v"
    }

    // ------------------------------------------------------------------ public API

    /**
     * A class: cached → remote hint → known names → DexKit [search] (returns a class name).
     *
     * Obfuscated names get reused: a name that was the IM message model in one TikTok build can be a lambda in the
     * next (48.1.4 did exactly that to X.0CmB). So every candidate, wherever it came from, must pass [accept] — the
     * target's structure — before it's used; a stale cache entry or known name that fails is dropped and the search
     * runs instead.
     */
    fun findClass(
        key: String, cl: ClassLoader, known: List<String>,
        accept: (Class<*>) -> Boolean = { true }, search: (DexKitBridge) -> String?
    ): Class<*>? {
        fun ok(c: Class<*>?) = c != null && runCatching { accept(c) }.getOrDefault(false)
        if (!forceSearch) {
            cached(key)?.let { name -> load(name, cl)?.takeIf { ok(it) }?.let { note(key, "cache", name); return it } ?: forget(key, name) }
            for (name in hints(key)) load(name, cl)?.takeIf { ok(it) }?.let { remember(key, name); note(key, "remote", name); return it }
            for (name in known) load(name, cl)?.takeIf { ok(it) }?.let { remember(key, name); note(key, "known", name); return it }
        }
        val found = runSearch(key) { bs ->
            bs.firstNotNullOfOrNull { b -> runCatching { search(b) }.getOrNull()?.takeIf { n -> ok(load(n, cl)) } }
        } ?: return null.also { note(key, MISSING, "") }
        return load(found, cl)?.also { remember(key, found); note(key, "structure", found); XLog.log("Resolver: [$key] found by structure -> $found") }
            ?: null.also { note(key, MISSING, found) }
    }

    /** Like [findClass] for targets that can legitimately be several classes (all of them are returned). */
    fun findClasses(
        key: String, cl: ClassLoader, known: List<String>,
        accept: (Class<*>) -> Boolean = { true }, search: (DexKitBridge) -> List<String>
    ): List<Class<*>> {
        fun ok(c: Class<*>) = runCatching { accept(c) }.getOrDefault(false)
        if (!forceSearch) {
            cached(key)?.split(',')?.mapNotNull { load(it, cl) }?.filter { ok(it) }?.takeIf { it.isNotEmpty() }
                ?.let { note(key, "cache", it.joinToString(",") { c -> c.name }); return it }
            (hints(key) + known).distinct().mapNotNull { load(it, cl) }.filter { ok(it) }.takeIf { it.isNotEmpty() }?.let { found ->
                remember(key, found.joinToString(",") { it.name }); note(key, "known", found.joinToString(",") { it.name }); return found
            }
        }
        val names = runSearch(key) { bs -> bs.flatMap { b -> runCatching { search(b) }.getOrDefault(emptyList()) } }.orEmpty()
        val classes = names.distinct().mapNotNull { load(it, cl) }.filter { ok(it) }
        if (classes.isNotEmpty()) {
            remember(key, classes.joinToString(",") { it.name })
            note(key, "structure", classes.joinToString(",") { it.name })
            XLog.log("Resolver: [$key] found by structure -> ${classes.joinToString { it.name }}")
        } else note(key, MISSING, "")
        return classes
    }

    /**
     * A method: cached → known class+method → DexKit [search] (returns "class#method#paramCount").
     * [accept] double-checks a candidate by reflection (signature) before it's used.
     */
    fun findMethod(
        key: String, cl: ClassLoader, known: List<Pair<String, String>>,
        accept: (Method) -> Boolean, search: (DexKitBridge) -> List<String>
    ): List<Method> {
        if (!forceSearch) {
            cached(key)?.let { spec -> methodsOf(spec, cl, accept).takeIf { it.isNotEmpty() }?.let { note(key, "cache", spec); return it } ?: forget(key, spec) }
            for (spec in hints(key)) methodsOf(spec, cl, accept).takeIf { it.isNotEmpty() }?.let { remember(key, spec); note(key, "remote", spec); return it }
            for ((cls, name) in known) {
                val ms = load(cls, cl)?.declaredMethods?.filter { it.name == name && accept(it) }.orEmpty()
                if (ms.isNotEmpty()) { remember(key, "$cls#$name"); note(key, "known", "$cls#$name"); return ms }
            }
        }
        val specs = runSearch(key) { bs -> bs.flatMap { b -> runCatching { search(b) }.getOrDefault(emptyList()) } }.orEmpty().distinct()
        val ms = specs.flatMap { methodsOf(it, cl, accept) }.distinct()
        if (ms.isNotEmpty()) {
            remember(key, specs.first())
            note(key, "structure", specs.joinToString())
            XLog.log("Resolver: [$key] found by structure -> ${specs.joinToString()}")
        } else note(key, MISSING, "")
        return ms
    }

    /** Release DexKit (its index is large) once all hooks are installed. */
    @Synchronized
    fun finish() {
        bridges?.forEach { runCatching { it.close() } }
        bridges = null
    }

    // ------------------------------------------------------------------ internals

    private fun methodsOf(spec: String, cl: ClassLoader, accept: (Method) -> Boolean): List<Method> {
        val (cls, name) = spec.split('#').let { it[0] to it.getOrNull(1).orEmpty() }
        return load(cls, cl)?.declaredMethods?.filter { it.name == name && runCatching { accept(it) }.getOrDefault(false) }.orEmpty()
    }

    /** Candidates the remote config (remote.json) has for this TikTok build. */
    private fun hints(key: String): List<String> =
        runCatching { com.mts.tikmod.guard.Guard.remoteHints()[key] }.getOrNull().orEmpty()

    /** A cached answer that no longer passes its check (shouldn't happen within one build, but never trust it). */
    @Synchronized
    private fun forget(key: String, value: String) {
        XLog.log("Resolver: [$key] cached $value failed its check — searching again")
        val json = cacheJson()
        if (json.optString(key) != value) return
        json.remove(key)
        runCatching { cacheFile?.let { f -> f.writeText(json.toString()) } }
    }

    private fun load(name: String, cl: ClassLoader): Class<*>? = runCatching { XposedHelpers.findClassIfExists(name, cl) }.getOrNull()

    @Synchronized
    private fun <T> runSearch(key: String, block: (List<DexKitBridge>) -> T?): T? {
        val b = openBridges() ?: return null
        val t0 = System.currentTimeMillis()
        return runCatching { block(b) }
            .onFailure { XLog.log("Resolver: [$key] search failed: ${it.message}") }
            .getOrNull()
            .also { XLog.log("Resolver: [$key] structural search took ${System.currentTimeMillis() - t0} ms") }
    }

    private fun openBridges(): List<DexKitBridge>? {
        bridges?.let { return it }
        if (bridgeFailed || apkPaths.isEmpty()) return null
        return runCatching {
            loadNative()
            // Only APKs that contain code (config splits for language/density have no dex).
            apkPaths.mapNotNull { path -> runCatching { DexKitBridge.create(path) }.getOrNull() }.takeIf { it.isNotEmpty() }
                ?: error("no dex found")
        }.onFailure {
            bridgeFailed = true
            XLog.log("Resolver: DexKit unavailable (${it.message}); only known names will be used")
        }.getOrNull()?.also { bridges = it; XLog.log("Resolver: indexing ${it.size} of ${apkPaths.size} APK files") }
    }

    private fun loadNative() {
        runCatching { System.loadLibrary("dexkit") }.onFailure {
            // Inside TikTok the module's libraries aren't on the search path: load the copy extracted
            // next to TikMod's APK (<install dir>/lib/<abi>/libdexkit.so).
            val lib = com.mts.tikmod.utils.L.moduleApkPath()?.let { File(it).parentFile }
                ?.let { File(it, "lib").listFiles().orEmpty().map { abi -> File(abi, "libdexkit.so") }.firstOrNull { f -> f.exists() } }
                ?: throw it
            System.load(lib.absolutePath)
        }
    }

    @Synchronized
    private fun cacheJson(): JSONObject {
        cache?.let { return it }
        // Valid for one TikTok build (its APK path changes on every update) and one cache format.
        val json = runCatching { JSONObject(cacheFile!!.readText()) }.getOrNull()
            ?.takeIf { it.optString("_apk") == apkPath && it.optInt("_v") == CACHE_VERSION }
            ?: JSONObject().put("_apk", apkPath).put("_v", CACHE_VERSION)
        cache = json
        return json
    }

    private fun cached(key: String): String? = cacheJson().optString(key).takeIf { it.isNotBlank() }

    @Synchronized
    private fun remember(key: String, value: String) {
        val json = cacheJson()
        if (json.optString(key) == value) return
        json.put(key, value)
        runCatching { cacheFile?.let { f -> f.parentFile?.mkdirs(); f.writeText(json.toString()) } }
    }
}
