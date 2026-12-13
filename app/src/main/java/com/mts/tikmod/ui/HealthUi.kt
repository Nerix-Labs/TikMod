package com.mts.tikmod.ui

import android.text.format.DateUtils
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mts.tikmod.Prefs
import com.mts.tikmod.R
import com.mts.tikmod.guard.Health
import com.mts.tikmod.guard.RemoteConfig
import com.mts.tikmod.model.HookStatus
import com.mts.tikmod.ui.theme.Neon
import com.mts.tikmod.utils.L
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

private fun stateLabel(h: JSONObject): String = when (h.optString("state")) {
    HookStatus.OK -> L.t(R.string.health_state_ok)
    HookStatus.PARTIAL -> L.t(R.string.health_state_partial)
    HookStatus.OFF -> L.t(R.string.health_state_off)
    HookStatus.DISABLED -> if (h.optString("info").contains("remote")) L.t(R.string.health_state_remote) else L.t(R.string.health_state_disabled)
    else -> L.t(R.string.health_state_failed)
}

@Composable
private fun stateColor(state: String): Color = when (state) {
    HookStatus.OK -> Neon.Lime
    HookStatus.PARTIAL -> Neon.Amber
    HookStatus.OFF -> Subtle
    HookStatus.DISABLED -> Neon.Violet
    else -> Neon.Pink
}

private fun stateIcon(state: String): ImageVector = when (state) {
    HookStatus.OK -> Icons.Rounded.CheckCircle
    HookStatus.PARTIAL -> Icons.Rounded.Error
    HookStatus.OFF -> Icons.Rounded.RadioButtonUnchecked
    HookStatus.DISABLED -> Icons.Rounded.PauseCircle
    else -> Icons.Rounded.Cancel
}

