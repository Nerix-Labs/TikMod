package com.mts.tikmod

import com.mts.tikmod.utils.L

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.format.DateUtils
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.mts.tikmod.live.LiveWatchService
import com.mts.tikmod.ui.*
import com.mts.tikmod.ui.theme.Neon
import com.mts.tikmod.ui.theme.ThemeMode
import com.mts.tikmod.ui.theme.TikModTheme
import com.mts.tikmod.utils.TikModDownloader
import com.mts.tikmod.updates.Changelog
import com.mts.tikmod.updates.Updater
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.graphics.graphicsLayer
import org.json.JSONObject

class MainActivity : ComponentActivity() {
    private var startTab by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.initDefaultsIfNeeded(this)
        enableEdgeToEdge()
        startTab = intent?.getStringExtra("tab")
        LiveWatchService.sync(this)
        // TikMod's animations at least at normal speed, even when the phone's animation speed is turned up (see Motion).
        setContent(parent = com.mts.tikmod.ui.Motion.recomposer(this)) {
            var themeKey by remember { mutableStateOf(Prefs.string(this, Prefs.KEY_UI_THEME)) }
            val mode = when (themeKey) { "dynamic" -> ThemeMode.DYNAMIC; "system" -> ThemeMode.SYSTEM; "studio" -> ThemeMode.STUDIO; else -> ThemeMode.NEON }
            TikModTheme(mode) {
                // Re-read every string and flip the layout direction when the language changes.
                key(L.revision) {
                    CompositionLocalProvider(LocalLayoutDirection provides if (L.isRtl()) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                        TikModApp(startTab, onThemeChange = { themeKey = it })
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        startTab = intent.getStringExtra("tab")
    }
}

private enum class Screen(val icon: ImageVector, private val labelRes: Int, private val tint: () -> Color) {
    HOME(Icons.Rounded.Hub, R.string.nav_home, { Neon.Cyan }),
    MEDIA(Icons.Rounded.PermMedia, R.string.nav_media, { Neon.Cyan }),
    LIVE(Icons.Rounded.Sensors, R.string.nav_live, { Neon.Pink }),
    STEALTH(Icons.Rounded.VisibilityOff, R.string.nav_stealth, { Neon.Violet }),
    FEED(Icons.Rounded.AutoAwesome, R.string.nav_feed, { Neon.Amber });

    // Resolved when used, so they follow the current language and theme.
    val label: String get() = L.t(labelRes)
    val accent: Color get() = tint()
}

@Composable
private fun TikModApp(startTab: String?, onThemeChange: (String) -> Unit) {
    val ctx = LocalContext.current
    var screen by rememberSaveable { mutableStateOf(Screen.HOME) }
    // "Stop the addiction" settings open as a page inside the Feed tab.
    var focusOpen by rememberSaveable { mutableStateOf(false) }
    // Media: 0 downloads, 1 stories, 2 watch history.
    var mediaTab by rememberSaveable { mutableIntStateOf(0) }
    // Settings open as a page from Home's gear.
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    androidx.activity.compose.BackHandler(enabled = screen == Screen.HOME && settingsOpen) { settingsOpen = false }
    LaunchedEffect(startTab) {
        if (startTab == "live") screen = Screen.LIVE
        if (startTab == "focus") { screen = Screen.FEED; focusOpen = true }
        if (startTab == "stories") { screen = Screen.MEDIA; mediaTab = 1 }
        if (startTab == "watch") { screen = Screen.MEDIA; mediaTab = 2 }
        if (startTab == "stealth") screen = Screen.STEALTH
        if (startTab == "health") { screen = Screen.HOME; settingsOpen = true }
    }
    androidx.activity.compose.BackHandler(enabled = screen == Screen.FEED && focusOpen) { focusOpen = false }
    // Back from any other tab goes Home first.
    androidx.activity.compose.BackHandler(enabled = screen != Screen.HOME && !(screen == Screen.FEED && focusOpen)) { screen = Screen.HOME }
    val active = remember { Prefs.isModuleActive(ctx) }
    // "What's new" opens by itself once after every update; the history sheet from Home → Updates.
    var showWhatsNew by remember { mutableStateOf(Updater.shouldShowWhatsNew(ctx) && Changelog.forVersion(BuildConfig.VERSION_NAME) != null) }
    var showHistory by remember { mutableStateOf(false) }
    var introDone by remember { mutableStateOf(com.mts.tikmod.ui.BootIntro.played) }
    LaunchedEffect(Unit) { Updater.checkIfDue(ctx, Prefs.bool(ctx, Prefs.KEY_AUTO_UPDATE_CHECK)) }

    // No Scaffold/Surface here, so set the default text color explicitly (otherwise it's black in dark mode).
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
    Box(Modifier.fillMaxSize()) {
        com.mts.tikmod.ui.NexusBackground()
        AnimatedContent(
            targetState = screen,
            transitionSpec = {
                val dir = if (targetState.ordinal > initialState.ordinal) 1 else -1
                (slideInHorizontally(tween(380, easing = FastOutSlowInEasing)) { -it / 5 * dir } + fadeIn(tween(300))) togetherWith
                    (slideOutHorizontally(tween(300)) { it / 5 * dir } + fadeOut(tween(200)))
            },
            label = "screens"
        ) { s ->
            val scroll = rememberScrollState()
            Box(Modifier.fillMaxSize()) {
            Column(
                Modifier.fillMaxSize().verticalScroll(scroll)
                    .statusBarsPadding().padding(horizontal = 16.dp).padding(top = 8.dp, bottom = 120.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                when (s) {
                    Screen.HOME -> if (settingsOpen) SettingsScreen({ settingsOpen = false }, onThemeChange, expandHealth = startTab == "health") { showHistory = true }
                    else HomeScreen(active, onShowHistory = { showHistory = true }, onOpenSettings = { settingsOpen = true },
                        onGo = { tab ->
                            when (tab) {
                                "downloads" -> { mediaTab = 0; screen = Screen.MEDIA }
                                "stories" -> { mediaTab = 1; screen = Screen.MEDIA }
                                "watch" -> { mediaTab = 2; screen = Screen.MEDIA }
                                "live" -> screen = Screen.LIVE
                                "chat", "stealth" -> screen = Screen.STEALTH
                                "feed" -> { focusOpen = false; screen = Screen.FEED }
                                "focus" -> { focusOpen = true; screen = Screen.FEED }
                                "home", "health", "settings" -> settingsOpen = true
                            }
                        })
                    Screen.MEDIA -> {
                        Appear(0) {
                            Segmented(listOf(
                                Opt("0", L.t(R.string.nav_downloads), Icons.Rounded.Download),
                                Opt("1", L.t(R.string.stories_title), Icons.Rounded.AutoStories),
                                Opt("2", L.t(R.string.watch_title), Icons.Rounded.Restore)
                            ), mediaTab.toString(), Neon.Cyan) { mediaTab = it.toInt() }
                        }
                        when (mediaTab) {
                            1 -> StoriesScreen(onBack = null)
                            2 -> WatchHistoryScreen { mediaTab = 0 }
                            else -> DownloadsScreen(onOpenWatch = { mediaTab = 2 })
                        }
                    }
                    Screen.LIVE -> LiveScreen()
                    Screen.STEALTH -> StealthScreen()
                    Screen.FEED -> if (focusOpen) FocusScreen { focusOpen = false } else FeedScreen { focusOpen = true }
                }
            }
            // Once the big title has scrolled away, a compact bar keeps the place's name (tap: back to the top).
            val title = when {
                s == Screen.HOME && settingsOpen -> L.t(R.string.home_system)
                s == Screen.HOME -> "TikMod"
                s == Screen.MEDIA && mediaTab == 1 -> L.t(R.string.stories_title)
                s == Screen.MEDIA && mediaTab == 2 -> L.t(R.string.watch_title)
                s == Screen.FEED && focusOpen -> L.t(R.string.focus_title)
                else -> s.label
            }
            val scope = rememberCoroutineScope()
            val scrolled by remember { derivedStateOf { scroll.value > 300 } }
            CompactTopBar(title, s.accent, visible = scrolled) { scope.launch { scroll.animateScrollTo(0) } }
            }
        }
        Box(
            Modifier.align(Alignment.TopCenter).fillMaxWidth().windowInsetsTopHeight(WindowInsets.statusBars)
                .background(MaterialTheme.colorScheme.background.copy(alpha = 0.94f))
        )
        FloatingNav(screen, Modifier.align(Alignment.BottomCenter)) { screen = it }
        com.mts.tikmod.ui.BootIntroOverlay { introDone = true }
    }
    // "What's new" waits for the intro to finish.
    if (showWhatsNew && introDone) Changelog.forVersion(BuildConfig.VERSION_NAME)?.let { v ->
        WhatsNewSheet(v) { showWhatsNew = false; Updater.markWhatsNewSeen(ctx) }
    }
    if (showHistory) HistorySheet { showHistory = false }
    }
}

// ================================================================== navigation

/** Slides in under the status bar once the page's big title is gone; tapping it scrolls back to the top. */
@Composable
private fun CompactTopBar(title: String, accent: Color, visible: Boolean, onTap: () -> Unit) {
    AnimatedVisibility(visible, enter = slideInVertically { -it } + fadeIn(), exit = slideOutVertically { -it } + fadeOut()) {
        val cs = MaterialTheme.colorScheme
        Row(
            Modifier.fillMaxWidth().background(cs.background.copy(alpha = 0.96f))
                .clickable(remember { MutableInteractionSource() }, null, onClick = onTap)
                .statusBarsPadding().height(52.dp).padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(accent))
            Spacer(Modifier.width(10.dp))
            Text(title, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.2).sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = if (Neon.glow) LocalTextStyle.current.copy(brush = Brush.linearGradient(listOf(Color.White, accent))) else LocalTextStyle.current,
                modifier = Modifier.weight(1f))
            Icon(Icons.Rounded.KeyboardArrowUp, null, tint = Subtle)
        }
        Box(Modifier.fillMaxWidth().padding(top = 0.dp).height(1.dp).background(Brush.horizontalGradient(listOf(Color.Transparent, accent.copy(alpha = 0.5f), Color.Transparent))))
    }
}

@Composable
private fun FloatingNav(current: Screen, modifier: Modifier = Modifier, onSelect: (Screen) -> Unit) {
    // The dock: a floating glass capsule. The current place opens into a lit pill with its name; the rest stay icons.
    val cs = MaterialTheme.colorScheme
    val glow = Neon.glow
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    Column(
        modifier.fillMaxWidth()
            .background(Brush.verticalGradient(listOf(cs.background.copy(alpha = 0f), cs.background.copy(alpha = 0.85f), cs.background)))
            .padding(top = 22.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        val shape = RoundedCornerShape(30.dp)
        Row(
            Modifier.padding(horizontal = 14.dp).fillMaxWidth()
                .then(if (glow) Modifier.shadow(24.dp, shape, clip = false, ambientColor = Neon.Cyan, spotColor = Neon.Violet) else Modifier)
                .clip(shape)
                .background(cs.surfaceContainerHigh.copy(alpha = 0.97f))
                .border(1.dp, Brush.linearGradient(listOf(Neon.Cyan.copy(alpha = 0.45f), Neon.Violet.copy(alpha = 0.18f), Neon.Pink.copy(alpha = 0.40f))), shape)
                .padding(6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Screen.entries.forEach { s ->
                val on = s == current
                val fg by animateColorAsState(if (on) Neon.OnAccent else Subtle, tween(250), label = "fg")
                Row(
                    Modifier.then(if (on) Modifier.weight(1f) else Modifier)
                        .height(50.dp).clip(RoundedCornerShape(25.dp))
                        .background(if (on) Brush.linearGradient(listOf(s.accent, if (s.accent == Neon.Violet) Neon.Cyan else Neon.Violet)) else Brush.linearGradient(listOf(Color.Transparent, Color.Transparent)))
                        .clickable(remember { MutableInteractionSource() }, null) {
                            if (!on) haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                            onSelect(s)
                        }
                        .animateContentSize(spring(Spring.DampingRatioLowBouncy, Spring.StiffnessMediumLow))
                        .padding(horizontal = if (on) 14.dp else 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    val pop by animateFloatAsState(if (on) 1.18f else 1f, spring(Spring.DampingRatioHighBouncy, Spring.StiffnessLow), label = "pop")
                    Icon(s.icon, s.label, tint = fg, modifier = Modifier.size(22.dp).graphicsLayer { scaleX = pop; scaleY = pop; rotationZ = (pop - 1f) * -40f })
                    if (on) {
                        Spacer(Modifier.width(8.dp))
                        Text(s.label, color = fg, fontSize = 13.5.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        Spacer(Modifier.navigationBarsPadding().height(12.dp))
    }
}

@Composable
internal fun ScreenTitle(title: String, subtitle: String, accent: Color) {
    Column(Modifier.padding(horizontal = 6.dp).padding(top = 8.dp, bottom = 2.dp)) {
        com.mts.tikmod.ui.HudLabel("tikmod // " + title, color = accent.copy(alpha = 0.85f))
        Spacer(Modifier.height(4.dp))
        Text(title, style = if (Neon.glow) MaterialTheme.typography.headlineMedium.copy(brush = Brush.linearGradient(listOf(MaterialTheme.colorScheme.onSurface, accent)))
            else MaterialTheme.typography.headlineMedium)
        Text(subtitle, fontSize = 14.sp, color = Subtle, lineHeight = 19.sp, modifier = Modifier.padding(top = 4.dp))
        Box(Modifier.padding(top = 10.dp).width(64.dp).height(2.dp).clip(CircleShape).background(Brush.horizontalGradient(listOf(accent, Color.Transparent))))
    }
}

// ================================================================== HOME

/** Opens a channel's LIVE in TikTok (the browser when TikTok isn't installed). */
internal fun openLive(ctx: android.content.Context, handle: String) = openInTikTok(ctx, "https://www.tiktok.com/@${handle.removePrefix("@")}/live")

/** Opens a channel's profile in TikTok. */
internal fun openProfile(ctx: android.content.Context, handle: String) = openInTikTok(ctx, "https://www.tiktok.com/@${handle.removePrefix("@")}")

internal fun openInTikTok(ctx: android.content.Context, url: String) {
    val view = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    for (pkg in com.mts.tikmod.utils.TikTokApps.installed(ctx)) {
        if (runCatching { ctx.startActivity(Intent(view).setPackage(pkg)); true }.getOrDefault(false)) return
    }
    runCatching { ctx.startActivity(view) }
}

private fun greeting(): String = when (java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)) {
    in 5..11 -> L.t(R.string.greet_morning)
    in 12..16 -> L.t(R.string.greet_afternoon)
    in 17..21 -> L.t(R.string.greet_evening)
    else -> L.t(R.string.greet_night)
}

private fun HomeLiveState(ctx: android.content.Context): List<Pair<String, JSONObject>> {
    val st = Prefs.readAutoLiveState(ctx)
    return st.keys().asSequence().mapNotNull { k -> st.optJSONObject(k)?.let { k to it } }
        .filter { (k, o) -> !k.startsWith("_") && o.optString("status") == "recording" }.toList()
}

@Composable
private fun HomeScreen(active: Boolean, onShowHistory: () -> Unit, onOpenSettings: () -> Unit, onGo: (String) -> Unit) {
    val ctx = LocalContext.current
    var searching by rememberSaveable { mutableStateOf(false) }
    var ghost by remember { mutableStateOf(Prefs.isGhost(ctx)) }
    var autoLive by remember { mutableStateOf(Prefs.bool(ctx, Prefs.KEY_AUTO_LIVE)) }
    var ads by remember { mutableStateOf(Prefs.bool(ctx, Prefs.KEY_REMOVE_ADS)) }
    // "Stop the addiction" here is its main switch: off = nothing of it works (schedule, bedtime, smart mode included).
    var focus by remember { mutableStateOf(com.mts.tikmod.focus.Focus.state(ctx).let { it.master && (it.active || it.armed.isNotEmpty()) }) }
    val d by com.mts.tikmod.ui.rememberBento()

    // The console: brand, search and settings, then the system read-out.
    Appear(0) { com.mts.tikmod.ui.NexusHeader(searching, onSearch = { searching = !searching }, onSettings = onOpenSettings) }
    AnimatedVisibility(searching, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) { SettingsSearch(onGo) }
    (Updater.status as? Updater.Status.Available)?.let { st ->
        Appear(1) { UpdateBanner(st.release) { onShowHistory() } }
    }
    if (!active) Appear(1) {
        Section(Icons.Rounded.WarningAmber, L.t(R.string.setup_title), L.t(R.string.setup_subtitle), accent = Neon.Amber) {
            Text(L.t(R.string.setup_steps), fontSize = 13.sp, lineHeight = 21.sp, modifier = Modifier.padding(horizontal = 10.dp))
        }
    }
    Appear(1) { com.mts.tikmod.ui.StatusConsole(active, ghost, onHealth = { onGo("health") }, onGhost = { onGo("stealth") }) }
    if (d.recording.isNotEmpty()) Appear(2) { com.mts.tikmod.ui.LiveNowCard(d.recording) { onGo("live") } }

    Appear(2) { SectionLabel(L.t(R.string.nexus_modes)) }
    Appear(3) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            com.mts.tikmod.ui.ModeCard(Icons.Rounded.VisibilityOff, L.t(R.string.ghost_title), L.t(R.string.mode_ghost_desc), ghost, Neon.Violet,
                onToggle = { ghost = it; Prefs.setBool(ctx, Prefs.KEY_GHOST_MODE, it) }, onOpen = { onGo("stealth") })
            com.mts.tikmod.ui.ModeCard(Icons.Rounded.FiberManualRecord, L.t(R.string.live_auto_title), L.t(R.string.mode_live_desc), autoLive, Neon.Pink,
                onToggle = { autoLive = it; Prefs.setBool(ctx, Prefs.KEY_AUTO_LIVE, it); LiveWatchService.sync(ctx) }, onOpen = { onGo("live") })
            com.mts.tikmod.ui.ModeCard(Icons.Rounded.Block, L.t(R.string.feed_ads), L.t(R.string.mode_ads_desc), ads, Neon.Amber,
                onToggle = { ads = it; Prefs.setBool(ctx, Prefs.KEY_REMOVE_ADS, it) }, onOpen = { onGo("feed") })
            com.mts.tikmod.ui.ModeCard(Icons.Rounded.SelfImprovement, L.t(R.string.focus_title), L.t(R.string.mode_focus_desc), focus, Neon.Lime,
                onToggle = {
                    focus = it
                    // On with nothing set up: the smart mode (calms the feed the longer you scroll), as this card always did.
                    if (it && com.mts.tikmod.focus.Focus.armed(ctx).isEmpty()) Prefs.setBool(ctx, Prefs.KEY_FOCUS_DYNAMIC, true)
                    com.mts.tikmod.focus.Focus.setMaster(ctx, it)
                }, onOpen = { onGo("focus") })
        }
    }

    Appear(4) { SectionLabel(L.t(R.string.nexus_places)) }
    Appear(4) {
        com.mts.tikmod.ui.PlacesGrid(listOf(
            com.mts.tikmod.ui.Place(Icons.Rounded.Download, L.t(R.string.nav_downloads), L.t(R.string.place_downloads_desc), Neon.Cyan, "${d.downloads}", "downloads"),
            com.mts.tikmod.ui.Place(Icons.Rounded.AutoStories, L.t(R.string.stories_title), L.t(R.string.place_stories_desc), Neon.Pink, "${d.storyCount}", "stories"),
            com.mts.tikmod.ui.Place(Icons.Rounded.Restore, L.t(R.string.watch_title), L.t(R.string.place_history_desc), Neon.Cyan, "${d.watchToday}", "watch"),
            com.mts.tikmod.ui.Place(Icons.Rounded.Sensors, L.t(R.string.nav_live), L.t(R.string.place_live_desc), Neon.Pink, "${d.channels}", "live"),
            com.mts.tikmod.ui.Place(Icons.Rounded.VisibilityOff, L.t(R.string.nav_stealth), L.t(R.string.place_stealth_desc), Neon.Violet, null, "stealth"),
            com.mts.tikmod.ui.Place(Icons.Rounded.AutoAwesome, L.t(R.string.nav_feed), L.t(R.string.place_feed_desc), Neon.Amber, "%,d".format(d.ads), "feed"),
            com.mts.tikmod.ui.Place(Icons.Rounded.Settings, L.t(R.string.home_system), L.t(R.string.place_settings_desc), Neon.Lime, null, "settings")
        ), onGo)
    }
}

@Composable
private fun HeaderButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    Box(
        Modifier.size(46.dp).clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .border(1.dp, Edge, CircleShape)
            .pressable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) { Icon(icon, label, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(22.dp)) }
}

/** Settings page (gear on Home): language, look, management, tweaks, updates, about. */
@Composable
private fun SettingsScreen(onBack: () -> Unit, onThemeChange: (String) -> Unit, expandHealth: Boolean = false, onShowHistory: () -> Unit) {
    Appear(0) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, L.t(R.string.action_back)) }
            Text(L.t(R.string.home_system), style = MaterialTheme.typography.headlineMedium)
        }
    }
    Appear(1) { com.mts.tikmod.ui.HealthSection(initiallyExpanded = expandHealth) }
    Appear(1) { com.mts.tikmod.ui.UpdateBlockSection() }
    Appear(1) { com.mts.tikmod.ui.WeeklyReportSection() }
    Appear(1) { SystemSection(onThemeChange, onShowHistory) }
}

@Composable
private fun SystemSection(onThemeChange: (String) -> Unit, onShowHistory: () -> Unit) {
    val ctx = LocalContext.current
    val createFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri?.let {
            runCatching {
                ctx.contentResolver.openOutputStream(it)?.use { s -> s.write(Prefs.exportToJson(ctx).toByteArray()) }
                Toast.makeText(ctx, L.t(R.string.toast_settings_exported), Toast.LENGTH_SHORT).show()
            }
        }
    }
    val openFile = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let {
            runCatching {
                val json = ctx.contentResolver.openInputStream(it)?.bufferedReader()?.use { r -> r.readText() }
                if (json != null && Prefs.importFromJson(ctx, json)) Toast.makeText(ctx, L.t(R.string.toast_settings_imported), Toast.LENGTH_SHORT).show()
            }
        }
    }
    LanguageSection()
    Section(Icons.Rounded.Palette, L.t(R.string.sys_look), accent = Neon.Violet) {
        SegmentedPref(L.t(R.string.sys_theme), Prefs.KEY_UI_THEME, listOf(
            Opt("neon", L.t(R.string.theme_neon), Icons.Rounded.Bolt), Opt("studio", L.t(R.string.theme_studio), Icons.Rounded.Tonality),
            Opt("dynamic", "You", Icons.Rounded.ColorLens), Opt("system", L.t(R.string.theme_system), Icons.Rounded.Contrast)
        ), accent = Neon.Violet, onChange = onThemeChange)
    }
    Section(Icons.Rounded.Tune, L.t(R.string.sys_manage), L.t(R.string.sys_manage_sub), accent = Neon.Cyan, collapsible = true, initiallyExpanded = false) {
        ToggleRow(L.t(R.string.sys_unrestrict), L.t(R.string.sys_unrestrict_desc), Prefs.KEY_UNRESTRICT_ALL, Icons.Rounded.Screenshot, Neon.Lime)
        Hairline()
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionButton(Icons.Rounded.Upload, L.t(R.string.sys_export), Modifier.weight(1f)) { createFile.launch("tikmod_config.json") }
            ActionButton(Icons.Rounded.FileOpen, L.t(R.string.sys_import), Modifier.weight(1f)) { openFile.launch("application/json") }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionButton(Icons.Rounded.CleaningServices, L.t(R.string.sys_reset_cache), Modifier.weight(1f)) {
                Prefs.resetDiscoveryCache(ctx); Toast.makeText(ctx, L.t(R.string.toast_cache_reset), Toast.LENGTH_SHORT).show()
            }
            ActionButton(Icons.Rounded.RestartAlt, L.t(R.string.sys_restart_tiktok), Modifier.weight(1f), accent = Neon.Pink) {
                Prefs.forceRestartTikTok(ctx); Toast.makeText(ctx, L.t(R.string.toast_tiktok_restart), Toast.LENGTH_SHORT).show()
            }
        }
        Hint(L.t(R.string.sys_hint))
    }
    Section(Icons.Rounded.Tune, L.t(R.string.tweaks_title), L.t(R.string.tweaks_sub), accent = Neon.Lime, collapsible = true, initiallyExpanded = false) {
        ToggleRow(L.t(R.string.tweak_screen_on), L.t(R.string.tweak_screen_on_desc), Prefs.KEY_KEEP_SCREEN_ON, Icons.Rounded.ScreenLockPortrait, Neon.Lime)
        ToggleRow(L.t(R.string.tweak_haptics), L.t(R.string.tweak_haptics_desc), Prefs.KEY_HAPTICS_OFF, Icons.Rounded.Vibration, Neon.Lime)
        ToggleRow(L.t(R.string.tweak_links), L.t(R.string.tweak_links_desc), Prefs.KEY_EXTERNAL_LINKS, Icons.Rounded.OpenInBrowser, Neon.Lime)
    }
    UpdatesSection(onShowHistory)
    AboutCard()
}

