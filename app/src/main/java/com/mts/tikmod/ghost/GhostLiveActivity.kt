package com.mts.tikmod.ghost

import android.app.PictureInPictureParams
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.automirrored.rounded.Login
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.mts.tikmod.Prefs
import com.mts.tikmod.R
import com.mts.tikmod.live.LiveWatchService
import com.mts.tikmod.utils.L
import com.mts.tikmod.utils.LiveApi
import com.mts.tikmod.utils.SessionVault
import com.mts.tikmod.utils.TikModDownloader
import com.mts.tikmod.utils.TikTokApps
import com.mts.tikmod.utils.XLog
import kotlinx.coroutines.delay
import kotlin.concurrent.thread

/**
 * Ghost mode's LIVE player. Plays the stream straight from TikTok's CDN: the room is never entered, so the host
 * and the other viewers never see "joined", the viewer count doesn't move, and nothing lands in TikTok's history.
 *
 * Laid out like TikTok's own LIVE screen (host capsule, viewers, chat corner, comment bar, gift button), with what
 * can be had without entering: the picture, the host, the live viewer count. Chat and gifts can't: even TikTok's
 * "preview" chat sends the server an identity-bearing join message, so commenting or sending a gift goes through
 * an explicit "enter visibly" step that opens the LIVE in TikTok itself.
 *
 * Tap: clean screen (just the stream). Double tap: fill / fit. Leaving the app: picture-in-picture.
 * Started by TikTok (a LIVE tapped) with the IPC token, or from TikMod itself by handle.
 */
