package com.mts.tikmod.ghost

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import com.mts.tikmod.R
import com.mts.tikmod.utils.DlOverlay
import com.mts.tikmod.utils.L
import com.mts.tikmod.utils.MediaContext
import com.mts.tikmod.utils.XLog
import java.util.concurrent.ConcurrentHashMap

/**
 * "Ask every time": a LIVE was tapped, and before TikTok enters the room (which puts you on its viewer list) it asks
 * how to watch: invisibly, in TikMod's player, or normally. Runs inside TikTok; the room-enter request waits for the
 * answer on its own thread. Closing the question without an answer keeps you invisible: nobody sees you by mistake.
 */
object GhostAsk {
    private val main = Handler(Looper.getMainLooper())
    /** The answer per room (see [answered]). */
    private val answers = ConcurrentHashMap<String, Pair<Boolean, Long>>()

    /**
     * The answer given for this room: true = invisible (for a few seconds, while TikTok repeats its request),
     * false = normally (until the room is left: TikTok enters again on reconnects), null = ask.
     */
    fun answered(roomId: String?): Boolean? {
        val (v, t) = answers[roomId ?: "?"] ?: return null
        val age = System.currentTimeMillis() - t
        return if (v && age < 5_000 || !v && age < 6 * 3600_000L) v else null
    }

    /** The room was left: the next visit asks again (not the leave of the screen we just closed to reopen it). */
    fun forget(roomId: String?) {
        val key = roomId ?: return
        val (_, t) = answers[key] ?: return
        if (System.currentTimeMillis() - t > 10_000) answers.remove(key)
    }

    /**
     * TikTok sends the room-enter request from its main thread, which can't wait for an answer: the request is
     * held back (the caller blocks it), the question goes up, and the answer acts on its own.
     *  - invisibly: TikMod's player opens (TikTok's LIVE screen closes behind it);
     *  - normally: the answer is kept for this room and the LIVE opens again in TikTok, whose enter request now goes
     *    through.
     * A question already on screen isn't asked twice; closing it without an answer keeps you invisible.
     */
    fun ask(room: MediaContext.LiveStream) {
        if (showing) return
        showing = true
        main.post {
            val act = MediaContext.liveActivity?.get()?.takeIf { !it.isFinishing } ?: DlOverlay.topActivity()
            if (act == null) { showing = false; answer(room, true); return@post }
            runCatching { show(act, room) { showing = false; answer(room, it) } }
                .onFailure { showing = false; XLog.log("GhostAsk: couldn't ask: ${it.message}"); answer(room, true) }
        }
    }

    @Volatile private var showing = false

    /** The question as it looks, with nothing behind the answers (the settings show it when "ask" is chosen). */
    fun preview(act: Activity) {
        runCatching { show(act, MediaContext.LiveStream("", "", "", emptyList())) {} }
    }

    private fun answer(room: MediaContext.LiveStream, invisible: Boolean) {
        answers[room.roomId] = invisible to System.currentTimeMillis()
        XLog.log("GhostAsk: room ${room.roomId} -> ${if (invisible) "invisible" else "normal"}")
        if (invisible) { GhostLaunch.open(room); return }
        // Normally: open the same LIVE again; the hook sees the answer and lets the room be entered.
        val ctx = MediaContext.liveActivity?.get() ?: DlOverlay.topActivity() ?: com.mts.tikmod.Prefs.hostContext ?: return
        val uri = if (room.owner.isNotBlank() && !room.owner.contains(' ')) android.net.Uri.parse("https://www.tiktok.com/@${room.owner}/live")
        else android.net.Uri.parse("snssdk1233://live?room_id=${room.roomId}")
        runCatching {
            val old = MediaContext.liveActivity?.get()
            ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, uri).setPackage(ctx.packageName)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            main.postDelayed({ runCatching { if (old != null && old !== MediaContext.liveActivity?.get()) old.finish() } }, 600)
        }.onFailure { XLog.log("GhostAsk: couldn't reopen the LIVE: ${it.message}") }
    }

    private fun show(act: Activity, room: MediaContext.LiveStream, answer: (Boolean) -> Unit) {
        var answered = false
        fun done(v: Boolean) { if (!answered) { answered = true; answer(v) } }
        val d = act.resources.displayMetrics.density
        fun dp(v: Float) = (v * d).toInt()
        val owner = room.owner.let { if (it.isNotBlank() && !it.contains(' ')) "@$it" else it }

        val dialog = Dialog(act)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val root = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = if (L.isRtl()) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            setPadding(dp(20f), dp(14f), dp(20f), dp(26f))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F2161823"))
                cornerRadii = floatArrayOf(dp(26f).toFloat(), dp(26f).toFloat(), dp(26f).toFloat(), dp(26f).toFloat(), 0f, 0f, 0f, 0f)
            }
        }
        root.addView(View(act).apply {
            background = GradientDrawable().apply { cornerRadius = dp(3f).toFloat(); setColor(0x40FFFFFF) }
        }, LinearLayout.LayoutParams(dp(40f), dp(5f)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(16f) })
        root.addView(TextView(act).apply {
            text = L.t(R.string.ask_title); setTextColor(Color.WHITE); textSize = 19f; typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        })
        if (owner.isNotBlank()) root.addView(TextView(act).apply {
            text = "\u2068$owner\u2069"; setTextColor(0x99FFFFFF.toInt()); textSize = 13f; gravity = Gravity.CENTER
            setPadding(0, dp(4f), 0, 0)
        })

        fun option(emoji: String, title: String, sub: String, colors: IntArray?, invisible: Boolean): View {
            val row = LinearLayout(act).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16f), dp(14f), dp(16f), dp(14f))
                background = if (colors != null) GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, colors).apply { cornerRadius = dp(18f).toFloat() }
                else GradientDrawable().apply { cornerRadius = dp(18f).toFloat(); setColor(0x1FFFFFFF); setStroke(dp(1f), 0x33FFFFFF) }
                isClickable = true
                setOnClickListener { v ->
                    v.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                    done(invisible); runCatching { dialog.dismiss() }
                }
            }
            row.addView(TextView(act).apply { text = emoji; textSize = 26f; setPaddingRelative(0, 0, dp(14f), 0) })
            val texts = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
            texts.addView(TextView(act).apply { text = title; setTextColor(Color.WHITE); textSize = 16f; typeface = Typeface.DEFAULT_BOLD })
            texts.addView(TextView(act).apply { text = sub; setTextColor(0xCCFFFFFF.toInt()); textSize = 12.5f })
            row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            return row
        }
        val lp = { top: Float -> LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(top) } }
        root.addView(option("👻", L.t(R.string.ask_invisible), L.t(R.string.ask_invisible_sub),
            intArrayOf(Color.parseColor("#7B2FF7"), Color.parseColor("#FE2C55")), true), lp(18f))
        root.addView(option("👀", L.t(R.string.ask_normal), L.t(R.string.ask_normal_sub), null, false), lp(10f))

        dialog.setContentView(root)
        dialog.setOnDismissListener { done(true) }
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.BOTTOM)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0.45f)
        }
        dialog.show()
        root.translationY = dp(260f).toFloat()
        root.animate().translationY(0f).setDuration(320).setInterpolator(DecelerateInterpolator(2f)).start()
    }
}