/** Manual language choice: follow the phone, or one of the bundled translations. */
@Composable
private fun LanguageSection() {
    val ctx = LocalContext.current
    var open by remember { mutableStateOf(false) }
    val current = L.language()
    val currentName = L.LANGUAGES.firstOrNull { it.first == current }?.second ?: L.t(R.string.language_system)
    GlassCard(padding = 0.dp) {
        Row(
            Modifier.fillMaxWidth().clickable { open = true }.padding(18.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconTile(Icons.Rounded.Translate, Neon.Cyan, 44.dp)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(L.t(R.string.language_title), fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Text(currentName, fontSize = 13.sp, color = Subtle)
            }
            Icon(Icons.Rounded.UnfoldMore, null, tint = Subtle)
        }
    }
    if (open) Panel(onDismiss = { open = false }) {
        Text(L.t(R.string.language_title), fontSize = 24.sp, fontWeight = FontWeight.Black)
        Spacer(Modifier.height(12.dp))
        (listOf(L.SYSTEM to L.t(R.string.language_system)) + L.LANGUAGES).forEach { (tag, name) ->
            val on = tag == current
            Row(
                Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(16.dp))
                    .background(if (on) Neon.Cyan.copy(alpha = 0.14f) else Color.Transparent)
                    .clickable { open = false; if (!on) L.setLanguage(ctx, tag) }
                    .padding(horizontal = 14.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (tag == L.SYSTEM) { Icon(Icons.Rounded.PhoneAndroid, null, tint = if (on) Neon.Cyan else Subtle, modifier = Modifier.size(20.dp)); Spacer(Modifier.width(10.dp)) }
                Text(name, Modifier.weight(1f), fontSize = 15.5.sp, fontWeight = if (on) FontWeight.Bold else FontWeight.Medium)
                if (on) Icon(Icons.Rounded.Check, null, tint = Neon.Cyan, modifier = Modifier.size(20.dp))
            }
        }
    }
}

@Composable
private fun AboutCard() {
    val ctx = LocalContext.current
    GlassCard(padding = 18.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(48.dp).clip(RoundedCornerShape(15.dp))
                    .background(Brush.linearGradient(listOf(Neon.Cyan, Neon.Violet, Neon.Pink))),
                contentAlignment = Alignment.Center
            ) { Text("N", fontSize = 24.sp, fontWeight = FontWeight.Black, color = Neon.OnAccent) }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text("Nerix Labs", fontSize = 17.sp, fontWeight = FontWeight.Black)
                Text(L.t(R.string.about_line, BuildConfig.VERSION_NAME), fontSize = 12.5.sp, color = Subtle)
            }
            IconButton(onClick = {
                runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/Nerix-Labs/TikMod")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }) { Icon(Icons.Rounded.Code, L.t(R.string.about_source), tint = Neon.Cyan) }
        }
        Spacer(Modifier.height(12.dp))
        // Versions, hook status of the last TikTok start and the recent log, to the share sheet.
        ActionButton(Icons.Rounded.BugReport, L.t(R.string.about_report_bug), Modifier.fillMaxWidth(), accent = Neon.Amber) {
            com.mts.tikmod.utils.BugReport.share(ctx)
        }
    }
}