class GhostLiveActivity : ComponentActivity() {
    companion object {
        const val EXTRA_HLS = "hls"
        const val EXTRA_FLV = "flv"
        const val EXTRA_OWNER = "owner"
        const val EXTRA_TITLE = "title"
        const val EXTRA_ROOM = "room"
        const val EXTRA_HANDLE = "handle"

        /** From TikMod's own screens: look the LIVE up by handle (with the user's sign-in if they allowed it). */
        fun openHandle(ctx: Context, handle: String) {
            ctx.startActivity(Intent(ctx, GhostLiveActivity::class.java).putExtra(EXTRA_HANDLE, handle)
                .putExtra(Prefs.EXTRA_IPC_TOKEN, Prefs.ipcToken(ctx)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }

        /** 1234 -> "1.2K" (TikTok's style). */
        fun compact(n: Int): String = when {
            n >= 1_000_000 -> String.format(java.util.Locale.US, "%.1fM", n / 1_000_000f).replace(".0M", "M")
            n >= 10_000 -> "${n / 1000}K"
            n >= 1_000 -> String.format(java.util.Locale.US, "%.1fK", n / 1000f).replace(".0K", "K")
            else -> n.toString()
        }
    }

    private var player: ExoPlayer? = null
    private val sources = ArrayList<Pair<String, Boolean>>() // url, isHls
    private var index = 0
    private val state = mutableStateOf("connecting") // connecting | playing | ended | failed
    private val handle = mutableStateOf("")      // the channel's @handle (for lookups and recording)
    private val nick = mutableStateOf("")        // what TikTok shows as the host's name
    private val title = mutableStateOf("")
    private val roomId = mutableStateOf("")
    private val viewers = mutableIntStateOf(0)
    private val avatar = mutableStateOf<ImageBitmap?>(null)
    private val pip = mutableStateOf(false)
    private var avatarUrl = ""
    /** The web API had this LIVE (public): the recorder can look it up itself. */
    private var webLive = false
    @Volatile private var alive = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!Prefs.isValidIpcToken(this, intent.getStringExtra(Prefs.EXTRA_IPC_TOKEN))) { finish(); return }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val exo = ExoPlayer.Builder(this).build().also { player = it }
        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(s: Int) {
                if (s == Player.STATE_READY) state.value = "playing"
                // A LIVE "ends" for the player when the connection drops: try again before calling it over.
                if (s == Player.STATE_ENDED) reconnect()
            }
            override fun onPlayerError(error: PlaybackException) {
                XLog.log("Ghost: source ${index + 1}/${sources.size} failed: ${error.errorCodeName}")
                index++
                playCurrent()
            }
        })
        setContent { Screen(exo) }
        load(intent)
        pollRoom()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (!Prefs.isValidIpcToken(this, intent.getStringExtra(Prefs.EXTRA_IPC_TOKEN))) return
        // Another LIVE while this one is open (singleTask): switch to it.
        setIntent(intent)
        sources.clear(); index = 0; viewers.intValue = 0; avatar.value = null; avatarUrl = ""
        player?.stop()
        load(intent)
    }

    private fun load(intent: Intent) {
        val byHandle = intent.getStringExtra(EXTRA_HANDLE)
        val owner = (byHandle ?: intent.getStringExtra(EXTRA_OWNER).orEmpty()).removePrefix("@").trim()
        nick.value = owner
        handle.value = owner.takeIf { !it.contains(' ') }.orEmpty()
        title.value = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        roomId.value = intent.getStringExtra(EXTRA_ROOM).orEmpty()
        state.value = "connecting"
        // TikTok's in-app addresses can be in a container this player can't read, so the channel is also looked up on
        // the web API (H.264 FLV): those go first, TikTok's own after them, HLS last (TikTok's CDN often refuses HLS
        // outside the app with HTTP 503).
        val inFlv = intent.getStringArrayListExtra(EXTRA_FLV).orEmpty()
        val inHls = intent.getStringArrayListExtra(EXTRA_HLS).orEmpty()
        thread(name = "TikMod-Ghost") {
            val web = handle.value.takeIf { it.isNotBlank() }?.let { h ->
                runCatching { LiveApi.lookup(this, h, Prefs.liveQuality(this, h)) }
                    .onFailure { XLog.log("Ghost: lookup of @$h failed: ${it.message}") }.getOrNull()
            }
            XLog.log("Ghost: @${handle.value} live=${web?.live} flv=${web?.playUrls?.size} in-app=${inFlv.size}/${inHls.size}")
            runOnUiThread {
                webLive = web?.live == true
                if (web != null) applyRoom(web)
                web?.takeIf { it.live }?.playUrls?.forEach { sources += it to false }
                inFlv.forEach { u -> if (sources.none { it.first == u }) sources += u to false }
                web?.takeIf { it.live }?.hlsUrls?.forEach { sources += it to true }
                inHls.forEach { u -> if (sources.none { it.first == u }) sources += u to true }
                if (sources.isEmpty()) state.value = "ended" else playCurrent()
            }
        }
    }

    private fun applyRoom(r: LiveApi.Room) {
        if (r.handle.isNotBlank()) handle.value = r.handle
        if (r.nickname.isNotBlank()) nick.value = r.nickname
        if (r.title.isNotBlank()) title.value = r.title
        if (r.roomId.isNotBlank() && r.live) roomId.value = r.roomId
        if (r.viewers > 0) viewers.intValue = r.viewers
        if (r.avatar.isNotBlank() && r.avatar != avatarUrl) {
            avatarUrl = r.avatar
            thread(name = "TikMod-GhostAvatar") {
                val bmp = runCatching {
                    val c = java.net.URL(r.avatar).openConnection() as java.net.HttpURLConnection
                    c.connectTimeout = 8000; c.readTimeout = 8000
                    c.inputStream.use { BitmapFactory.decodeStream(it) }
                }.getOrNull()
                if (bmp != null) runOnUiThread { avatar.value = bmp.asImageBitmap() }
            }
        }
    }

    /** The viewer count, every 30 s, and whether the LIVE is still on. */
    private fun pollRoom() {
        thread(name = "TikMod-GhostPoll", isDaemon = true) {
            while (alive) {
                runCatching { Thread.sleep(30_000) }
                val h = handle.value
                if (!alive || h.isBlank()) continue
                val r = runCatching { LiveApi.lookup(this, h, Prefs.liveQuality(this, h)) }.getOrNull() ?: continue
                runOnUiThread {
                    applyRoom(r)
                    if (!r.live && state.value != "playing") state.value = "ended"
                }
            }
        }
    }

    private var reconnects = 0
    private fun reconnect() {
        if (reconnects++ >= 3) { state.value = "ended"; return }
        state.value = "connecting"
        window.decorView.postDelayed({ if (player != null) playCurrent() }, 1500)
    }

    private fun playCurrent() {
        val exo = player ?: return
        val src = sources.getOrNull(index) ?: run { state.value = if (sources.isEmpty()) "ended" else "failed"; return }
        state.value = "connecting"
        XLog.log("Ghost: playing source ${index + 1}/${sources.size} (${if (src.second) "HLS" else "FLV"})")
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent("Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36")
            .setDefaultRequestProperties(mapOf("Referer" to "https://www.tiktok.com/"))
            .setAllowCrossProtocolRedirects(true)
        val item = MediaItem.fromUri(src.first)
        val source = if (src.second) HlsMediaSource.Factory(http).createMediaSource(item) else ProgressiveMediaSource.Factory(http).createMediaSource(item)
        exo.setMediaSource(source)
        exo.prepare()
        exo.playWhenReady = true
        // A source that never gets going (a stalled CDN edge) moves on after 12 s.
        val tried = index
        window.decorView.postDelayed({
            if (player != null && index == tried && state.value == "connecting") { index++; playCurrent() }
        }, 12_000)
    }

    // ------------------------------------------------------------------ actions

    private fun isRecording(): Boolean {
        val h = handle.value.lowercase()
        return h.isNotBlank() && h in TikModDownloader.recordingHandles(this)
    }

    /** Record / stop. The recorder looks the stream up by handle itself (fresh, signed addresses, best quality). */
    private fun toggleRecord() {
        val h = handle.value.lowercase()
        if (h.isBlank()) { TikModDownloader.toast(this, L.t(R.string.gl_no_handle)); return }
        if (isRecording()) { LiveWatchService.stop(this, h); return }
        val urls = sources.filter { !it.second }.map { it.first }
        runCatching {
            androidx.core.content.ContextCompat.startForegroundService(this,
                Intent(this, LiveWatchService::class.java).setAction(LiveWatchService.ACTION_RECORD)
                    .putExtra(LiveWatchService.EXTRA_HANDLE, h).putExtra(LiveWatchService.EXTRA_TITLE, title.value)
                    // Only when the web didn't have it (a private LIVE): TikTok's own addresses.
                    .apply { if (!webLive && urls.isNotEmpty()) putStringArrayListExtra(LiveWatchService.EXTRA_URLS, ArrayList(urls)) }
                    .apply { if (roomId.value.isNotBlank()) putExtra("room", roomId.value) }
                    .putExtra(Prefs.EXTRA_IPC_TOKEN, Prefs.ipcToken(this)))
        }.onFailure { XLog.log("Ghost: record failed to start: ${it.message}") }
    }

    /** Opens the LIVE in TikTok itself, entering the room (the only way to comment or send a gift). */
    private fun enterVisibly(comment: String) {
        if (comment.isNotBlank()) {
            runCatching {
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("comment", comment))
            }
            TikModDownloader.toast(this, L.t(R.string.gl_comment_copied))
        }
        // TikTok's hook lets the next room entry through once instead of sending it back here.
        Prefs.setString(this, Prefs.KEY_GHOST_BYPASS, "${roomId.value}|${System.currentTimeMillis() + 90_000}")
        val h = handle.value
        val uri = if (h.isNotBlank()) Uri.parse("https://www.tiktok.com/@$h/live") else Uri.parse("snssdk1233://live?room_id=${roomId.value}")
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, uri).setPackage(TikTokApps.main(this)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            finish()
        }.onFailure { TikModDownloader.toast(this, L.t(R.string.ghost_failed)) }
    }

    private fun saveAvatar() {
        val h = handle.value
        if (h.isBlank()) { TikModDownloader.toast(this, L.t(R.string.gl_no_handle)); return }
        TikModDownloader.downloadAvatarOf(this, h, nick.value, listOfNotNull(avatarUrl.takeIf { it.isNotBlank() }))
    }

    @Volatile var surface: android.view.SurfaceView? = null

    /** The picture as it is right now, saved to the gallery (a flash on screen when it's taken). */
    private fun snapshot(onDone: () -> Unit) {
        val sv = surface
        val size = player?.videoSize
        if (sv == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.N || state.value != "playing") {
            TikModDownloader.toast(this, L.t(R.string.gl_snap_failed)); return
        }
        val w = (size?.width ?: 0).takeIf { it > 0 } ?: sv.width
        val h = (size?.height ?: 0).takeIf { it > 0 } ?: sv.height
        val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
        runCatching {
            android.view.PixelCopy.request(sv, bmp, { r ->
                if (r == android.view.PixelCopy.SUCCESS) { onDone(); TikModDownloader.saveSnapshot(this, bmp, handle.value) }
                else TikModDownloader.toast(this, L.t(R.string.gl_snap_failed))
            }, android.os.Handler(mainLooper))
        }.onFailure { TikModDownloader.toast(this, L.t(R.string.gl_snap_failed)) }
    }

    private fun copyLink() {
        val h = handle.value.ifBlank { return }
        runCatching {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("link", "https://www.tiktok.com/@$h/live"))
        }
        TikModDownloader.toast(this, L.t(R.string.gl_link_copied))
    }

    private fun enterPip(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || state.value != "playing") return false
        val size = player?.videoSize
        val ratio = if (size != null && size.width > 0 && size.height > 0) Rational(size.width, size.height) else Rational(9, 16)
        val clamped = when {
            ratio.toFloat() < 0.42f -> Rational(42, 100)
            ratio.toFloat() > 2.38f -> Rational(238, 100)
            else -> ratio
        }
        return runCatching { enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(clamped).build()) }.getOrDefault(false)
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Prefs.bool(this, Prefs.KEY_GHOST_PIP)) enterPip()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        pip.value = isInPictureInPictureMode
    }

    override fun onStop() {
        super.onStop()
        player?.pause()
    }

    override fun onStart() {
        super.onStart()
        player?.play()
    }

    override fun onDestroy() {
        alive = false
        player?.release()
        player = null
        super.onDestroy()
    }

    // ------------------------------------------------------------------ UI

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Composable
    private fun Screen(exo: ExoPlayer) {
        var clean by remember { mutableStateOf(false) }
        var fill by remember { mutableStateOf(Prefs.bool(this, Prefs.KEY_GHOST_FILL)) }
        var muted by remember { mutableStateOf(false) }
        var sheet by remember { mutableStateOf<String?>(null) } // comment | gift | more
        var recording by remember { mutableStateOf(false) }
        var hint by remember { mutableStateOf(!Prefs.bool(this, Prefs.KEY_GHOST_HINT_SEEN)) }
        var flash by remember { mutableIntStateOf(0) }
        val flashA by animateFloatAsState(if (flash % 2 == 1) 0.85f else 0f, tween(if (flash % 2 == 1) 60 else 420), label = "flash",
            finishedListener = { if (flash % 2 == 1) flash++ })
        LaunchedEffect(Unit) { while (true) { recording = isRecording(); delay(1500) } }
        LaunchedEffect(hint) { if (hint) { delay(4500); hint = false; Prefs.setBool(this@GhostLiveActivity, Prefs.KEY_GHOST_HINT_SEEN, true) } }
        BackHandler(enabled = sheet != null || clean) { if (sheet != null) sheet = null else clean = false }
        val inPip = pip.value
        val showUi = !clean && !inPip
        val uiAlpha by animateFloatAsState(if (showUi) 1f else 0f, tween(260), label = "ui")

        Box(Modifier.fillMaxSize().background(Color.Black)) {
            AndroidView(factory = { c ->
                PlayerView(c).apply {
                    player = exo; useController = false
                    surface = videoSurfaceView as? android.view.SurfaceView
                }
            }, update = { v ->
                v.resizeMode = if (fill && !inPip) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
            }, modifier = Modifier.fillMaxSize().pointerInput(Unit) {
                detectTapGestures(
                    onTap = { if (sheet != null) sheet = null else clean = !clean },
                    onDoubleTap = { fill = !fill; Prefs.setBool(this@GhostLiveActivity, Prefs.KEY_GHOST_FILL, fill) }
                )
            })

            if (uiAlpha > 0.01f) Box(Modifier.fillMaxSize().alpha(uiAlpha)) {
                // Shades top and bottom, like TikTok, so white text reads on any picture.
                Box(Modifier.fillMaxWidth().height(170.dp).background(Brush.verticalGradient(listOf(Color(0x99000000), Color.Transparent))))
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(320.dp)
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xAA000000)))))
                TopBar(recording) { finish() }
                ChatCorner(Modifier.align(Alignment.BottomStart).navigationBarsPadding().padding(bottom = 72.dp))
                BottomBar(
                    Modifier.align(Alignment.BottomCenter).navigationBarsPadding(), recording,
                    onComment = { sheet = "comment" }, onGift = { sheet = "gift" }, onRecord = { toggleRecord() },
                    onClean = { clean = true }, onMore = { sheet = "more" }
                )
            }

            if (!inPip) AnimatedVisibility(hint && !clean, Modifier.align(Alignment.Center), enter = fadeIn(), exit = fadeOut()) {
                Text(L.t(R.string.gl_clean_hint), color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clip(RoundedCornerShape(16.dp)).background(Color(0xB3000000)).padding(horizontal = 16.dp, vertical = 10.dp))
            }

            if (flashA > 0.01f) Box(Modifier.fillMaxSize().alpha(flashA).background(Color.White))

            when (state.value) {
                "connecting" -> CircularProgressIndicator(Modifier.align(Alignment.Center), color = Color(0xFF25F4EE), strokeWidth = 3.dp)
                "ended", "failed" -> Column(Modifier.align(Alignment.Center).padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(if (state.value == "ended") Icons.Rounded.TvOff else Icons.Rounded.SignalWifiConnectedNoInternet4, null,
                        tint = Color.White, modifier = Modifier.size(44.dp))
                    Spacer(Modifier.height(12.dp))
                    Text(L.t(if (state.value == "ended") R.string.ghost_ended else R.string.ghost_failed), color = Color.White, fontSize = 16.sp)
                    if (state.value == "failed") {
                        Spacer(Modifier.height(14.dp))
                        Pill(L.t(R.string.gl_retry), Icons.Rounded.Refresh, Color(0xFFFE2C55)) { index = 0; reconnects = 0; playCurrent() }
                    }
                }
            }

            // Sheets: comment / gift (enter visibly), more.
            AnimatedVisibility(sheet != null && !inPip, Modifier.align(Alignment.BottomCenter),
                enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) {
                when (sheet) {
                    "more" -> MoreSheet(fill, muted,
                        onFill = { fill = !fill; Prefs.setBool(this@GhostLiveActivity, Prefs.KEY_GHOST_FILL, fill) },
                        onMute = { muted = !muted; exo.volume = if (muted) 0f else 1f },
                        onPip = { sheet = null; enterPip() },
                        onVisible = { sheet = "comment" },
                        onAvatar = { sheet = null; saveAvatar() },
                        onSnap = { sheet = null; snapshot { flash = flash or 1 } },
                        onLink = { sheet = null; copyLink() })
                    else -> VisibleSheet(gift = sheet == "gift", onCancel = { sheet = null }) { enterVisibly(it) }
                }
            }
        }
    }

    @Composable
    private fun TopBar(recording: Boolean, onClose: () -> Unit) {
        val pulse = rememberInfiniteTransition(label = "ghost").animateFloat(0.45f, 1f, infiniteRepeatable(tween(1400), RepeatMode.Reverse), label = "a")
        Column(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 10.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // Host capsule, like TikTok's: avatar, name, viewers.
                Row(
                    Modifier.clip(RoundedCornerShape(50)).background(Color(0x59000000)).padding(start = 3.dp, end = 12.dp, top = 3.dp, bottom = 3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.size(36.dp).clip(CircleShape).border(1.5.dp, Brush.linearGradient(listOf(Color(0xFFFE2C55), Color(0xFF25F4EE))), CircleShape)
                        .background(Color(0xFF333333)), contentAlignment = Alignment.Center) {
                        val a = avatar.value
                        if (a != null) Image(a, null, Modifier.fillMaxSize().clip(CircleShape), contentScale = ContentScale.Crop)
                        else Text(nick.value.take(1).uppercase(), color = Color.White, fontWeight = FontWeight.Bold)
                    }
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.widthIn(max = 150.dp)) {
                        Text("⁨" + nick.value.ifBlank { handle.value } + "⁩", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (viewers.intValue > 0) Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Visibility, null, tint = Color(0xCCFFFFFF), modifier = Modifier.size(11.dp))
                            Spacer(Modifier.width(3.dp))
                            Text(compact(viewers.intValue), color = Color(0xCCFFFFFF), fontSize = 11.sp)
                        }
                    }
                }
                Spacer(Modifier.weight(1f))
                if (recording) {
                    Row(Modifier.clip(RoundedCornerShape(50)).background(Color(0xCCFE2C55)).padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(7.dp).alpha(pulse.value).clip(CircleShape).background(Color.White))
                        Spacer(Modifier.width(5.dp))
                        Text("REC", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Black)
                    }
                    Spacer(Modifier.width(8.dp))
                }
                Box(Modifier.size(34.dp).clip(CircleShape).background(Color(0x40000000)).clickable(onClick = onClose), contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.Close, L.t(R.string.ghost_close), tint = Color.White)
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                // LIVE tag + "invisible", where TikTok puts its rankings.
                Text("LIVE", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Black,
                    modifier = Modifier.clip(RoundedCornerShape(4.dp)).background(Color(0xFFFE2C55)).padding(horizontal = 6.dp, vertical = 2.dp))
                Spacer(Modifier.width(6.dp))
                Row(Modifier.clip(RoundedCornerShape(50)).background(Color(0x4025F4EE)).padding(horizontal = 8.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.VisibilityOff, null, tint = Color(0xFF25F4EE), modifier = Modifier.size(12.dp).alpha(pulse.value))
                    Spacer(Modifier.width(4.dp))
                    Text(L.t(R.string.ghost_invisible), color = Color(0xFF25F4EE), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }

    /** Where TikTok's chat runs: the title pinned, and what this screen is (system lines, TikTok's style). */
    @Composable
    private fun ChatCorner(modifier: Modifier) {
        var shown by remember { mutableIntStateOf(0) }
        LaunchedEffect(Unit) { while (shown < 3) { delay(700); shown++ } }
        Column(modifier.fillMaxWidth(0.78f).padding(start = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (title.value.isNotBlank()) Bubble(null, "📌 " + title.value, Color(0x66000000))
            AnimatedVisibility(shown >= 1, enter = fadeIn() + slideInVertically { it / 2 }) {
                Bubble("TikMod", L.t(R.string.gl_ghost_note), Color(0x4D25F4EE))
            }
            AnimatedVisibility(shown >= 2, enter = fadeIn() + slideInVertically { it / 2 }) {
                Bubble("TikMod", L.t(R.string.gl_chat_note), Color(0x40000000))
            }
        }
    }

    @Composable
    private fun Bubble(who: String?, text: String, bg: Color) {
        Row(Modifier.clip(RoundedCornerShape(14.dp)).background(bg).padding(horizontal = 10.dp, vertical = 6.dp)) {
            Text(
                buildString { if (who != null) append(who).append("  "); append(text) },
                color = Color.White, fontSize = 13.sp, lineHeight = 17.sp, maxLines = 4, overflow = TextOverflow.Ellipsis
            )
        }
    }

    @Composable
    private fun BottomBar(modifier: Modifier, recording: Boolean, onComment: () -> Unit, onGift: () -> Unit, onRecord: () -> Unit,
                          onClean: () -> Unit, onMore: () -> Unit) {
        Row(modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).height(42.dp).clip(RoundedCornerShape(50)).background(Color(0x40FFFFFF)).clickable(onClick = onComment)
                    .padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically
            ) {
                Text(L.t(R.string.gl_comment_hint), color = Color(0xCCFFFFFF), fontSize = 14.sp, maxLines = 1)
            }
            Spacer(Modifier.width(8.dp))
            RoundIcon(Icons.Rounded.CardGiftcard, L.t(R.string.gl_gift), Color(0xFFFE2C55), onGift)
            RoundIcon(if (recording) Icons.Rounded.StopCircle else Icons.Rounded.FiberManualRecord,
                L.t(if (recording) R.string.gl_stop_rec else R.string.ghost_record), if (recording) Color.White else Color(0xFFFF3B5C), onRecord,
                bg = if (recording) Color(0xE6FE2C55) else Color(0x40FFFFFF))
            RoundIcon(Icons.Rounded.Fullscreen, L.t(R.string.gl_clean), Color.White, onClean)
            RoundIcon(Icons.Rounded.MoreHoriz, L.t(R.string.gl_more), Color.White, onMore)
        }
    }

    @Composable
    private fun RoundIcon(icon: ImageVector, label: String, tint: Color, onClick: () -> Unit, bg: Color = Color(0x40FFFFFF)) {
        var pressed by remember { mutableStateOf(false) }
        val sc by animateFloatAsState(if (pressed) 0.86f else 1f, spring(Spring.DampingRatioMediumBouncy), label = "p")
        LaunchedEffect(pressed) { if (pressed) { delay(120); pressed = false } }
        Box(Modifier.padding(start = 6.dp).size(42.dp).scale(sc).clip(CircleShape).background(bg)
            .clickable { pressed = true; onClick() }, contentAlignment = Alignment.Center) {
            Icon(icon, label, tint = tint, modifier = Modifier.size(22.dp))
        }
    }

    @Composable
    private fun Pill(label: String, icon: ImageVector, color: Color, onClick: () -> Unit) {
        Row(Modifier.clip(RoundedCornerShape(50)).background(color).clickable(onClick = onClick).padding(horizontal = 18.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = Color.White, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(label, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
        }
    }

    @Composable
    private fun SheetFrame(content: @Composable ColumnScope.() -> Unit) {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)).background(Color(0xF2161823))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                .navigationBarsPadding().imePadding().padding(18.dp),
            content = content
        )
    }

    /** Commenting / sending a gift: only inside the room, so say plainly that it means being seen. */
    @Composable
    private fun VisibleSheet(gift: Boolean, onCancel: () -> Unit, onEnter: (String) -> Unit) {
        var text by remember { mutableStateOf("") }
        SheetFrame {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(if (gift) Icons.Rounded.CardGiftcard else Icons.Rounded.ChatBubble, null, tint = Color(0xFFFE2C55), modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(10.dp))
                Text(L.t(R.string.gl_visible_title), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp)
            }
            Spacer(Modifier.height(8.dp))
            Text(L.t(if (gift) R.string.gl_visible_gift else R.string.gl_visible_comment), color = Color(0xCCFFFFFF), fontSize = 14.sp, lineHeight = 19.sp)
            if (!gift) {
                Spacer(Modifier.height(12.dp))
                Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color(0x26FFFFFF)).padding(horizontal = 14.dp, vertical = 12.dp)) {
                    if (text.isEmpty()) Text(L.t(R.string.gl_comment_hint), color = Color(0x80FFFFFF), fontSize = 15.sp)
                    BasicTextField(text, { text = it.take(150) }, textStyle = TextStyle(color = Color.White, fontSize = 15.sp),
                        cursorBrush = SolidColor(Color(0xFF25F4EE)), modifier = Modifier.fillMaxWidth())
                }
            }
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).background(Color(0x26FFFFFF)).clickable(onClick = onCancel)
                    .padding(vertical = 13.dp), contentAlignment = Alignment.Center) {
                    Text(L.t(R.string.gl_stay), color = Color.White, fontWeight = FontWeight.SemiBold)
                }
                Box(Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).background(Color(0xFFFE2C55)).clickable { onEnter(text.trim()) }
                    .padding(vertical = 13.dp), contentAlignment = Alignment.Center) {
                    Text(L.t(if (!gift && text.isNotBlank()) R.string.gl_visible_go_paste else R.string.gl_visible_go),
                        color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }

    @Composable
    private fun MoreSheet(fill: Boolean, muted: Boolean, onFill: () -> Unit, onMute: () -> Unit, onPip: () -> Unit,
                          onVisible: () -> Unit, onAvatar: () -> Unit, onSnap: () -> Unit, onLink: () -> Unit) {
        SheetFrame {
            Text(nick.value.ifBlank { handle.value }, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp, maxLines = 1)
            if (handle.value.isNotBlank()) Text("@" + handle.value, color = Color(0x99FFFFFF), fontSize = 12.sp)
            Spacer(Modifier.height(14.dp))
            val items = listOfNotNull(
                Triple(if (fill) Icons.Rounded.FitScreen else Icons.Rounded.Fullscreen, L.t(if (fill) R.string.gl_fit else R.string.gl_fill), onFill),
                Triple(if (muted) Icons.AutoMirrored.Rounded.VolumeUp else Icons.AutoMirrored.Rounded.VolumeOff,
                    L.t(if (muted) R.string.gl_unmute else R.string.gl_mute), onMute),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Triple(Icons.Rounded.PictureInPicture, L.t(R.string.gl_pip), onPip) else null,
                Triple(Icons.Rounded.PhotoCamera, L.t(R.string.gl_snapshot), onSnap),
                Triple(Icons.Rounded.AccountCircle, L.t(R.string.gl_save_avatar), onAvatar),
                Triple(Icons.Rounded.Link, L.t(R.string.gl_copy_link), onLink),
                Triple(Icons.AutoMirrored.Rounded.Login, L.t(R.string.gl_enter_visible), onVisible),
            )
            items.chunked(3).forEach { row ->
                Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEach { (icon, label, action) ->
                        Column(Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).background(Color(0x1FFFFFFF)).clickable(onClick = action)
                            .padding(vertical = 14.dp, horizontal = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(icon, null, tint = Color.White, modifier = Modifier.size(24.dp))
                            Spacer(Modifier.height(6.dp))
                            Text(label, color = Color.White, fontSize = 12.sp, maxLines = 2, lineHeight = 14.sp,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                        }
                    }
                    repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}
