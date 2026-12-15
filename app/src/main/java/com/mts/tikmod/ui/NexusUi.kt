package com.mts.tikmod.ui

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mts.tikmod.BuildConfig
import com.mts.tikmod.Prefs
import com.mts.tikmod.R
import com.mts.tikmod.ghost.GhostLiveActivity
import com.mts.tikmod.guard.Health
import com.mts.tikmod.guard.RemoteConfig
import com.mts.tikmod.ui.theme.Neon
import com.mts.tikmod.utils.L
import com.mts.tikmod.utils.SessionVault
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject

/*
 * TikMod 4.12 "Nexus": a control console. Space-black field with a slow scan line, glass panels with HUD corner
 * brackets, mono read-outs, one-tap modes that say what they do, and a dock instead of a tab bar.
 */

/** Read-outs, overlines, status chips. */
val Mono: FontFamily = FontFamily.Monospace

@Composable
fun HudLabel(text: String, modifier: Modifier = Modifier, color: Color = Subtle) =
    Text(text.uppercase(), modifier, fontFamily = Mono, fontSize = 10.5.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.4.sp,
        color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)

/** HUD corner brackets drawn over a panel. */
fun Modifier.hudCorners(color: Color, len: Dp = 10.dp, inset: Dp = 7.dp, stroke: Dp = 1.5.dp): Modifier = drawWithContent {
    drawContent()
    val l = len.toPx(); val i = inset.toPx(); val s = stroke.toPx(); val w = size.width; val h = size.height
    for ((x, dx) in listOf(i to 1f, w - i to -1f)) for ((y, dy) in listOf(i to 1f, h - i to -1f)) {
        drawLine(color, Offset(x, y), Offset(x + l * dx, y), s)
        drawLine(color, Offset(x, y), Offset(x, y + l * dy), s)
    }
}

// ------------------------------------------------------------------ background

/** Deep field: drifting nebula lights, faint stars, a fine grid at the top and a slow scan line. */
@Composable
fun NexusBackground(modifier: Modifier = Modifier) {
    val t = rememberInfiniteTransition(label = "nexus")
    val drift by t.animateFloat(0f, 1f, infiniteRepeatable(tween(20000, easing = LinearEasing), RepeatMode.Reverse), label = "d")
    val scan by t.animateFloat(-0.1f, 1.1f, infiniteRepeatable(tween(9000, easing = LinearEasing)), label = "s")
    val tw by t.animateFloat(0f, 6.2832f, infiniteRepeatable(tween(6000, easing = LinearEasing)), label = "tw")
    val cs = MaterialTheme.colorScheme
    val bg = cs.background
    val ink = cs.onSurface
    val dark = Neon.isDark
    val glow = Neon.glow
    val cyan = Neon.Cyan; val violet = Neon.Violet; val pink = Neon.Pink
    val stars = remember { val r = java.util.Random(7); List(64) { floatArrayOf(r.nextFloat(), r.nextFloat(), r.nextFloat(), 0.7f + r.nextFloat() * 1.3f) } }
    Canvas(modifier.fillMaxSize()) {
        drawRect(bg)
        val w = size.width; val h = size.height
        fun light(c: Color, x: Float, y: Float, r: Float, a: Float) = drawCircle(
            Brush.radialGradient(listOf(c.copy(alpha = a), Color.Transparent), center = Offset(x, y), radius = r), radius = r, center = Offset(x, y))
        light(cyan, w * (0.08f + 0.30f * drift), -h * 0.02f, w * 0.95f, if (dark) 0.16f else 0.08f)
        light(violet, w * (0.98f - 0.25f * drift), h * 0.42f, w * 0.85f, if (dark) 0.10f else 0.05f)
        light(pink, w * (0.15f + 0.1f * drift), h * 1.02f, w * 0.75f, if (dark) 0.09f else 0.04f)
        // Grid, fading out by the middle of the screen.
        val step = 34.dp.toPx()
        val ga = if (dark) 0.045f else 0.06f
        val gh = h * 0.45f
        var x = step / 2
        while (x < w) {
            drawLine(Brush.verticalGradient(listOf(ink.copy(alpha = ga), Color.Transparent), 0f, gh), Offset(x, 0f), Offset(x, gh), 1f); x += step
        }
        var y = step / 2
        while (y < gh) { drawLine(ink.copy(alpha = ga * (1f - y / gh)), Offset(0f, y), Offset(w, y), 1f); y += step }
        if (dark) stars.forEach { s ->
            val a = 0.25f + 0.75f * (0.5f + 0.5f * kotlin.math.sin(tw + s[2] * 6.28f))
            drawCircle(ink.copy(alpha = 0.32f * a), radius = s[3], center = Offset(s[0] * w, s[1] * h))
        }
        if (glow) {
            val sy = h * scan
            val band = 90.dp.toPx()
            drawRect(Brush.verticalGradient(listOf(Color.Transparent, cyan.copy(alpha = 0.045f), Color.Transparent), sy - band, sy + band),
                topLeft = Offset(0f, sy - band), size = Size(w, band * 2))
        }
    }
}