@Composable
internal fun ActionButton(icon: ImageVector, text: String, modifier: Modifier = Modifier, accent: Color = Neon.Cyan, onClick: () -> Unit) {
    Row(
        modifier.height(48.dp).clip(RoundedCornerShape(16.dp))
            .background(accent.copy(alpha = 0.12f)).border(1.dp, accent.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
            .pressable(onClick = onClick).padding(horizontal = 10.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, tint = accent, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(text, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

// ================================================================== DOWNLOADS

@Composable
private fun DownloadsScreen(onOpenWatch: () -> Unit) {
    val ctx = LocalContext.current
    val d by rememberBento()
    Appear(0) { ScreenTitle(L.t(R.string.nav_downloads), L.t(R.string.dl_subtitle), Neon.Cyan) }
    // The everyday choices as tiles: tap to switch / to go to the next option.
    Appear(1) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TileRow {
                SwitchTile(Icons.Rounded.Download, L.t(R.string.dl_engine_toggle), Prefs.KEY_REMOVE_WATERMARK, Neon.Cyan,
                    sub = L.p(R.plurals.history_items, d.downloads), height = 210.dp) { Prefs.setForceDownloadEnabled(ctx, it) }
                WatchTile(d) { onOpenWatch() }
            }
            TileRow {
                CycleTile(Icons.Rounded.HighQuality, L.t(R.string.dl_quality), Prefs.KEY_DOWNLOAD_QUALITY, listOf(
                    Prefs.DOWNLOAD_QUALITY_MAX to L.t(R.string.dl_quality_max), Prefs.DOWNLOAD_QUALITY_HD to "HD", Prefs.DOWNLOAD_QUALITY_SD to L.t(R.string.dl_quality_sd)
                ), Neon.Cyan)
                CycleTile(Icons.Rounded.Movie, L.t(R.string.dl_codec), Prefs.KEY_VIDEO_CODEC, listOf(
                    Prefs.VIDEO_CODEC_BEST to "H.265", Prefs.VIDEO_CODEC_H264 to "H.264"
                ), Neon.Violet)
            }
            TileRow {
                CycleTile(Icons.Rounded.Share, L.t(R.string.share_default), Prefs.KEY_SHARE_MODE, listOf(
                    Prefs.SHARE_MODE_MEDIA to L.t(R.string.share_mode_file), Prefs.SHARE_MODE_MEDIA_LINK to L.t(R.string.share_mode_file_link),
                    Prefs.SHARE_MODE_LINK to L.t(R.string.share_mode_link)
                ), Neon.Pink)
                CycleTile(Icons.Rounded.FolderOpen, L.t(R.string.files_folder), Prefs.KEY_SAVE_LOCATION, listOf(
                    Prefs.SAVE_LOCATION_MOVIES to "Movies", Prefs.SAVE_LOCATION_DCIM to "DCIM", Prefs.SAVE_LOCATION_DOWNLOAD to "Download"
                ), Neon.Amber)
            }
            TileRow {
                SwitchTile(Icons.Rounded.Collections, L.t(R.string.card_photos), Prefs.KEY_DOWNLOAD_PHOTOS, Neon.Violet)
                SwitchTile(Icons.Rounded.MusicNote, L.t(R.string.card_audio), Prefs.KEY_DOWNLOAD_AUDIO, Neon.Lime)
            }
            TileRow {
                SwitchTile(Icons.Rounded.Wifi, L.t(R.string.dl_wifi_only), Prefs.KEY_DL_WIFI_ONLY, Neon.Cyan)
                SwitchTile(Icons.Rounded.Event, L.t(R.string.dl_post_date), Prefs.KEY_DL_POST_DATE, Neon.Amber)
            }
        }
    }
    Appear(2) { DownloadModeCard() }
    Appear(2) { HistorySection() }
    Appear(3) { SectionLabel(L.t(R.string.home_system)) }
    Appear(3) {
        Section(Icons.Rounded.Widgets, L.t(R.string.card_buttons), L.t(R.string.card_buttons_sub), collapsible = true, initiallyExpanded = false) {
            ToggleRow(L.t(R.string.card_jpeg), L.t(R.string.card_jpeg_desc), Prefs.KEY_IMAGES_AS_JPEG, Icons.Rounded.Image)
            SegmentedPref(L.t(R.string.card_audio_source), Prefs.KEY_AUDIO_SOURCE, listOf(Opt(Prefs.AUDIO_SOURCE_ORIGINAL, L.t(R.string.card_audio_original)), Opt(Prefs.AUDIO_SOURCE_VIDEO, L.t(R.string.card_audio_video))))
            ToggleRow(L.t(R.string.card_cover), L.t(R.string.card_cover_desc), Prefs.KEY_DOWNLOAD_COVER, Icons.Rounded.Wallpaper)
            ToggleRow(L.t(R.string.card_avatar), L.t(R.string.card_avatar_desc), Prefs.KEY_DOWNLOAD_AVATAR, Icons.Rounded.AccountCircle)
            ToggleRow(L.t(R.string.card_link), L.t(R.string.card_link_desc), Prefs.KEY_COPY_LINK_BUTTON, Icons.Rounded.Link)
            Hint(L.t(R.string.share_hint))
        }
    }
    Appear(4) {
        Section(Icons.Rounded.FolderOpen, L.t(R.string.files_title), collapsible = true, initiallyExpanded = false) {
            ToggleRow(L.t(R.string.files_author_folders), "TikMod/@username/…", Prefs.KEY_AUTHOR_FOLDERS, Icons.Rounded.CreateNewFolder)
            ToggleRow(L.t(R.string.files_skip_dupes), L.t(R.string.files_skip_dupes_desc), Prefs.KEY_SKIP_DUPLICATES, Icons.Rounded.FilterNone)
            ToggleRow(L.t(R.string.files_copy_caption), L.t(R.string.files_copy_caption_desc), Prefs.KEY_COPY_CAPTION, Icons.Rounded.ContentCopy)
            ToggleRow(L.t(R.string.files_progress), L.t(R.string.files_progress_desc), Prefs.KEY_NOTIFICATION_PROGRESS, Icons.Rounded.NotificationsActive)
            ToggleRow(L.t(R.string.files_history), L.t(R.string.files_history_desc), Prefs.KEY_DOWNLOAD_HISTORY, Icons.Rounded.History)
            Hairline()
            FileNamePatternEditor()
        }
    }
}

@Composable
private fun FileNamePatternEditor() {
    val ctx = LocalContext.current
    var pattern by remember { mutableStateOf(Prefs.getCustomFilenamePattern(ctx)) }
    val presets = listOf("{author}_{id}", "{nickname} - {desc}", "{date}_{author}", "TikTok_{id}_{quality}")
    val preview = pattern.replace("{id}", "7301234567890123456").replace("{author}", "tiktok_user")
        .replace("{nickname}", L.t(R.string.pattern_sample_creator)).replace("{desc}", L.t(R.string.pattern_sample_desc)).replace("{date}", "20261117_204500")
        .replace("{quality}", "1080p").replace("{type}", "video")
    val ltr = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr)
    Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(L.t(R.string.pattern_title), fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
        OutlinedTextField(
            value = pattern, onValueChange = { pattern = it }, singleLine = true, textStyle = ltr,
            shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth(),
            supportingText = { Text("$preview.mp4", maxLines = 1, overflow = TextOverflow.Ellipsis, style = ltr) },
            trailingIcon = {
                IconButton(onClick = {
                    Prefs.setString(ctx, Prefs.KEY_CUSTOM_FILENAME_PATTERN, pattern.ifBlank { Prefs.DEFAULT_FILENAME_PATTERN })
                    Toast.makeText(ctx, L.t(R.string.toast_pattern_saved), Toast.LENGTH_SHORT).show()
                }) { Icon(Icons.Rounded.Check, L.t(R.string.action_save), tint = Neon.Cyan) }
            }
        )
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            presets.forEach { p ->
                AssistChip(onClick = { pattern = p; Prefs.setString(ctx, Prefs.KEY_CUSTOM_FILENAME_PATTERN, p) }, label = { Text(p, fontSize = 11.sp, style = ltr) })
            }
        }
        Text(L.t(R.string.pattern_tags), fontSize = 11.sp, color = Subtle)
    }
}

@Composable
private fun HistorySection() {
    val ctx = LocalContext.current
    var history by remember { mutableStateOf(Prefs.readHistory(ctx)) }
    var showAll by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var kind by rememberSaveable { mutableStateOf("") }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            icon = { Icon(Icons.Rounded.DeleteSweep, null) },
            title = { Text(L.t(R.string.history_clear_title)) },
            text = { Text(L.t(R.string.history_clear_text)) },
            confirmButton = { TextButton(onClick = { Prefs.clearHistory(ctx); history = emptyList(); confirmClear = false }) { Text(L.t(R.string.action_clear)) } },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text(L.t(R.string.action_cancel)) } }
        )
    }
    Section(Icons.Rounded.History, L.t(R.string.home_recent), L.p(R.plurals.history_items, history.size)) {
        Row(Modifier.padding(horizontal = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionButton(Icons.Rounded.Refresh, L.t(R.string.action_refresh), Modifier.weight(1f)) { history = Prefs.readHistory(ctx) }
            if (history.isNotEmpty()) ActionButton(Icons.Rounded.DeleteOutline, L.t(R.string.history_clear_button), Modifier.weight(1f), accent = Neon.Pink) { confirmClear = true }
        }
        if (history.isEmpty()) {
            Hint(L.t(R.string.history_empty))
        } else {
            // Search (title, file name, @creator) and a filter per kind of file.
            val kinds = remember(history) { history.map { it.optString("kind") }.filter { it.isNotBlank() }.distinct() }
            if (kind.isNotEmpty() && kind !in kinds) kind = ""
            val shown = remember(history, query, kind) {
                val q = query.trim().removePrefix("@").lowercase()
                history.filter { e ->
                    (kind.isEmpty() || e.optString("kind") == kind) && (q.isEmpty() ||
                        listOf("title", "name", "author", "detail").any { e.optString(it).lowercase().contains(q) })
                }
            }
            OutlinedTextField(
                value = query, onValueChange = { query = it; showAll = false }, singleLine = true,
                placeholder = { Text(L.t(R.string.history_search)) },
                leadingIcon = { Icon(Icons.Rounded.Search, null) },
                trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Rounded.Close, L.t(R.string.action_clear)) } },
                shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp)
            )
            if (kinds.size > 1) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = kind.isEmpty(), onClick = { kind = ""; showAll = false }, label = { Text(L.t(R.string.stories_filter_all)) })
                kinds.forEach { k ->
                    FilterChip(selected = kind == k, onClick = { kind = if (kind == k) "" else k; showAll = false },
                        label = { Text("${historyKindLabel(k)} · ${history.count { it.optString("kind") == k }}") })
                }
            }
            if (shown.isEmpty()) Hint(L.t(R.string.history_no_match))
            (if (showAll) shown else shown.take(8)).forEach { HistoryRow(it) }
            if (shown.size > 8) TextButton(onClick = { showAll = !showAll }) { Text(if (showAll) L.t(R.string.history_show_less) else L.p(R.plurals.history_show_all, shown.size)) }
        }
    }
}

