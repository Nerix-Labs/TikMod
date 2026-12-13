package com.mts.tikmod.guard

import org.json.JSONArray
import org.json.JSONObject

/**
 * The crash guard's decisions, with no Android or file access (unit-tested in GuardPolicyTest).
 *
 * Each TikTok start ("boot") ends one of three ways, judged at the *next* start:
 *  - healthy: TikTok ran with a screen on for [HEALTHY_MS] and was marked ok;
 *  - crash: it died early and the guard's crash handler recorded an exception (strong evidence);
 *  - early death: it died early with nothing recorded (a swipe-away, a native crash, the system) — weak evidence.
 *
 * What it does with that:
 *  - a crash whose stack runs through one TikMod hook is that hook's strike; two strikes switch it off;
 *  - a run of crashes nobody can be blamed for starts a bisection: the next start runs with every suspect hook off,
 *    then with half of them, and so on, until the one hook that makes TikTok crash is found and switched off
 *    (log2(18) ≈ 5 starts). If TikTok crashes even with every hook off, TikMod isn't the cause and all comes back.
 *  - everything is scoped to one TikTok build + one TikMod build: an update of either gives every hook a new chance.
 */
class GuardPolicy(var state: JSONObject = JSONObject()) {

    companion object {
        const val HEALTHY_MS = 20_000L
        const val STRIKES_TO_DISABLE = 2
        const val CRASHES_TO_BISECT = 2
        const val DEATHS_TO_BISECT = 4
        const val MAX_BOOTS = 6

        // Event types handed to the TikMod app (shown as a notification).
        const val EV_DISABLED = "disabled"        // one hook switched off (by strikes or bisection)
        const val EV_SAFE_MODE = "safe_mode"      // bisection started
        const val EV_EXTERNAL = "external"        // crashes happen with all hooks off: not TikMod
        const val EV_RECOVERED = "recovered"      // bisection ended without a culprit (crash didn't come back)
    }

    // ------------------------------------------------------------------ state accessors

    val version: String get() = state.optString("ver")
    private fun boots(): JSONArray = state.optJSONArray("boots") ?: JSONArray().also { state.put("boots", it) }
    private fun disabledObj(): JSONObject = state.optJSONObject("disabled") ?: JSONObject().also { state.put("disabled", it) }
    private fun strikes(): JSONObject = state.optJSONObject("strikes") ?: JSONObject().also { state.put("strikes", it) }
    private fun events(): JSONArray = state.optJSONArray("events") ?: JSONArray().also { state.put("events", it) }

    fun disabled(): Map<String, String> = disabledObj().let { o -> o.keys().asSequence().associateWith { o.optString(it) } }
    val bisecting: Boolean get() = state.optJSONObject("bisect") != null
    fun suspects(): List<String> = strings(state.optJSONObject("bisect")?.optJSONArray("suspects"))
    fun trial(): List<String> = strings(state.optJSONObject("bisect")?.optJSONArray("trial"))

    /** Whether hook [id] may be installed on this start. */
    fun allowed(id: String): Boolean {
        if (disabledObj().has(id)) return false
        val b = state.optJSONObject("bisect") ?: return true
        val suspects = strings(b.optJSONArray("suspects"))
        return id !in suspects || id in strings(b.optJSONArray("trial"))
    }

    /** Events not yet delivered to the TikMod app; cleared by [takeEvents]. */
    fun takeEvents(): List<JSONObject> {
        val arr = events()
        val out = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
        state.put("events", JSONArray())
        return out
    }

    // ------------------------------------------------------------------ the start of a boot

    /**
     * Called once per main-process start, before any hook is installed. [ver] identifies the TikTok + TikMod builds;
     * [hooks] are the ids of every hook. Judges the previous boot, then opens a new one.
     */
    fun onStart(ver: String, hooks: List<String>, now: Long) {
        if (state.optString("ver") != ver) {
            state = JSONObject().put("ver", ver)
        }
        val arr = boots()
        val prev = if (arr.length() > 0) arr.optJSONObject(arr.length() - 1) else null
        if (prev != null && !prev.optBoolean("judged")) {
            prev.put("judged", true)
            judge(prev, hooks)
        }
        arr.put(JSONObject().put("t", now).put("trial", JSONArray(trial())).put("bisect", bisecting))
        while (arr.length() > MAX_BOOTS) arr.remove(0)
    }

