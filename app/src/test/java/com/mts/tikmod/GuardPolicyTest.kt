package com.mts.tikmod

import com.mts.tikmod.guard.GuardPolicy
import com.mts.tikmod.guard.RemoteConfig
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GuardPolicyTest {
    private val hooks = listOf("AHook", "BHook", "CHook", "DHook", "EHook", "FHook", "GHook", "HHook")
    private val ver = "100:19"

    /** One TikTok start: [crashWith] = hooks whose presence crashes TikTok (null = healthy start). */
    private fun boot(p: GuardPolicy, t: Long, crashWith: Set<String> = emptySet(), culpritKnown: Boolean = false) {
        p.onStart(ver, hooks, t)
        p.markUi()
        val active = hooks.filter { p.allowed(it) }
        val bad = active.firstOrNull { it in crashWith }
        if (bad == null) p.markHealthy() else p.markCrash("java.lang.RuntimeException", if (culpritKnown) bad else null)
    }

    @Test fun attributedCrashSwitchesOffAfterTwoStrikes() {
        val p = GuardPolicy()
        boot(p, 1, setOf("CHook"), culpritKnown = true)
        boot(p, 2, setOf("CHook"), culpritKnown = true)
        p.onStart(ver, hooks, 3) // judges the second crash
        assertFalse(p.allowed("CHook"))
        assertTrue(p.allowed("AHook"))
        assertEquals("CHook", p.takeEvents().single { it.optString("type") == GuardPolicy.EV_DISABLED }.optString("hook"))
    }

    @Test fun bisectionFindsTheCulprit() {
        for (culprit in hooks) {
            val p = GuardPolicy()
            var t = 0L
            var starts = 0
            // Until the guard switches it off for good (during bisection hooks are only off for one start).
            while (culprit !in p.disabled() && starts < 20) { boot(p, ++t, setOf(culprit)); starts++ }
            p.onStart(ver, hooks, ++t)
            assertFalse("$culprit should be off", p.allowed(culprit))
            assertFalse(p.bisecting)
            hooks.filter { it != culprit }.forEach { assertTrue("$it should be on (culprit $culprit)", p.allowed(it)) }
            assertTrue("took $starts starts for $culprit", starts <= 10)
        }
    }

    @Test fun crashesWithEverythingOffAreNotTikMod() {
        val p = GuardPolicy()
        val all = hooks.toSet()
        // A crash that has nothing to do with the hooks: it happens whatever is on.
        var t = 0L
        repeat(3) { p.onStart(ver, hooks, ++t); p.markUi(); p.markCrash("boom", null) }
        p.onStart(ver, hooks, ++t)
        assertFalse(p.bisecting)
        assertTrue(hooks.all { p.allowed(it) })
        assertTrue(p.takeEvents().any { it.optString("type") == GuardPolicy.EV_EXTERNAL })
        assertEquals(8, all.size)
    }

    @Test fun swipeAwaysAloneNeedFourInARow() {
        val p = GuardPolicy()
        var t = 0L
        repeat(3) { p.onStart(ver, hooks, ++t); p.markUi() } // died early, nothing recorded
        p.onStart(ver, hooks, ++t)
        assertFalse(p.bisecting)
        p.markUi(); p.markHealthy()
        repeat(3) { p.onStart(ver, hooks, ++t); p.markUi() }
        p.onStart(ver, hooks, ++t)
        assertFalse("a healthy start in between resets the count", p.bisecting)
    }

    @Test fun backgroundStartsAreNotJudged() {
        val p = GuardPolicy()
        var t = 0L
        repeat(6) { p.onStart(ver, hooks, ++t) } // killed in the background, never showed a screen
        assertFalse(p.bisecting)
    }

    @Test fun newVersionGivesEveryHookANewChance() {
        val p = GuardPolicy()
        boot(p, 1, setOf("BHook"), culpritKnown = true)
        boot(p, 2, setOf("BHook"), culpritKnown = true)
        p.onStart(ver, hooks, 3)
        assertFalse(p.allowed("BHook"))
        p.onStart("101:19", hooks, 4)
        assertTrue(p.allowed("BHook"))
    }

    @Test fun stateSurvivesSerialisation() {
        val p = GuardPolicy()
        boot(p, 1, setOf("BHook"), culpritKnown = true)
        boot(p, 2, setOf("BHook"), culpritKnown = true)
        val q = GuardPolicy(JSONObject(p.state.toString()))
        q.onStart(ver, hooks, 3)
        assertFalse(q.allowed("BHook"))
    }

    @Test fun remoteConfigMatchesVersions() {
        val json = JSONObject("""{"schema":1,
            "disable":{"2024801040":["RegionHook"],"2024900000-2024999999":["AdsHook"],"*":["X"]},
            "hints":{"2024801040":{"im.message":["X.0DaS"]},"*":{"im.message":"X.0CmB","other":["Y"]}},
            "verified":[{"code":2024801040,"name":"48.1.4"}]}""")
        assertEquals(setOf("RegionHook", "X"), RemoteConfig.disabledFor(json, 2024801040))
        assertEquals(setOf("AdsHook", "X"), RemoteConfig.disabledFor(json, 2024901010))
        assertEquals(listOf("X.0DaS", "X.0CmB"), RemoteConfig.hintsFor(json, 2024801040)["im.message"])
        assertEquals(listOf("Y"), RemoteConfig.hintsFor(json, 1)["other"])
        assertEquals(true, RemoteConfig.isVerified(json, 2024801040))
        assertEquals(false, RemoteConfig.isVerified(json, 2024801041))
    }
}