private fun historyKindLabel(kind: String): String = when (kind) {
    "VIDEO" -> L.t(R.string.hist_kind_video)
    "PHOTO" -> L.t(R.string.hist_kind_photo)
    "AUDIO" -> L.t(R.string.hist_kind_audio)
    "COVER" -> L.t(R.string.hist_kind_cover)
    "AVATAR" -> L.t(R.string.hist_kind_avatar)
    "LIVE" -> "LIVE"
    else -> kind.lowercase().replaceFirstChar { it.uppercase() }
}

@Composable
private fun HistoryRow(entry: JSONObject) {
    val ctx = LocalContext.current
    val (icon, accent) = when (entry.optString("kind")) {
        "VIDEO" -> Icons.Rounded.Movie to Neon.Cyan
        "PHOTO" -> Icons.Rounded.Image to Neon.Violet
        "AUDIO" -> Icons.Rounded.MusicNote to Neon.Lime
        "COVER" -> Icons.Rounded.Wallpaper to Neon.Amber
        "AVATAR" -> Icons.Rounded.AccountCircle to Neon.Violet
        "LIVE" -> Icons.Rounded.Sensors to Neon.Pink
        else -> Icons.Rounded.InsertDriveFile to Neon.Cyan
    }
    val time = DateUtils.getRelativeTimeSpanString(entry.optLong("time"), System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable {
            runCatching {
                ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(entry.optString("uri")), entry.optString("mime"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
            }.onFailure { Toast.makeText(ctx, L.t(R.string.toast_file_missing), Toast.LENGTH_SHORT).show() }
        }.padding(horizontal = 6.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconTile(icon, accent, 40.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(entry.optString("title").ifBlank { entry.optString("name") }, fontSize = 13.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
            val author = entry.optString("author").takeIf { it.isNotBlank() }?.let { "@$it • " } ?: ""
            Text("$author${entry.optString("detail")} • $time", fontSize = 11.sp, color = Subtle, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        val link = entry.optString("link")
        if (link.isNotBlank()) IconButton(onClick = {
            runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }) { Icon(Icons.Rounded.OpenInNew, L.t(R.string.history_open_post), tint = Subtle, modifier = Modifier.size(20.dp)) }
    }
}

// ================================================================== LIVE

@SuppressLint("BatteryLife")
@Composable
private fun LiveScreen() {
    val ctx = LocalContext.current
    var enabled by remember { mutableStateOf(Prefs.bool(ctx, Prefs.KEY_AUTO_LIVE)) }
    var channels by remember { mutableStateOf(Prefs.autoLiveChannels(ctx)) }
    var state by remember { mutableStateOf(Prefs.readAutoLiveState(ctx)) }
    var input by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { while (true) { state = Prefs.readAutoLiveState(ctx); delay(1500) } }

    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    fun setEnabled(v: Boolean) {
        enabled = v
        Prefs.setBool(ctx, Prefs.KEY_AUTO_LIVE, v)
        if (v && Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        LiveWatchService.sync(ctx)
    }
    fun addChannel() {
        val h = input.trim().substringAfterLast("tiktok.com/").removePrefix("@").substringBefore('/').substringBefore('?').lowercase()
        if (h.isBlank()) return
        channels = (channels + h).distinct()
        Prefs.setAutoLiveChannels(ctx, channels)
        input = ""
        if (enabled) LiveWatchService.checkNow(ctx)
    }

    Appear(0) { ScreenTitle(L.t(R.string.nav_live), L.t(R.string.live_subtitle), Neon.Pink) }
    Appear(1) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TileRow { LiveHeroTile(enabled, channels.size, state) { setEnabled(it) } }
            TileRow {
                CycleTile(Icons.Rounded.HighQuality, L.t(R.string.live_quality), Prefs.KEY_AUTO_LIVE_QUALITY, listOf(
                    "origin" to L.t(R.string.live_quality_source), "uhd" to "1080p", "hd" to "720p", "sd" to "480p"
                ), Neon.Pink)
                CycleTile(Icons.Rounded.Timer, L.t(R.string.live_interval), Prefs.KEY_AUTO_LIVE_INTERVAL, listOf(
                    "30" to L.t(R.string.live_interval_30s), "60" to L.t(R.string.live_interval_1m), "120" to L.t(R.string.live_interval_2m), "300" to L.t(R.string.live_interval_5m)
                ), Neon.Violet) { LiveWatchService.checkNow(ctx) }
            }
            TileRow {
                SwitchTile(Icons.Rounded.Forum, L.t(R.string.chat_rec_toggle), Prefs.KEY_RECORD_CHAT, Neon.Pink)
                SwitchTile(Icons.Rounded.Subtitles, L.t(R.string.chat_in_video), Prefs.KEY_CHAT_IN_VIDEO, Neon.Cyan)
            }
            TileRow {
                SwitchTile(Icons.Rounded.Podcasts, L.t(R.string.live_audio_only), Prefs.KEY_LIVE_AUDIO_ONLY, Neon.Violet, sub = L.t(R.string.live_audio_only_sub))
            }
        }
    }

    val active = state.keys().asSequence().filter { k ->
        state.optJSONObject(k)?.optString("status").let { it == "recording" || it == "saving" }
    }.toList()
    AnimatedVisibility(active.isNotEmpty(), enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        ActiveRecordings(active, state)
    }
    Appear(2) { RecordNowCard() }
    Appear(2) { com.mts.tikmod.ui.SessionCard() }

    Appear(2) {
        Section(Icons.Rounded.PersonSearch, L.t(R.string.live_followed), if (channels.isEmpty()) L.t(R.string.live_followed_empty) else L.p(R.plurals.live_channels_count, channels.size), accent = Neon.Pink) {
            OutlinedTextField(
                value = input, onValueChange = { input = it }, singleLine = true,
                placeholder = { Text(L.t(R.string.live_add_hint)) },
                leadingIcon = { Icon(Icons.Rounded.AlternateEmail, null) },
                trailingIcon = {
                    FilledIconButton(onClick = { addChannel() }, enabled = input.isNotBlank(),
                        colors = IconButtonDefaults.filledIconButtonColors(containerColor = Neon.Pink, contentColor = Neon.OnAccent)) {
                        Icon(Icons.Rounded.Add, L.t(R.string.action_add))
                    }
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { addChannel() }),
                textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr),
                shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp)
            )
            channels.forEach { h ->
                key(h) {
                    var quality by remember { mutableStateOf(Prefs.channelQuality(ctx, h)) }
                    ChannelRow(h, state.optJSONObject(h), enabled, quality,
                        onQuality = {
                            // Global → Source → 1080p → 720p → 480p → Global
                            val order = listOf("") + Prefs.LIVE_QUALITIES
                            quality = order[(order.indexOf(quality) + 1) % order.size]
                            Prefs.setChannelQuality(ctx, h, quality)
                        },
                        onStop = { LiveWatchService.stop(ctx, h) },
                        onRecord = { LiveWatchService.recordNow(ctx, h) },
                        onRemove = {
                            channels = channels - h
                            Prefs.setAutoLiveChannels(ctx, channels)
                            LiveWatchService.sync(ctx)
                        })
                }
            }
            if (channels.isNotEmpty() && enabled) {
                TextButton(onClick = { LiveWatchService.checkNow(ctx) }, modifier = Modifier.align(Alignment.End)) {
                    Icon(Icons.Rounded.Refresh, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(L.t(R.string.live_check_now))
                }
            }
        }
    }

    Appear(3) {
        Section(Icons.Rounded.Tune, L.t(R.string.live_settings), accent = Neon.Pink, collapsible = true, initiallyExpanded = false) {
            SegmentedPref(L.t(R.string.live_trigger), Prefs.KEY_AUTO_LIVE_TRIGGER, listOf(
                Opt(Prefs.AUTO_LIVE_TRIGGER_ANY, L.t(R.string.live_trigger_any), Icons.Rounded.PlayCircle),
                Opt(Prefs.AUTO_LIVE_TRIGGER_START, L.t(R.string.live_trigger_start), Icons.Rounded.NewReleases)
            ), description = L.t(R.string.live_trigger_desc), accent = Neon.Pink) { LiveWatchService.checkNow(ctx) }
            SegmentedPref(L.t(R.string.live_notify), Prefs.KEY_AUTO_LIVE_NOTIFY, listOf(
                Opt(Prefs.AUTO_LIVE_NOTIFY_PROGRESS, L.t(R.string.live_notify_progress), Icons.Rounded.Speed),
                Opt(Prefs.AUTO_LIVE_NOTIFY_MINIMAL, L.t(R.string.live_notify_minimal), Icons.Rounded.NotificationsNone)
            ), description = L.t(R.string.live_notify_desc), accent = Neon.Pink)
            SegmentedPref(L.t(R.string.live_quality), Prefs.KEY_AUTO_LIVE_QUALITY, listOf(
                Opt("origin", L.t(R.string.live_quality_source)), Opt("uhd", "1080p"), Opt("hd", "720p"), Opt("sd", "480p")
            ), accent = Neon.Pink)
            SegmentedPref(L.t(R.string.live_interval), Prefs.KEY_AUTO_LIVE_INTERVAL, listOf(
                Opt("30", L.t(R.string.live_interval_30s)), Opt("60", L.t(R.string.live_interval_1m)), Opt("120", L.t(R.string.live_interval_2m)), Opt("300", L.t(R.string.live_interval_5m))
            ), description = L.t(R.string.live_interval_desc), accent = Neon.Pink) { LiveWatchService.checkNow(ctx) }
            SegmentedPref(L.t(R.string.live_parallel), Prefs.KEY_LIVE_MAX_PARALLEL, listOf(
                Opt("0", L.t(R.string.live_parallel_unlimited)), Opt("2", "2"), Opt("3", "3"), Opt("5", "5")
            ), description = L.t(R.string.live_parallel_desc), accent = Neon.Pink)
        }
    }

    Appear(4) { com.mts.tikmod.ui.CaptionsSection() }

    Appear(4) { com.mts.tikmod.ui.ChatRecordingSection() }

    Appear(4) { LiveHistorySection(channels, onFollow = { h ->
        channels = (channels + h).distinct()
        Prefs.setAutoLiveChannels(ctx, channels)
        LiveWatchService.sync(ctx)
    }) }

    Appear(5) {
        val pm = ctx.getSystemService(PowerManager::class.java)
        var exempt by remember { mutableStateOf(pm.isIgnoringBatteryOptimizations(ctx.packageName)) }
        Section(Icons.Rounded.BatteryChargingFull, L.t(R.string.live_reliability), accent = Neon.Lime, collapsible = true, initiallyExpanded = false) {
            ToggleRowRaw(
                L.t(R.string.live_battery), if (exempt) L.t(R.string.live_battery_on) else L.t(R.string.live_battery_off),
                exempt, Icons.Rounded.BatterySaver, Neon.Lime
            ) {
                runCatching {
                    ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}")))
                }
                exempt = pm.isIgnoringBatteryOptimizations(ctx.packageName)
            }
            Hint(L.t(R.string.live_saved_hint))
        }
    }
}

/** LIVE streams I entered in TikTok (recorded by the module, kept on this phone only). */
@Composable
private fun LiveHistorySection(followed: List<String>, onFollow: (String) -> Unit) {
    val ctx = LocalContext.current
    var list by remember { mutableStateOf(Prefs.readLiveHistory(ctx)) }
    var showAll by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { while (true) { delay(4000); list = Prefs.readLiveHistory(ctx) } }
    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false },
        icon = { Icon(Icons.Rounded.DeleteSweep, null) },
        title = { Text(L.t(R.string.live_history_clear_q)) },
        confirmButton = { TextButton(onClick = { Prefs.clearLiveHistory(ctx); list = emptyList(); confirmClear = false }) { Text(L.t(R.string.action_clear)) } },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text(L.t(R.string.action_cancel)) } }
    )
    Section(Icons.Rounded.History, L.t(R.string.live_history_title), L.t(R.string.live_history_sub), accent = Neon.Pink, collapsible = true, initiallyExpanded = false) {
        ToggleRow(L.t(R.string.live_history_toggle), L.t(R.string.live_history_toggle_desc), Prefs.KEY_LIVE_HISTORY, Icons.Rounded.ManageHistory, Neon.Pink)
        if (list.isEmpty()) Hint(L.t(R.string.live_history_empty))
        (if (showAll) list else list.take(6)).forEach { e ->
            val handle = e.optString("handle")
            Row(
                Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.05f))
                    .clickable {
                        runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.tiktok.com/@$handle/live")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    }.padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    Modifier.size(38.dp).clip(CircleShape).background(Brush.linearGradient(listOf(Neon.Pink, Neon.Violet))),
                    contentAlignment = Alignment.Center
                ) { Text(handle.take(1).uppercase(), fontWeight = FontWeight.Black, color = Neon.OnAccent) }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("@$handle", fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val time = DateUtils.getRelativeTimeSpanString(e.optLong("time"), System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()
                    Text(listOf(e.optString("title"), time).filter { it.isNotBlank() }.joinToString(" • "), fontSize = 11.5.sp, color = Subtle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (handle.isNotBlank() && handle.lowercase() !in followed) IconButton(onClick = { onFollow(handle.lowercase()) }) {
                    Icon(Icons.Rounded.PersonAddAlt1, L.t(R.string.live_history_follow), tint = Neon.Pink)
                }
            }
        }
        if (list.size > 6) TextButton(onClick = { showAll = !showAll }) { Text(if (showAll) L.t(R.string.history_show_less) else L.p(R.plurals.history_show_all, list.size)) }
        if (list.isNotEmpty()) TextButton(onClick = { confirmClear = true }, modifier = Modifier.align(Alignment.End)) { Text(L.t(R.string.history_clear_button)) }
    }
}

