package com.mts.tikmod.ghost

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.mts.tikmod.Prefs
import com.mts.tikmod.R
import com.mts.tikmod.live.LiveWatchService
import com.mts.tikmod.utils.L
import com.mts.tikmod.utils.LiveApi
import com.mts.tikmod.utils.SessionVault
import com.mts.tikmod.utils.XLog
import kotlin.concurrent.thread

/**
 * Ghost mode's LIVE player. Plays the stream straight from TikTok's CDN: the room is never entered, so the host
 * and the other viewers never see "joined", the viewer count doesn't move, and nothing lands in TikTok's history.
 * FLV first (H.264, what TikTok's CDN serves to anyone), then HLS (any codec). Started by TikTok (ghost mode on, a LIVE tapped) with the IPC
 * token, or from TikMod itself by handle.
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
    }

    private var player: ExoPlayer? = null
    private val sources = ArrayList<Pair<String, Boolean>>() // url, isHls
    private var index = 0
    private val state = mutableStateOf("connecting") // connecting | playing | ended | failed
    private val owner = mutableStateOf("")
    private val title = mutableStateOf("")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!Prefs.isValidIpcToken(this, intent.getStringExtra(Prefs.EXTRA_IPC_TOKEN))) { finish(); return }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        owner.value = intent.getStringExtra(EXTRA_OWNER).orEmpty()
        title.value = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        val exo = ExoPlayer.Builder(this).build().also { player = it }
        if (com.mts.tikmod.BuildConfig.DEBUG) exo.addAnalyticsListener(androidx.media3.exoplayer.util.EventLogger())
        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(s: Int) {
                if (s == Player.STATE_READY) state.value = "playing"
                if (s == Player.STATE_ENDED) state.value = "ended"
            }
            override fun onPlayerError(error: PlaybackException) {
                XLog.log("Ghost: source ${index + 1}/${sources.size} failed: ${error.errorCodeName}")
                index++
                playCurrent()
            }
        })
        setContent { Screen(exo) }

        val handle = intent.getStringExtra(EXTRA_HANDLE)
        if (handle != null) {
            owner.value = handle
            thread(name = "TikMod-Ghost") {
                val room = runCatching { LiveApi.fetch(handle, Prefs.liveQuality(this, handle), SessionVault.get(this)) }
                    .onFailure { XLog.log("Ghost: lookup of @$handle failed: ${it.message}") }.getOrNull()
                XLog.log("Ghost: @$handle live=${room?.live} hls=${room?.hlsUrls?.size} flv=${room?.flvUrls?.size}")
                runOnUiThread {
                    if (room == null || !room.live) { state.value = "ended"; return@runOnUiThread }
                    title.value = room.title; owner.value = room.handle
                    room.playUrls.forEach { sources += it to false }
                    room.hlsUrls.forEach { sources += it to true }
                    playCurrent()
                }
            }
        } else {
            // TikTok's in-app addresses are often H.265 (or a container this player can't read), so the channel is also
            // looked up on the web API, whose FLV is H.264: those go first, TikTok's own after them, HLS last
            // (TikTok's CDN often refuses HLS outside the app with HTTP 503).
            val inFlv = intent.getStringArrayListExtra(EXTRA_FLV).orEmpty()
            val inHls = intent.getStringArrayListExtra(EXTRA_HLS).orEmpty()
            val who = owner.value.removePrefix("@").trim()
            fun start(web: LiveApi.Room?) {
                web?.takeIf { it.live }?.playUrls?.forEach { sources += it to false }
                inFlv.forEach { u -> if (sources.none { it.first == u }) sources += u to false }
                web?.takeIf { it.live }?.hlsUrls?.forEach { sources += it to true }
                inHls.forEach { u -> if (sources.none { it.first == u }) sources += u to true }
                playCurrent()
            }
            if (who.isBlank() || who.contains(' ')) start(null)
            else thread(name = "TikMod-Ghost") {
                val web = runCatching { LiveApi.fetch(who, Prefs.liveQuality(this, who), SessionVault.get(this)) }.getOrNull()
                XLog.log("Ghost: web lookup @$who live=${web?.live} flv=${web?.flvUrls?.size}")
                runOnUiThread { start(web) }
            }
        }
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

    private fun record() {
        val urls = sources.filter { !it.second }.map { it.first }
        val handle = owner.value.removePrefix("@")
        if (handle.isBlank()) return
        if (urls.isEmpty()) { LiveWatchService.recordNow(this, handle); return }
        runCatching {
            androidx.core.content.ContextCompat.startForegroundService(this,
                Intent(this, LiveWatchService::class.java).setAction(LiveWatchService.ACTION_RECORD)
                    .putExtra("handle", handle).putExtra("title", title.value)
                    .putStringArrayListExtra("urls", ArrayList(urls))
                    .putExtra(Prefs.EXTRA_IPC_TOKEN, Prefs.ipcToken(this)))
        }
        com.mts.tikmod.utils.TikModDownloader.toast(this, L.t(R.string.toast_recording_started, handle))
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
        player?.release()
        player = null
        super.onDestroy()
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Composable
    private fun Screen(exo: ExoPlayer) {
        val pulse = rememberInfiniteTransition(label = "ghost").animateFloat(0.45f, 1f, infiniteRepeatable(tween(1400), RepeatMode.Reverse), label = "a")
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            AndroidView(factory = { c ->
                PlayerView(c).apply {
                    player = exo; useController = false
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                }
            }, modifier = Modifier.fillMaxSize())
            // Top: who, and the reminder that nobody can see you.
            Row(
                Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color(0xCC000000), Color.Transparent)))
                    .statusBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("\u2066@" + owner.value.removePrefix("@") + "\u2069", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (title.value.isNotBlank()) Text(title.value, color = Color(0xCCFFFFFF), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Row(
                    Modifier.clip(RoundedCornerShape(50)).background(Color(0x3300E5FF)).padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Rounded.VisibilityOff, null, tint = Color(0xFF00E5FF), modifier = Modifier.size(16.dp).alpha(pulse.value))
                    Spacer(Modifier.width(6.dp))
                    Text(L.t(R.string.ghost_invisible), color = Color(0xFF00E5FF), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.width(10.dp))
                Box(Modifier.size(36.dp).clip(CircleShape).background(Color(0x33FFFFFF)).clickable { finish() }, contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.Close, L.t(R.string.ghost_close), tint = Color.White)
                }
            }
            // Bottom: record what you watch.
            Row(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(24.dp)) {
                Row(
                    Modifier.clip(RoundedCornerShape(50)).background(Color(0xE6FF2D55)).clickable { record() }.padding(horizontal = 18.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Rounded.FiberManualRecord, null, tint = Color.White, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(L.t(R.string.ghost_record), color = Color.White, fontWeight = FontWeight.Bold)
                }
            }
            when (state.value) {
                "connecting" -> CircularProgressIndicator(Modifier.align(Alignment.Center), color = Color(0xFF00E5FF))
                "ended", "failed" -> Text(
                    L.t(if (state.value == "ended") R.string.ghost_ended else R.string.ghost_failed),
                    color = Color.White, modifier = Modifier.align(Alignment.Center).padding(32.dp), fontSize = 16.sp
                )
            }
        }
    }
}