// ------------------------------------------------------------------ home: header

@Composable
fun NexusHeader(searching: Boolean, onSearch: () -> Unit, onSettings: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(46.dp).clip(RoundedCornerShape(14.dp))
                .background(Brush.linearGradient(listOf(Color(0xFF1A1442), Color(0xFF04040A))))
                .border(1.dp, Brush.linearGradient(Neon.brand.map { it.copy(alpha = 0.7f) }), RoundedCornerShape(14.dp)),
            contentAlignment = Alignment.Center
        ) { Image(painterResource(R.drawable.ic_launcher_foreground), null, Modifier.size(64.dp)) }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text("TikMod", fontSize = 26.sp, fontWeight = FontWeight.Black, letterSpacing = (-0.8).sp,
                style = LocalTextStyle.current.copy(brush = Brush.linearGradient(listOf(MaterialTheme.colorScheme.onSurface, Neon.Cyan))))
            HudLabel("nexus · v${BuildConfig.VERSION_NAME}", color = Neon.Cyan.copy(alpha = 0.8f))
        }
        HeaderOrbButton(if (searching) Icons.Rounded.Close else Icons.Rounded.Search, L.t(R.string.search_settings), onSearch)
        Spacer(Modifier.width(8.dp))
        HeaderOrbButton(Icons.Rounded.Settings, L.t(R.string.home_system), onSettings)
    }
}

@Composable
private fun HeaderOrbButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    Box(
        Modifier.size(44.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .border(1.dp, Brush.linearGradient(listOf(Neon.Cyan.copy(alpha = 0.45f), Edge)), CircleShape)
            .pressable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) { Icon(icon, label, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(21.dp)) }
}

// ------------------------------------------------------------------ home: status console

private data class Sys(val tiktok: String, val code: Long, val verified: Boolean?, val problems: Int)

@Composable
private fun rememberSys(): State<Sys?> {
    val ctx = LocalContext.current
    return produceState<Sys?>(null) {
        value = withContext(Dispatchers.IO) {
            val r = Health.latest(ctx)
            val code = r?.optLong("code") ?: 0L
            Sys(r?.optString("tiktok").orEmpty(), code, if (code > 0) RemoteConfig.isVerified(RemoteConfig.cached(ctx), code) else null,
                Health.problems(r).size + Health.leftOut(r).size)
        }
    }
}