/** Every recording that's running right now (auto + manual), with live time/size and stop buttons. */
@Composable
private fun ActiveRecordings(handles: List<String>, state: JSONObject) {
    val ctx = LocalContext.current
    Section(Icons.Rounded.FiberManualRecord, L.t(R.string.live_recording_now), L.p(R.plurals.live_parallel_count, handles.size), accent = Neon.Pink) {
        handles.forEach { h ->
            val st = state.optJSONObject(h) ?: return@forEach
            key(h) { LiveRow(h, st) }
        }
        if (handles.size > 1) TextButton(onClick = { LiveWatchService.stopAll(ctx) }, modifier = Modifier.align(Alignment.End)) {
            Icon(Icons.Rounded.Stop, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(L.t(R.string.action_stop_save_all))
        }
    }
}

/** Start recording any channel right now, followed or not. */
@Composable
private fun RecordNowCard() {
    val ctx = LocalContext.current
    var input by remember { mutableStateOf("") }
    fun go() {
        val h = input.trim().substringAfterLast("tiktok.com/").removePrefix("@").substringBefore('/').substringBefore('?').lowercase()
        if (h.isBlank()) return
        LiveWatchService.recordNow(ctx, h)
        input = ""
    }
    Section(Icons.Rounded.Videocam, L.t(R.string.live_instant), L.t(R.string.live_instant_sub), accent = Neon.Pink, collapsible = true, initiallyExpanded = false) {
        OutlinedTextField(
            value = input, onValueChange = { input = it }, singleLine = true,
            placeholder = { Text(L.t(R.string.live_instant_hint)) },
            leadingIcon = { Icon(Icons.Rounded.AlternateEmail, null) },
            trailingIcon = {
                FilledIconButton(onClick = { go() }, enabled = input.isNotBlank(),
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = Neon.Pink, contentColor = Neon.OnAccent)) {
                    Icon(Icons.Rounded.FiberManualRecord, L.t(R.string.action_record_now))
                }
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { go() }),
            textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr),
            shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp)
        )
        Hint(L.t(R.string.live_instant_footer))
    }
}

