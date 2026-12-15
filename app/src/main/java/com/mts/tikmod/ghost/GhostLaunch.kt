package com.mts.tikmod.ghost

import android.content.ComponentName
import android.content.Intent
import android.os.Handler
import android.os.Looper
import com.mts.tikmod.Prefs
import com.mts.tikmod.utils.MediaContext
import com.mts.tikmod.utils.XLog

/** Runs in TikTok: hands a LIVE TikTok was about to enter to TikMod's invisible player, then closes TikTok's screen. */
object GhostLaunch {
    private val main by lazy { Handler(Looper.getMainLooper()) }

    fun open(room: MediaContext.LiveStream): Boolean {
        val ctx = Prefs.hostContext ?: return false
        if (room.hls.isEmpty() && room.urls.isEmpty()) return false
        val token = Prefs.ipcToken(ctx) ?: return false
        val intent = Intent().setComponent(ComponentName("com.mts.tikmod", GhostLiveActivity::class.java.name))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putStringArrayListExtra(GhostLiveActivity.EXTRA_HLS, ArrayList(room.hls))
            .putStringArrayListExtra(GhostLiveActivity.EXTRA_FLV, ArrayList(room.urls))
            .putExtra(GhostLiveActivity.EXTRA_OWNER, room.owner)
            .putExtra(GhostLiveActivity.EXTRA_TITLE, room.title)
            .putExtra(GhostLiveActivity.EXTRA_ROOM, room.roomId)
            .putExtra(Prefs.EXTRA_IPC_TOKEN, token)
        main.post {
            runCatching {
                // From TikTok's own screen: the player opens on the same display, with a soft cross-fade.
                val from = MediaContext.liveActivity?.get()?.takeIf { !it.isFinishing } ?: com.mts.tikmod.utils.DlOverlay.topActivity()
                if (from != null) from.startActivity(intent,
                    android.app.ActivityOptions.makeCustomAnimation(from, android.R.anim.fade_in, android.R.anim.fade_out).toBundle())
                else ctx.startActivity(intent)
                // TikTok's own LIVE screen can't play a room it didn't enter: close it behind TikMod's player.
                main.postDelayed({ runCatching { MediaContext.liveActivity?.get()?.finish() } }, 400)
            }.onFailure { XLog.log("Ghost: couldn't open the player: ${it.message}") }
        }
        return true
    }
}