/** The console: module state, TikTok version and whether it's checked, features, ghost mode. Each line opens its place. */
@Composable
fun StatusConsole(active: Boolean, ghost: Boolean, onHealth: () -> Unit, onGhost: () -> Unit) {
    val sys by rememberSys()
    val cs = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(26.dp)
    Column(
        Modifier.fillMaxWidth()
            .then(if (Neon.glow) Modifier.shadow(20.dp, shape, clip = false, ambientColor = Neon.Cyan, spotColor = Neon.Violet) else Modifier)
            .clip(shape).background(cs.surfaceContainer)
            .background(Brush.linearGradient(listOf(Neon.Cyan.copy(alpha = 0.13f), Neon.Violet.copy(alpha = 0.06f), Color.Transparent)))
            .border(1.dp, Brush.linearGradient(listOf(Neon.Cyan.copy(alpha = 0.55f), Neon.Violet.copy(alpha = 0.2f), Neon.Pink.copy(alpha = 0.35f))), shape)
            .hudCorners(Neon.Cyan.copy(alpha = 0.7f))
            .padding(18.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Radar(active, 74.dp, if (active) Neon.Lime else Neon.Pink)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                HudLabel(L.t(R.string.nexus_system), color = Neon.Cyan)
                Text(L.t(if (active) R.string.status_connected else R.string.status_inactive), fontSize = 21.sp, fontWeight = FontWeight.Black,
                    letterSpacing = (-0.4).sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val p = sys?.problems ?: 0
                Text(if (p == 0) L.t(R.string.health_all_ok) else L.t(R.string.health_n_problems, p), fontSize = 12.5.sp,
                    color = if (p == 0) Neon.Lime else Neon.Amber, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.height(14.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(Brush.horizontalGradient(listOf(Neon.Cyan.copy(alpha = 0.4f), Color.Transparent))))
        Spacer(Modifier.height(6.dp))
        val s = sys
        ConsoleLine(L.t(R.string.nexus_module), "v${BuildConfig.VERSION_NAME}", if (active) Neon.Lime else Neon.Pink)
        ConsoleLine("TikTok",
            when {
                s == null || s.code == 0L -> L.t(R.string.nexus_no_tiktok)
                s.verified == true -> "${s.tiktok} · ${L.t(R.string.nexus_verified)}"
                else -> "${s.tiktok} · ${L.t(R.string.nexus_unverified)}"
            },
            if (s?.verified == true) Neon.Lime else Neon.Amber, onClick = onHealth)
        ConsoleLine(L.t(R.string.nexus_features),
            if ((s?.problems ?: 0) == 0) L.t(R.string.health_all_ok) else L.t(R.string.health_n_problems, s!!.problems),
            if ((s?.problems ?: 0) == 0) Neon.Lime else Neon.Amber, onClick = onHealth)
        ConsoleLine(L.t(R.string.ghost_title), L.t(if (ghost) R.string.state_on else R.string.state_off), if (ghost) Neon.Violet else Subtle, onClick = onGhost)
    }
}

@Composable
private fun ConsoleLine(key: String, value: String, color: Color, onClick: (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 4.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(key, fontFamily = Mono, fontSize = 12.5.sp, color = Subtle, modifier = Modifier.width(96.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Box(Modifier.size(7.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(8.dp))
        Text(value, fontFamily = Mono, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (onClick != null) Icon(Icons.Rounded.ChevronRight, null, tint = Subtle, modifier = Modifier.size(18.dp))
    }
}

/** A radar: rings, a turning sweep and a breathing core. */
@Composable
fun Radar(active: Boolean, size: Dp, core: Color, icon: ImageVector? = null) {
    val t = rememberInfiniteTransition(label = "radar")
    val a by t.animateFloat(0f, 360f, infiniteRepeatable(tween(if (active) 3200 else 9000, easing = LinearEasing)), label = "a")
    val br by t.animateFloat(0.75f, 1f, infiniteRepeatable(tween(1400), RepeatMode.Reverse), label = "b")
    val ring = Neon.Cyan
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val r = this.size.minDimension / 2
            val c = center
            for (k in 1..3) drawCircle(ring.copy(alpha = 0.10f + 0.08f * k), radius = r * k / 3f - 1f, center = c, style = Stroke(1.dp.toPx()))
            drawLine(ring.copy(alpha = 0.15f), Offset(c.x - r, c.y), Offset(c.x + r, c.y), 1f)
            drawLine(ring.copy(alpha = 0.15f), Offset(c.x, c.y - r), Offset(c.x, c.y + r), 1f)
        }
        Canvas(Modifier.fillMaxSize().rotate(a)) {
            val r = this.size.minDimension / 2
            drawArc(Brush.sweepGradient(listOf(Color.Transparent, core.copy(alpha = 0.0f), core.copy(alpha = 0.45f)), center),
                startAngle = 270f, sweepAngle = 90f, useCenter = true, topLeft = Offset(center.x - r, center.y - r), size = Size(r * 2, r * 2))
        }
        if (icon != null) Icon(icon, null, tint = core, modifier = Modifier.size(size * 0.34f))
        else Box(Modifier.size(size * 0.2f * br).clip(CircleShape).background(core))
    }
}

// ------------------------------------------------------------------ home: modes

/** A mode: what it does in one line, and one switch. Tapping the card opens its place. */
@Composable
fun ModeCard(icon: ImageVector, title: String, desc: String, on: Boolean, accent: Color, onToggle: (Boolean) -> Unit, onOpen: () -> Unit) {
    val shape = RoundedCornerShape(22.dp)
    val cs = MaterialTheme.colorScheme
    val wash by animateFloatAsState(if (on) (if (Neon.isDark) 0.20f else 0.12f) else 0f, tween(300), label = "w")
    val edge by animateColorAsState(if (on) accent.copy(alpha = 0.7f) else Edge, tween(300), label = "e")
    Row(
        Modifier.fillMaxWidth()
            .then(if (Neon.glow && on) Modifier.shadow(14.dp, shape, clip = false, ambientColor = accent, spotColor = accent) else Modifier)
            .clip(shape).background(cs.surfaceContainerHigh)
            .background(Brush.horizontalGradient(listOf(accent.copy(alpha = wash), Color.Transparent)))
            .border(1.dp, Brush.horizontalGradient(listOf(edge, Edge)), shape)
            .pressable(onClick = onOpen)
            .padding(horizontal = 14.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(contentAlignment = Alignment.Center) {
            BurstRing(on, accent, 84.dp)
            val pop by animateFloatAsState(if (on) 1f else 0.9f, spring(Spring.DampingRatioHighBouncy, Spring.StiffnessMediumLow), label = "pop")
            Box(
                Modifier.size(48.dp).graphicsLayer { scaleX = pop; scaleY = pop }.clip(RoundedCornerShape(15.dp))
                    .background(if (on) Brush.linearGradient(listOf(accent, accent.copy(alpha = 0.55f))) else Brush.linearGradient(listOf(accent.copy(alpha = 0.12f), accent.copy(alpha = 0.12f)))),
                contentAlignment = Alignment.Center
            ) { Icon(icon, null, tint = if (on) Neon.OnAccent else accent, modifier = Modifier.size(25.dp)) }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, fontSize = 16.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (on) { Spacer(Modifier.width(8.dp)); HudLabel("● " + L.t(R.string.state_on), color = accent) }
            }
            Text(desc, fontSize = 12.5.sp, color = Subtle, lineHeight = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(8.dp))
        Switch(on, onToggle, colors = SwitchDefaults.colors(checkedTrackColor = accent, checkedThumbColor = Neon.OnAccent))
    }
}

// ------------------------------------------------------------------ home: places

data class Place(val icon: ImageVector, val title: String, val desc: String, val accent: Color, val value: String?, val go: String)

/** Every place in TikMod, two per row, each with what's inside it. */
@Composable
fun PlacesGrid(places: List<Place>, onGo: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        places.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEach { p -> PlaceCard(p, Modifier.weight(1f)) { onGo(p.go) } }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun PlaceCard(p: Place, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    Column(
        modifier.height(124.dp).clip(shape).background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .background(Brush.verticalGradient(listOf(p.accent.copy(alpha = if (Neon.isDark) 0.12f else 0.07f), Color.Transparent)))
            .border(1.dp, Brush.verticalGradient(listOf(p.accent.copy(alpha = 0.40f), Edge)), shape)
            .pressable(onClick = onClick).padding(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(p.icon, null, tint = p.accent, modifier = Modifier.size(24.dp))
            Spacer(Modifier.weight(1f))
            if (p.value != null) Text(p.value, fontFamily = Mono, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = p.accent, maxLines = 1)
        }
        Spacer(Modifier.weight(1f))
        Text(p.title, fontSize = 15.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(p.desc, fontSize = 11.5.sp, color = Subtle, lineHeight = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

// ------------------------------------------------------------------ stealth: ghost mode

/** Ghost mode: one switch, and exactly what it hides from everyone. */
@Composable
fun GhostHero(on: Boolean, onToggle: (Boolean) -> Unit) {
    val shape = RoundedCornerShape(28.dp)
    val cs = MaterialTheme.colorScheme
    val accent = Neon.Violet
    Column(
        Modifier.fillMaxWidth()
            .then(if (Neon.glow && on) Modifier.shadow(22.dp, shape, clip = false, ambientColor = accent, spotColor = Neon.Cyan) else Modifier)
            .clip(shape).background(cs.surfaceContainer)
            .background(Brush.linearGradient(listOf(accent.copy(alpha = if (on) 0.26f else 0.10f), Neon.Cyan.copy(alpha = if (on) 0.08f else 0.02f), Color.Transparent)))
            .border(1.dp, Brush.linearGradient(listOf(accent.copy(alpha = if (on) 0.8f else 0.35f), Edge)), shape)
            .hudCorners(accent.copy(alpha = if (on) 0.9f else 0.4f))
            .animateContentSize()
            .padding(18.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Radar(on, 72.dp, if (on) accent else Subtle, Icons.Rounded.VisibilityOff)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                HudLabel(if (on) "● " + L.t(R.string.ghost_on_chip) else L.t(R.string.nav_stealth), color = if (on) accent else Subtle)
                Text(L.t(R.string.ghost_title), fontSize = 23.sp, fontWeight = FontWeight.Black, letterSpacing = (-0.5).sp)
                Text(L.t(R.string.ghost_sub), fontSize = 12.5.sp, color = Subtle, lineHeight = 16.sp)
            }
            Switch(on, onToggle, colors = SwitchDefaults.colors(checkedTrackColor = accent, checkedThumbColor = Neon.OnAccent))
        }
        Spacer(Modifier.height(14.dp))
        HudLabel(L.t(R.string.ghost_hides), color = if (on) accent else Subtle)
        Spacer(Modifier.height(8.dp))
        val items = listOf(
            Icons.Rounded.WifiOff to R.string.ghost_item_online, Icons.Rounded.KeyboardHide to R.string.ghost_item_typing,
            Icons.Rounded.DoneAll to R.string.ghost_item_read, Icons.Rounded.AutoStories to R.string.ghost_item_story,
            Icons.Rounded.PersonOff to R.string.ghost_item_profile, Icons.Rounded.PlayDisabled to R.string.ghost_item_views,
            Icons.Rounded.Sensors to R.string.ghost_item_live
        )
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items.chunked(2).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    row.forEach { (icon, res) -> GhostChip(icon, L.t(res), on, Modifier.weight(1f)) }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(L.t(R.string.ghost_desc), fontSize = 12.sp, color = Subtle, lineHeight = 16.sp)
    }
}

@Composable
private fun GhostChip(icon: ImageVector, text: String, on: Boolean, modifier: Modifier) {
    val c = if (on) Neon.Violet else Subtle
    Row(
        modifier.clip(RoundedCornerShape(12.dp)).background(c.copy(alpha = if (on) 0.14f else 0.06f))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(if (on) Icons.Rounded.CheckCircle else icon, null, tint = c, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(8.dp))
        Text(text, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Watch any LIVE invisibly, by channel name. */
@Composable
fun GhostWatchCard() {
    val ctx = LocalContext.current
    var handle by remember { mutableStateOf("") }
    fun go() {
        val h = handle.trim().substringAfterLast("tiktok.com/").removePrefix("@").substringBefore('/').substringBefore('?')
        if (h.isNotBlank()) GhostLiveActivity.openHandle(ctx, h)
    }
    Section(Icons.Rounded.Visibility, L.t(R.string.ghost_watch), L.t(R.string.ghost_watch_sub), accent = Neon.Violet) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                handle, { handle = it }, Modifier.weight(1f), singleLine = true,
                placeholder = { Text(L.t(R.string.ghost_watch_hint)) },
                leadingIcon = { Icon(Icons.Rounded.AlternateEmail, null) },
                textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr),
                shape = RoundedCornerShape(16.dp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { go() })
            )
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier.size(54.dp).clip(RoundedCornerShape(16.dp)).background(Brush.linearGradient(listOf(Neon.Violet, Neon.Cyan)))
                    .pressable(enabled = handle.isNotBlank()) { go() },
                contentAlignment = Alignment.Center
            ) { Icon(Icons.Rounded.PlayArrow, L.t(R.string.ghost_watch), tint = Neon.OnAccent) }
        }
    }
}

// ------------------------------------------------------------------ LIVE: private LIVEs with the user's sign-in

/** Consent for using the TikTok sign-in (asked with the full explanation); turning it off deletes it at once. */
@Composable
fun SessionCard() {
    val ctx = LocalContext.current
    var on by remember { mutableStateOf(Prefs.bool(ctx, Prefs.KEY_LIVE_USE_SESSION)) }
    var has by remember { mutableStateOf(SessionVault.has(ctx)) }
    var ask by remember { mutableStateOf(false) }
    LaunchedEffect(on) { while (on && !has) { delay(2000); has = SessionVault.has(ctx) } }
    Section(Icons.Rounded.Key, L.t(R.string.session_title), L.t(R.string.session_sub), accent = Neon.Lime, badge = L.t(R.string.tag_new)) {
        ToggleRowRaw(
            L.t(R.string.session_title),
            if (!on) L.t(R.string.session_sub) else if (has) L.t(R.string.session_state_ready) else L.t(R.string.session_state_waiting),
            on, Icons.Rounded.EnhancedEncryption, Neon.Lime
        ) { v ->
            if (v) ask = true
            else {
                on = false; Prefs.setBool(ctx, Prefs.KEY_LIVE_USE_SESSION, false)
                SessionVault.clear(ctx); has = false
                Toast.makeText(ctx, L.t(R.string.session_deleted), Toast.LENGTH_SHORT).show()
            }
        }
    }
    if (ask) AlertDialog(
        onDismissRequest = { ask = false },
        icon = { Icon(Icons.Rounded.EnhancedEncryption, null, tint = Neon.Lime) },
        title = { Text(L.t(R.string.session_consent_q)) },
        text = { Text(L.t(R.string.session_desc), fontSize = 13.5.sp, lineHeight = 19.sp, modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) },
        confirmButton = {
            TextButton({ on = true; Prefs.setBool(ctx, Prefs.KEY_LIVE_USE_SESSION, true); ask = false }) { Text(L.t(R.string.session_consent), fontWeight = FontWeight.Bold) }
        },
        dismissButton = { TextButton({ ask = false }) { Text(L.t(R.string.action_cancel)) } }
    )
}

// ------------------------------------------------------------------ settings: keep this TikTok version

/** Blocks Play Store updates of TikTok, with whether the installed version is checked and a newer checked one exists. */
@Composable
fun UpdateBlockSection() {
    val ctx = LocalContext.current
    val sys by rememberSys()
    val newer by produceState(false) {
        value = withContext(Dispatchers.IO) {
            val code = Health.latest(ctx)?.optLong("code") ?: 0L
            val v = RemoteConfig.cached(ctx)?.optJSONArray("verified")
            code > 0 && v != null && (0 until v.length()).any { (v.optJSONObject(it)?.optLong("code") ?: 0L) > code }
        }
    }
    var on by remember { mutableStateOf(Prefs.bool(ctx, Prefs.KEY_BLOCK_TT_UPDATES)) }
    Section(Icons.Rounded.UpdateDisabled, L.t(R.string.tt_updates_title), L.t(R.string.tt_updates_sub), accent = Neon.Cyan, badge = L.t(R.string.tag_new)) {
        ToggleRowRaw(
            L.t(R.string.tt_updates_title),
            if (on && !sys?.tiktok.isNullOrBlank()) L.t(R.string.tt_updates_on, sys!!.tiktok) else L.t(R.string.tt_updates_desc),
            on, Icons.Rounded.Lock, Neon.Cyan
        ) { on = it; Prefs.setBool(ctx, Prefs.KEY_BLOCK_TT_UPDATES, it) }
        if (sys?.verified == true) StatusLine(Icons.Rounded.Verified, L.t(R.string.tt_updates_verified), Neon.Lime)
        if (newer) StatusLine(Icons.Rounded.NewReleases, L.t(R.string.tt_updates_newer), Neon.Amber)
        Hint(L.t(R.string.tt_updates_scope))
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(L.t(R.string.tt_updates_play), fontSize = 12.5.sp, color = Subtle, lineHeight = 16.sp, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            com.mts.tikmod.ActionButton(Icons.Rounded.Shop, L.t(R.string.tt_updates_open_play)) {
                val pkg = "com.zhiliaoapp.musically"
                runCatching {
                    ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg")).setPackage("com.android.vending").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }.onFailure {
                    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }
            }
        }
    }
}

@Composable
private fun StatusLine(icon: ImageVector, text: String, color: Color) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = color, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(10.dp))
        Text(text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = color)
    }
}