/** LIVE tab's first tile: auto-record on/off (tap anywhere), with a radar that sweeps while it's watching. */
@Composable
private fun RowScope.LiveHeroTile(enabled: Boolean, count: Int, state: JSONObject, onToggle: (Boolean) -> Unit) {
    val ctx = LocalContext.current
    val recording = state.keys().asSequence().count { k -> state.optJSONObject(k)?.optString("status") == "recording" }
    val t = rememberInfiniteTransition(label = "radar")
    val sweep by t.animateFloat(0f, 360f, infiniteRepeatable(tween(2600, easing = LinearEasing)), label = "sweep")
    BentoTile(Neon.Pink, Modifier.weight(1f), height = 140.dp, dim = !enabled, onClick = { onToggle(!enabled) }) {
        Row(Modifier.fillMaxWidth().align(Alignment.CenterStart), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(78.dp), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize()) {
                    val c = if (enabled) Neon.Pink else Color.Gray
                    drawCircle(c.copy(alpha = 0.12f))
                    drawCircle(c.copy(alpha = 0.35f), style = Stroke(1.dp.toPx()), radius = size.minDimension / 2 * 0.62f)
                }
                if (enabled) Canvas(Modifier.fillMaxSize().rotate(sweep)) {
                    drawArc(Brush.sweepGradient(listOf(Color.Transparent, Neon.Pink.copy(alpha = 0.6f))), 270f, 90f, true)
                }
                Icon(if (recording > 0) Icons.Rounded.FiberManualRecord else Icons.Rounded.Sensors, null,
                    tint = if (enabled) Neon.Pink else Subtle, modifier = Modifier.size(28.dp))
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(L.t(R.string.live_auto_title), fontWeight = FontWeight.Black, fontSize = 19.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    when {
                        recording > 0 -> L.p(R.plurals.live_recording_count, recording)
                        !enabled -> L.t(R.string.state_off)
                        count == 0 -> L.t(R.string.live_add_channel_first)
                        Prefs.liveQuietUntil(ctx) > System.currentTimeMillis() -> L.t(R.string.live_paused_verify)
                        else -> L.p(R.plurals.live_scanning, count)
                    },
                    fontSize = 12.5.sp, color = if (enabled) Neon.Pink else Subtle, maxLines = 2
                )
            }
            Switch(enabled, onToggle, colors = SwitchDefaults.colors(checkedTrackColor = Neon.Pink, checkedThumbColor = Neon.OnAccent))
        }
    }
}

@Composable
private fun LiveHero(enabled: Boolean, count: Int, state: JSONObject, onToggle: (Boolean) -> Unit) {
    val ctx = LocalContext.current
    val recording = state.keys().asSequence().count { k -> state.optJSONObject(k)?.optString("status") == "recording" }
    val t = rememberInfiniteTransition(label = "radar")
    val sweep by t.animateFloat(0f, 360f, infiniteRepeatable(tween(2600, easing = LinearEasing)), label = "sweep")
    val ring by t.animateFloat(0f, 1f, infiniteRepeatable(tween(2200, easing = LinearEasing)), label = "ring")
    GlassCard(glow = enabled, padding = 20.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(96.dp), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize()) {
                    val c = if (enabled) Neon.Pink else Color.Gray
                    drawCircle(c.copy(alpha = 0.12f))
                    drawCircle(c.copy(alpha = 0.35f), style = Stroke(1.dp.toPx()), radius = size.minDimension / 2 * 0.66f)
                    drawCircle(c.copy(alpha = 0.25f), style = Stroke(1.dp.toPx()), radius = size.minDimension / 2 * 0.33f)
                    if (enabled) drawCircle(c.copy(alpha = (1f - ring) * 0.6f), style = Stroke(2.dp.toPx()), radius = size.minDimension / 2 * ring)
                }
                if (enabled) Canvas(Modifier.fillMaxSize().rotate(sweep)) {
                    drawArc(Brush.sweepGradient(listOf(Color.Transparent, Neon.Pink.copy(alpha = 0.55f))), 270f, 90f, true)
                }
                Icon(if (recording > 0) Icons.Rounded.FiberManualRecord else Icons.Rounded.Sensors, null,
                    tint = if (enabled) Neon.Pink else Subtle, modifier = Modifier.size(30.dp))
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(L.t(R.string.live_auto_title), fontWeight = FontWeight.Black, fontSize = 20.sp)
                Text(
                    when {
                        recording > 0 -> L.p(R.plurals.live_recording_count, recording)
                        !enabled -> L.t(R.string.state_off)
                        count == 0 -> L.t(R.string.live_add_channel_first)
                        Prefs.liveQuietUntil(ctx) > System.currentTimeMillis() -> L.t(R.string.live_paused_verify)
                        else -> L.p(R.plurals.live_scanning, count)
                    },
                    fontSize = 13.sp, color = if (recording > 0) Neon.Pink else Subtle
                )
            }
            Switch(enabled, onToggle, colors = SwitchDefaults.colors(checkedTrackColor = Neon.Pink, checkedThumbColor = Neon.OnAccent))
        }
    }
}