/** Home: a short line when the last TikTok start had features that don't work; tap opens the Health page. */
@Composable
fun HealthBanner(onOpen: () -> Unit) {
    val ctx = LocalContext.current
    val report by produceState<JSONObject?>(null) { value = withContext(Dispatchers.IO) { Health.latest(ctx) } }
    val n = Health.problems(report).size + Health.leftOut(report).size
    if (n == 0) return
    GlassCard(accent = Neon.Amber, padding = 0.dp) {
        Row(Modifier.fillMaxWidth().pressable(onClick = onOpen).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            IconTile(Icons.Rounded.HealthAndSafety, Neon.Amber, 40.dp)
            Spacer(Modifier.width(12.dp))
            Text(L.t(R.string.health_banner, n), Modifier.weight(1f), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Icon(Icons.Rounded.ChevronRight, null, tint = Subtle)
        }
    }
}

/** Settings → Health: every feature on the TikTok version in use, what the crash guard did, and fixes. */
@Composable
fun HealthSection(initiallyExpanded: Boolean = false) {
    val ctx = LocalContext.current
    var report by remember { mutableStateOf<JSONObject?>(null) }
    var remote by remember { mutableStateOf<JSONObject?>(null) }
    LaunchedEffect(Unit) {
        report = withContext(Dispatchers.IO) { Health.latest(ctx) }
        remote = withContext(Dispatchers.IO) { RemoteConfig.cached(ctx) ?: RemoteConfig.refresh(ctx) }
    }
    val hooks = Health.hooks(report)
    val problems = Health.problems(report)
    val leftOut = Health.leftOut(report)
    val subtitle = when {
        report == null -> L.t(R.string.health_none)
        problems.isEmpty() && leftOut.isEmpty() -> L.t(R.string.health_all_ok)
        else -> L.t(R.string.health_n_problems, problems.size + leftOut.size)
    }
    val accent = if (report != null && problems.isEmpty() && leftOut.isEmpty()) Neon.Lime else Neon.Amber
    Section(Icons.Rounded.HealthAndSafety, L.t(R.string.health_title), subtitle, accent = accent, collapsible = true, initiallyExpanded = initiallyExpanded) {
        val r = report
        if (r == null) { Hint(L.t(R.string.health_none)); return@Section }
        // TikTok version, verified or not.
        val verified = RemoteConfig.isVerified(remote, r.optLong("code"))
        Row(Modifier.padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (verified == true) Icons.Rounded.Verified else Icons.Rounded.AutoFixHigh, null,
                tint = if (verified == true) Neon.Lime else Neon.Cyan, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(L.t(R.string.health_tiktok, r.optString("tiktok")), fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                Text(if (verified == true) L.t(R.string.health_verified) else L.t(R.string.health_unverified), fontSize = 12.5.sp, color = Subtle)
            }
            Text(L.t(R.string.health_updated, DateUtils.getRelativeTimeSpanString(r.optLong("time")).toString()), fontSize = 11.sp, color = Subtle)
        }
        if (r.optJSONObject("guard")?.optBoolean("bisecting") == true) Hint(L.t(R.string.health_bisecting))
        Hairline()
        // Problems first, then what works, then what's off.
        val order = listOf(HookStatus.FAILED, HookStatus.PARTIAL, HookStatus.DISABLED, HookStatus.OK, HookStatus.OFF)
        hooks.sortedBy { order.indexOf(it.optString("state")).let { i -> if (i < 0) 9 else i } }.forEach { h ->
            val state = h.optString("state")
            Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.Top) {
                Icon(stateIcon(state), null, tint = stateColor(state), modifier = Modifier.size(20.dp).padding(top = 1.dp))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(Health.featureName(h.optString("id"), h.optString("name")), fontSize = 14.5.sp, fontWeight = FontWeight.Medium)
                    val miss = h.optJSONArray("missing")
                    if (miss != null && miss.length() > 0 && state != HookStatus.OK) {
                        Text(L.t(R.string.health_missing, (0 until miss.length()).joinToString(", ") { miss.optString(it) }), fontSize = 12.sp, color = Subtle, lineHeight = 15.sp)
                    }
                }
                Text(stateLabel(h), fontSize = 12.sp, color = stateColor(state), fontWeight = FontWeight.SemiBold)
            }
        }
        val events = remember { Health.events(ctx) }
        if (events.isNotEmpty()) {
            Hairline()
            Text(L.t(R.string.health_guard_events), fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Subtle, modifier = Modifier.padding(horizontal = 10.dp))
            events.takeLast(5).reversed().forEach { e ->
                val what = when (e.optString("type")) {
                    "disabled" -> L.t(R.string.guard_disabled_title, Health.featureName(e.optString("hook"), e.optString("hook")))
                    "safe_mode" -> L.t(R.string.guard_safe_title)
                    "external" -> L.t(R.string.guard_external_title)
                    else -> e.optString("type")
                }
                Row(Modifier.padding(horizontal = 10.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(6.dp).clip(CircleShape).background(Neon.Violet))
                    Spacer(Modifier.width(8.dp))
                    Text(what, Modifier.weight(1f), fontSize = 12.5.sp)
                    Text(DateUtils.getRelativeTimeSpanString(e.optLong("at")).toString(), fontSize = 11.sp, color = Subtle)
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            com.mts.tikmod.ActionButton(Icons.Rounded.Refresh, L.t(R.string.health_rescan), Modifier.weight(1f)) {
                Prefs.resetDiscoveryCache(ctx)
                Prefs.forceRestartTikTok(ctx)
                Toast.makeText(ctx, L.t(R.string.health_rescan_done), Toast.LENGTH_LONG).show()
            }
            if (leftOut.isNotEmpty() || events.any { it.optString("type") == "disabled" }) {
                com.mts.tikmod.ActionButton(Icons.Rounded.Replay, L.t(R.string.health_second_chance), Modifier.weight(1f), accent = Neon.Violet) {
                    Health.requestGuardReset(ctx)
                    Toast.makeText(ctx, L.t(R.string.health_second_chance_done), Toast.LENGTH_LONG).show()
                }
            }
        }
        com.mts.tikmod.ActionButton(Icons.Rounded.BugReport, L.t(R.string.about_report_bug), Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp), accent = Neon.Amber) {
            com.mts.tikmod.utils.BugReport.share(ctx)
        }
    }
}

/** Settings → weekly report: on/off, and a preview of the last seven days right now. */
@Composable
fun WeeklyReportSection() {
    val ctx = LocalContext.current
    Section(Icons.Rounded.Insights, L.t(R.string.weekly_toggle), L.t(R.string.weekly_toggle_desc), accent = Neon.Violet, collapsible = true, initiallyExpanded = false) {
        ToggleRow(L.t(R.string.weekly_toggle), null, Prefs.KEY_WEEKLY_REPORT, Icons.Rounded.Insights, Neon.Violet)
        com.mts.tikmod.ActionButton(Icons.Rounded.NotificationsActive, L.t(R.string.weekly_preview), Modifier.fillMaxWidth().padding(horizontal = 6.dp), accent = Neon.Violet) {
            val week = 7L * 24 * 3600_000
            Thread {
                val p = com.mts.tikmod.report.Stats.since(ctx, System.currentTimeMillis() - week)
                com.mts.tikmod.report.WeeklyReport.send(ctx, p, 0)
            }.start()
        }
    }
}