    private fun judge(boot: JSONObject, hooks: List<String>) {
        val ok = boot.optBoolean("ok")
        val ui = boot.optBoolean("ui")
        val crash = boot.optString("crash").takeIf { it.isNotEmpty() }
        val culprit = boot.optString("culprit").takeIf { it.isNotEmpty() }
        val wasBisect = boot.optBoolean("bisect")

        if (ok) {
            state.put("crashRun", 0); state.put("deathRun", 0)
            if (wasBisect && bisecting) onBisectOutcome(crashed = false, hooks = hooks)
            return
        }
        // A crash in one of our own threads never takes TikTok down (the handler swallows it): not counted here.
        if (culprit != null && crash != null) {
            val n = strikes().optInt(culprit) + 1
            strikes().put(culprit, n)
            if (n >= STRIKES_TO_DISABLE && !disabledObj().has(culprit)) disable(culprit, "crash")
            return
        }
        if (!ui) return // a background start that was killed says nothing about the hooks
        if (wasBisect && bisecting) {
            // During bisection any early end counts: the user can't use TikTok anyway until it's found.
            onBisectOutcome(crashed = true, hooks = hooks)
            return
        }
        if (crash != null) state.put("crashRun", state.optInt("crashRun") + 1) else state.put("deathRun", state.optInt("deathRun") + 1)
        if (state.optInt("crashRun") >= CRASHES_TO_BISECT || state.optInt("deathRun") >= DEATHS_TO_BISECT) startBisect(hooks)
    }

    private fun startBisect(hooks: List<String>) {
        val suspects = hooks.filter { !disabledObj().has(it) }
        if (suspects.isEmpty()) return
        state.put("bisect", JSONObject().put("suspects", JSONArray(suspects)).put("trial", JSONArray()))
        state.put("crashRun", 0); state.put("deathRun", 0)
        event(EV_SAFE_MODE, null)
    }

    private fun onBisectOutcome(crashed: Boolean, hooks: List<String>) {
        val suspects = suspects()
        val trial = trial()
        if (crashed) {
            if (trial.isEmpty()) {
                // Crashes with every suspect off: TikMod isn't what breaks TikTok.
                state.remove("bisect"); event(EV_EXTERNAL, null); return
            }
            if (trial.size == 1) { state.remove("bisect"); disable(trial[0], "bisect"); return }
            setBisect(trial, trial.take(trial.size / 2))
        } else {
            val left = suspects - trial.toSet()
            when {
                left.isEmpty() -> { state.remove("bisect"); event(EV_RECOVERED, null) }
                left.size == 1 && trial.isNotEmpty() -> { state.remove("bisect"); disable(left[0], "bisect") }
                // First healthy start with all suspects off confirms TikMod: now enable half of them.
                else -> setBisect(left, if (trial.isEmpty()) left.take((left.size + 1) / 2) else left.take((left.size + 1) / 2))
            }
        }
    }

    private fun setBisect(suspects: List<String>, trial: List<String>) {
        state.put("bisect", JSONObject().put("suspects", JSONArray(suspects)).put("trial", JSONArray(trial)))
    }

    private fun disable(id: String, why: String) {
        disabledObj().put(id, why)
        event(EV_DISABLED, id)
    }

    private fun event(type: String, hook: String?) {
        events().put(JSONObject().put("type", type).apply { if (hook != null) put("hook", hook) }.put("ver", version))
    }

    // ------------------------------------------------------------------ during the boot

    /** A screen of TikTok was shown (only such boots can be judged as crashes). */
    fun markUi() { current()?.put("ui", true) }

    /** TikTok stayed up [HEALTHY_MS] with a screen on. */
    fun markHealthy() { current()?.put("ok", true) }

    fun markCrash(stack: String, culprit: String?) {
        current()?.apply {
            put("crash", stack.take(3000))
            if (culprit != null) put("culprit", culprit)
        }
    }

    /** User asked to give every switched-off hook another chance (from the TikMod app). */
    fun reset() {
        val ver = state.optString("ver")
        state = JSONObject().put("ver", ver)
    }

    private fun current(): JSONObject? = boots().let { if (it.length() == 0) null else it.optJSONObject(it.length() - 1) }

    private fun strings(a: JSONArray?): List<String> = if (a == null) emptyList() else (0 until a.length()).map { a.optString(it) }
}