@Composable
private fun ChannelRow(
    handle: String, st: JSONObject?, enabled: Boolean, quality: String,
    onQuality: () -> Unit, onStop: () -> Unit, onRecord: () -> Unit, onRemove: () -> Unit
) {
    val status = st?.optString("status").orEmpty()
    val nick = st?.optString("nick").orEmpty()
    val (label, color) = when {
        !enabled -> L.t(R.string.ch_watching_off) to Subtle
        st?.has("error") == true && status.isBlank() -> L.t(R.string.ch_network_error) to Neon.Amber
        status == "recording" -> L.t(R.string.ch_recording, TikModDownloader.formatDuration(st!!.optLong("dur")), TikModDownloader.formatSize(st.optLong("bytes"))) to Neon.Pink
        status == "saving" -> L.t(R.string.ch_saving) to Neon.Amber
        status == "live" -> L.t(R.string.ch_live_waiting) to Neon.Lime
        status == "skipped" -> L.t(R.string.ch_live_stopped) to Neon.Amber
        status == "private" -> L.t(R.string.ch_private_live) to Neon.Lime
        status == "missing" -> L.t(R.string.ch_not_found_private) to Neon.Amber
        status == "queued" -> L.t(R.string.ch_queued) to Neon.Amber
        status == "nospace" -> L.t(R.string.ch_no_space) to Neon.Amber
        status == "offline" -> L.t(R.string.ch_offline) + (st?.optLong("checked")?.takeIf { it > 0 }?.let { L.t(R.string.ch_checked) + DateUtils.getRelativeTimeSpanString(it, System.currentTimeMillis(), DateUtils.SECOND_IN_MILLIS) } ?: "") to Subtle
        else -> L.t(R.string.ch_checking) to Subtle
    }
    val rec = status == "recording"
    val canRecord = status == "live" || status == "skipped" || status == "queued"
    // Live right now (recorded or not): one tap opens the stream itself in TikTok.
    val isLive = rec || status == "live" || status == "skipped" || status == "private" || status == "queued"
    val ctx = LocalContext.current
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp).clip(RoundedCornerShape(18.dp))
            .background(if (rec) Neon.Pink.copy(alpha = 0.08f) else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.035f))
            .border(1.dp, if (rec) Neon.Pink.copy(alpha = 0.22f) else Edge, RoundedCornerShape(18.dp))
            .clickable { if (isLive) openLive(ctx, handle) else openProfile(ctx, handle) }
            .padding(10.dp)
    ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(contentAlignment = Alignment.Center) {
            Box(
                Modifier.size(44.dp).clip(CircleShape)
                    .background(if (isLive) Brush.linearGradient(listOf(Neon.Pink, Neon.Violet)) else Brush.linearGradient(listOf(Edge, Edge)))
                    .padding(2.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainer),
                contentAlignment = Alignment.Center
            ) { Text(handle.take(1).uppercase(), fontWeight = FontWeight.Black, fontSize = 18.sp) }
            if (rec || status == "live") Box(Modifier.align(Alignment.BottomEnd)) { PulsingDot(if (rec) Neon.Pink else Neon.Lime, 10.dp) }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(nick.ifBlank { handle }, fontWeight = FontWeight.SemiBold, fontSize = 14.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("@$handle", fontSize = 11.5.sp, color = Subtle, style = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr))
            Text(label, fontSize = 11.5.sp, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        // This channel's recording quality; tap to change ("Auto" follows the global setting).
        Text(
            when (quality) {
                "origin" -> L.t(R.string.live_quality_source)
                "uhd" -> "1080p"
                "hd" -> "720p"
                "sd" -> "480p"
                else -> L.t(R.string.ch_quality_global)
            },
            fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = if (quality.isEmpty()) Subtle else Neon.Pink,
            modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onQuality)
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)).padding(horizontal = 8.dp, vertical = 4.dp)
        )
        IconButton(onClick = onRemove) { Icon(Icons.Rounded.Close, L.t(R.string.action_remove), tint = Subtle) }
    }
    // Live right now: watch it in TikTok, and record / stop.
    if (isLive || rec || canRecord) Row(
        Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (isLive) WatchButton { openLive(ctx, handle) }
        if (isLive) IconButton(onClick = { com.mts.tikmod.ghost.GhostLiveActivity.openHandle(ctx, handle) }) {
            Icon(Icons.Rounded.VisibilityOff, L.t(R.string.ghost_watch), tint = Neon.Violet)
        }
        Spacer(Modifier.weight(1f))
        if (rec) IconButton(onClick = onStop) { Icon(Icons.Rounded.StopCircle, L.t(R.string.action_stop_save), tint = Neon.Pink) }
        if (canRecord) IconButton(onClick = onRecord) { Icon(Icons.Rounded.FiberManualRecord, L.t(R.string.action_record_now), tint = Neon.Pink) }
    }
    }
}

/**
 * How TikTok's own "Save" button behaves: TikTok's (watermark, TikTok's progress) next to TikMod's separate clean
 * button, or TikMod's (no watermark) with TikMod's card left out for posts.
 */
@Composable
private fun DownloadModeCard() {
    val ctx = LocalContext.current
    var mode by remember { mutableStateOf(Prefs.getDownloadUiMode(ctx)) }
    GlassCard(padding = 8.dp, accent = Neon.Cyan) {
        SegmentedPref(L.t(R.string.card_save_button), Prefs.KEY_DOWNLOAD_UI_MODE, listOf(
            Opt(Prefs.DOWNLOAD_UI_MODE_ADD, L.t(R.string.dl_mode_separate), Icons.Rounded.AddCircleOutline),
            Opt(Prefs.DOWNLOAD_UI_MODE_REPLACE, L.t(R.string.dl_mode_replace), Icons.Rounded.SwapHoriz)
        ), accent = Neon.Cyan, onChange = { mode = it })
        androidx.compose.animation.AnimatedContent(mode, label = "dlmode") { m ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.Top) {
                Text(if (m == Prefs.DOWNLOAD_UI_MODE_REPLACE) "✦" else "◐", color = Neon.Cyan, fontSize = 14.sp)
                Spacer(Modifier.width(8.dp))
                Text(L.t(if (m == Prefs.DOWNLOAD_UI_MODE_REPLACE) R.string.dl_mode_replace_desc else R.string.dl_mode_separate_desc),
                    fontSize = 12.5.sp, color = Subtle, lineHeight = 17.sp)
            }
        }
        ToggleRow(L.t(R.string.dl_overlay), L.t(R.string.dl_overlay_desc), Prefs.KEY_DL_OVERLAY, Icons.Rounded.Percent, Neon.Pink)
    }
}

// ================================================================== CHAT

@Composable
private fun StealthScreen() {
    val ctx = LocalContext.current
    var ghost by remember { mutableStateOf(Prefs.isGhost(ctx)) }
    Appear(0) { ScreenTitle(L.t(R.string.nav_stealth), L.t(R.string.stealth_sub), Neon.Violet) }
    Appear(1) { com.mts.tikmod.ui.GhostHero(ghost) { ghost = it; Prefs.setBool(ctx, Prefs.KEY_GHOST_MODE, it) } }
    // Invisible LIVEs: with ghost mode, or always (ghost mode off too).
    Appear(1) {
        var liveOn by remember { mutableStateOf(Prefs.bool(ctx, Prefs.KEY_GHOST_LIVE)) }
        GlassCard(padding = 8.dp, accent = Neon.Pink) {
            ToggleRowRaw(L.t(R.string.ghost_live), L.t(R.string.ghost_live_desc2), liveOn, Icons.Rounded.Sensors, Neon.Pink) {
                liveOn = it; Prefs.setBool(ctx, Prefs.KEY_GHOST_LIVE, it)
            }
            AnimatedVisibility(liveOn, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                Column {
                    SegmentedPref(L.t(R.string.ghost_live_when), Prefs.KEY_GHOST_LIVE_MODE, listOf(
                        Opt(Prefs.GHOST_LIVE_WITH_GHOST, L.t(R.string.ghost_live_with), Icons.Rounded.VisibilityOff),
                        Opt(Prefs.GHOST_LIVE_ALWAYS, L.t(R.string.ghost_live_always), Icons.Rounded.AllInclusive),
                        Opt(Prefs.GHOST_LIVE_ASK, L.t(R.string.ghost_live_ask), Icons.Rounded.HelpOutline)
                    ), accent = Neon.Pink) { mode ->
                        // "Ask every time": show the question as it will look before each LIVE.
                        if (mode == Prefs.GHOST_LIVE_ASK) (ctx as? android.app.Activity)?.let { com.mts.tikmod.ghost.GhostAsk.preview(it) }
                    }
                    ToggleRow(L.t(R.string.gl_pip), L.t(R.string.gl_pip_desc), Prefs.KEY_GHOST_PIP, Icons.Rounded.PictureInPicture, Neon.Violet)
                }
            }
        }
    }
    Appear(1) { com.mts.tikmod.ui.GhostWatchCard() }
    Appear(2) { SectionLabel(L.t(R.string.chat_section)) }
    Appear(2) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TileRow {
                CycleTile(Icons.Rounded.DoneAll, L.t(R.string.chat_receipts), Prefs.KEY_READ_RECEIPTS_MODE, listOf(
                    Prefs.READ_RECEIPTS_MODE_ON_REPLY to L.t(R.string.chat_mode_reply),
                    Prefs.READ_RECEIPTS_MODE_ALWAYS_BLOCK to L.t(R.string.chat_mode_never),
                    Prefs.READ_RECEIPTS_MODE_NORMAL to L.t(R.string.chat_mode_normal)
                ), Neon.Violet)
                SwitchTile(Icons.Rounded.KeyboardHide, L.t(R.string.chat_hide_typing), Prefs.KEY_DISABLE_TYPING_INDICATOR, Neon.Violet)
            }
            TileRow {
                SwitchTile(Icons.Rounded.WifiOff, L.t(R.string.chat_hide_online), Prefs.KEY_HIDE_ONLINE_STATUS, Neon.Cyan)
                SwitchTile(Icons.Rounded.Restore, L.t(R.string.chat_keep_deleted), Prefs.KEY_ANTI_RECALL, Neon.Pink)
            }
            TileRow {
                SwitchTile(Icons.Rounded.SaveAlt, L.t(R.string.chat_save_deleted_media), Prefs.KEY_SAVE_DELETED_MEDIA, Neon.Pink)
                SwitchTile(Icons.Rounded.PlayDisabled, L.t(R.string.chat_hide_views), Prefs.KEY_HIDE_VIEWS, Neon.Amber, sub = L.t(R.string.tag_experimental))
            }
            TileRow {
                SwitchTile(Icons.Rounded.AutoStories, L.t(R.string.stories_hide_views), Prefs.KEY_HIDE_STORY_VIEWS, Neon.Violet)
                SwitchTile(Icons.Rounded.PersonOff, L.t(R.string.profile_hide_views), Prefs.KEY_HIDE_PROFILE_VIEWS, Neon.Violet)
            }
        }
    }
    Appear(2) { Hint(L.t(R.string.chat_receipts_hint)) }
    Appear(2) { SectionLabel(L.t(R.string.guard_section)) }
    Appear(2) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TileRow {
                SwitchTile(Icons.Rounded.ContentPasteOff, L.t(R.string.guard_clipboard), Prefs.KEY_BLOCK_CLIPBOARD, Neon.Lime, sub = L.t(R.string.guard_clipboard_sub))
                SwitchTile(Icons.Rounded.LocationOff, L.t(R.string.guard_location), Prefs.KEY_BLOCK_LOCATION, Neon.Lime, sub = L.t(R.string.guard_location_sub))
            }
            TileRow {
                SwitchTile(Icons.Rounded.ContactPhone, L.t(R.string.guard_contacts), Prefs.KEY_BLOCK_CONTACTS, Neon.Lime, sub = L.t(R.string.guard_contacts_sub))
                SwitchTile(Icons.Rounded.LinkOff, L.t(R.string.guard_clean_links), Prefs.KEY_CLEAN_LINKS, Neon.Cyan, sub = L.t(R.string.guard_clean_links_sub))
            }
        }
    }
}

// ================================================================== FEED

@Composable
private fun FeedScreen(onOpenFocus: () -> Unit) {
    val ctx = LocalContext.current
    val blocked = remember { Prefs.readStat(ctx, Prefs.STAT_ADS_BLOCKED) }
    Appear(0) { ScreenTitle(L.t(R.string.nav_feed), L.t(R.string.feed_subtitle), Neon.Amber) }
    Appear(1) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TileRow {
                NavTile(Icons.Rounded.SelfImprovement, L.t(R.string.focus_title), "", L.t(R.string.focus_open), Neon.Lime, height = 150.dp) { onOpenFocus() }
                SwitchTile(Icons.Rounded.AutoGraph, L.t(R.string.focus_dyn_on), Prefs.KEY_FOCUS_DYNAMIC, Neon.Lime, height = 150.dp) {
                    if (it) Prefs.setBool(ctx, Prefs.KEY_FOCUS_MASTER, true)
                }
            }
            TileRow {
                SwitchTile(Icons.Rounded.Block, L.t(R.string.feed_ads), Prefs.KEY_REMOVE_ADS, Neon.Amber, sub = "%,d".format(blocked), height = 150.dp)
                SwitchTile(Icons.Rounded.FastForward, L.t(R.string.feed_splash), Prefs.KEY_BLOCK_SPLASH_ADS, Neon.Amber, height = 150.dp)
            }
            TileRow {
                SwitchTile(Icons.Rounded.CommentsDisabled, L.t(R.string.feed_comment_ads), Prefs.KEY_HIDE_COMMENT_ADS, Neon.Amber)
                SwitchTile(Icons.Rounded.Handshake, L.t(R.string.feed_paid), Prefs.KEY_HIDE_PAID_PARTNERSHIP, Neon.Amber)
            }
            TileRow {
                SwitchTile(Icons.Rounded.Sensors, L.t(R.string.feed_live), Prefs.KEY_HIDE_FEED_LIVE, Neon.Pink)
                SwitchTile(Icons.Rounded.ShoppingBag, L.t(R.string.feed_shop), Prefs.KEY_HIDE_SHOP, Neon.Pink)
            }
            TileRow {
                SwitchTile(Icons.Rounded.Timeline, L.t(R.string.feed_seekbar), Prefs.KEY_FORCE_SEEKBAR, Neon.Cyan)
                CycleTile(Icons.Rounded.Speed, L.t(R.string.feed_speed), Prefs.KEY_PLAYBACK_SPEED, listOf(
                    // Isolated left-to-right, so "1.5×" doesn't turn into "×1.5" in Hebrew / Arabic.
                    "1.0" to "⁦1×⁩", "1.5" to "⁦1.5×⁩", "2.0" to "⁦2×⁩", "3.0" to "⁦3×⁩",
                    "0.5" to "⁦0.5×⁩", "0.25" to "⁦0.25×⁩"
                ), Neon.Cyan)
            }
            TileRow {
                SwitchTile(Icons.Rounded.VolumeOff, L.t(R.string.feed_mute), Prefs.KEY_MUTE_DEFAULT, Neon.Violet)
                SwitchTile(Icons.Rounded.Collections, L.t(R.string.card_photos), Prefs.KEY_HIDE_PHOTO_POSTS, Neon.Violet, sub = L.t(R.string.feed_photos_desc))
            }
            TileRow {
                SwitchTile(Icons.Rounded.Headphones, L.t(R.string.feed_bg_play), Prefs.KEY_BACKGROUND_PLAY, Neon.Lime, sub = L.t(R.string.feed_bg_play_sub))
                SwitchTile(Icons.Rounded.KeyboardDoubleArrowDown, L.t(R.string.feed_auto_scroll), Prefs.KEY_AUTO_SCROLL, Neon.Lime, sub = L.t(R.string.feed_auto_scroll_sub))
            }
            TileRow {
                SwitchTile(Icons.Rounded.Fullscreen, L.t(R.string.feed_clean_screen), Prefs.KEY_PURE_MODE, Neon.Cyan, sub = L.t(R.string.feed_clean_screen_sub))
            }
        }
    }
    Appear(2) { SectionLabel(L.t(R.string.home_system)) }
    Appear(2) { com.mts.tikmod.ui.DynamicSection(collapsed = true) }
    Appear(5) {
        Section(Icons.Rounded.FilterList, L.t(R.string.feed_filters), L.t(R.string.feed_filters_sub), accent = Neon.Amber, collapsible = true, initiallyExpanded = false) {
            ToggleRow(L.t(R.string.feed_reposts), L.t(R.string.feed_reposts_desc), Prefs.KEY_HIDE_REPOSTS, Icons.Rounded.Repeat, Neon.Amber)
            ToggleRow(L.t(R.string.feed_cards), L.t(R.string.feed_cards_desc), Prefs.KEY_CLEAN_FEED, Icons.Rounded.Dashboard, Neon.Amber)
            ListEditor(L.t(R.string.feed_keywords), L.t(R.string.feed_keywords_hint), Prefs.KEY_FEED_KEYWORDS, Icons.Rounded.Tag)
            ListEditor(L.t(R.string.feed_creators), L.t(R.string.feed_creators_hint), Prefs.KEY_MUTED_CREATORS, Icons.Rounded.PersonOff)
            DurationFilter()
            ToggleRow(L.t(R.string.feed_skip_seen), L.t(R.string.feed_skip_seen_desc), Prefs.KEY_SKIP_SEEN, Icons.Rounded.VisibilityOff, Neon.Amber)
            com.mts.tikmod.ui.LanguageFilter()
            Hint(L.t(R.string.feed_filters_hint))
        }
    }
}

/** A multi-line text box bound to a pref (comma or newline separated list). */
@Composable
private fun ListEditor(title: String, hint: String, key: String, icon: ImageVector) {
    val ctx = LocalContext.current
    var value by remember { mutableStateOf(Prefs.string(ctx, key)) }
    Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = Neon.Amber, modifier = Modifier.size(20.dp)); Spacer(Modifier.width(10.dp))
            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
        }
        OutlinedTextField(
            value = value, onValueChange = { value = it },
            placeholder = { Text(hint, fontSize = 13.sp, color = Subtle) },
            shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth(), minLines = 1, maxLines = 4,
            trailingIcon = {
                IconButton(onClick = {
                    Prefs.setString(ctx, key, value.trim()); Toast.makeText(ctx, L.t(R.string.toast_saved), Toast.LENGTH_SHORT).show()
                }) { Icon(Icons.Rounded.Check, L.t(R.string.action_save), tint = Neon.Amber) }
            }
        )
    }
}

/** Two number boxes: hide videos shorter than / longer than N seconds (blank = off). */
@Composable
private fun DurationFilter() {
    val ctx = LocalContext.current
    var minv by remember { mutableStateOf(Prefs.string(ctx, Prefs.KEY_HIDE_SHORT).let { if (it == "0") "" else it }) }
    var maxv by remember { mutableStateOf(Prefs.string(ctx, Prefs.KEY_HIDE_LONG).let { if (it == "0") "" else it }) }
    val ltr = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr)
    Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Timer, null, tint = Neon.Amber, modifier = Modifier.size(20.dp)); Spacer(Modifier.width(10.dp))
            Text(L.t(R.string.feed_duration), fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(minv, { v -> minv = v.filter { it.isDigit() } }, Modifier.weight(1f), singleLine = true, textStyle = ltr,
                label = { Text(L.t(R.string.feed_duration_min)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), shape = RoundedCornerShape(16.dp))
            OutlinedTextField(maxv, { v -> maxv = v.filter { it.isDigit() } }, Modifier.weight(1f), singleLine = true, textStyle = ltr,
                label = { Text(L.t(R.string.feed_duration_max)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), shape = RoundedCornerShape(16.dp))
        }
        TextButton(onClick = {
            Prefs.setString(ctx, Prefs.KEY_HIDE_SHORT, minv.ifBlank { "0" }); Prefs.setString(ctx, Prefs.KEY_HIDE_LONG, maxv.ifBlank { "0" })
            Toast.makeText(ctx, L.t(R.string.toast_saved), Toast.LENGTH_SHORT).show()
        }) { Text(L.t(R.string.action_save)) }
    }
}
