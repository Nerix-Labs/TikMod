package com.mts.tikmod.utils

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.mts.tikmod.Prefs
import com.mts.tikmod.R
import java.lang.ref.WeakReference

/**
 * The percentage pill TikMod shows while it downloads, on top of whatever screen is open (TikTok's, or TikMod's):
 * like TikTok's own "Saving… 42%" ring, with what's being saved and that it's TikMod (no watermark) doing it.
 * Plain views: it runs inside TikTok's process. Several downloads at once: one pill, the newest one.
 */
object DlOverlay {
    private val main = Handler(Looper.getMainLooper())
    private class Shown(val id: Int, val root: View, val ring: Ring, val label: TextView, val pct: TextView)
    @Volatile private var shown: Shown? = null
    @Volatile private var host: WeakReference<Activity>? = null

    fun start(ctx: Context, id: Int, emoji: String, title: String, sub: String = L.t(R.string.dl_overlay_mode)) {
        if (!runCatching { Prefs.bool(ctx, Prefs.KEY_DL_OVERLAY) }.getOrDefault(true)) return
        main.post {
            runCatching {
                val act = topActivity() ?: return@post
                remove(animated = false)
                val decor = act.window?.decorView as? ViewGroup ?: return@post
                val d = act.resources.displayMetrics.density
                fun dp(v: Float) = (v * d).toInt()

                val ring = Ring(act, d)
                val pct = TextView(act).apply {
                    setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f); typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER
                }
                val ringBox = FrameLayout(act).apply {
                    addView(ring, FrameLayout.LayoutParams(dp(30f), dp(30f)))
                    addView(pct, FrameLayout.LayoutParams(dp(30f), dp(30f)))
                }
                val label = TextView(act).apply {
                    setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); typeface = Typeface.DEFAULT_BOLD
                    maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                    text = "$emoji ${title.take(28)}"
                }
                val sub = TextView(act).apply {
                    setTextColor(Color.parseColor("#25F4EE")); setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    text = sub
                }
                val texts = LinearLayout(act).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(10f), 0, 0, 0)
                    addView(label); addView(sub)
                }
                val pill = LinearLayout(act).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(8f), dp(7f), dp(16f), dp(7f))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(28f).toFloat(); setColor(Color.parseColor("#E6161823"))
                        setStroke(dp(1f), Color.parseColor("#33FFFFFF"))
                    }
                    elevation = dp(8f).toFloat()
                    addView(ringBox); addView(texts)
                    isClickable = false; isFocusable = false
                }
                val lp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = statusBar(act) + dp(10f) }
                decor.addView(pill, lp)
                pill.translationY = -dp(80f).toFloat(); pill.alpha = 0f
                pill.animate().translationY(0f).alpha(1f).setDuration(380).setInterpolator(OvershootInterpolator(1.2f)).start()
                host = WeakReference(act)
                shown = Shown(id, pill, ring, label, pct)
                ring.spin()
            }
        }
    }

    fun progress(id: Int, percent: Int) {
        val s = shown ?: return
        if (s.id != id) return
        main.post {
            if (shown !== s) return@post
            s.ring.setProgress(percent / 100f)
            s.pct.text = "$percent"
        }
    }

    fun done(id: Int, ok: Boolean) {
        val s = shown ?: return
        if (s.id != id) return
        main.post {
            if (shown !== s) return@post
            s.ring.finish(ok)
            s.pct.text = if (ok) "✓" else "!"
            s.pct.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            main.postDelayed({ if (shown === s) remove(animated = true) }, if (ok) 1300 else 2200)
        }
    }

    private fun remove(animated: Boolean) {
        val s = shown ?: return
        shown = null
        val parent = s.root.parent as? ViewGroup ?: return
        if (!animated) { parent.removeView(s.root); return }
        s.root.animate().translationY(-s.root.height.toFloat() - 40f).alpha(0f).setDuration(260)
            .withEndAction { runCatching { parent.removeView(s.root) } }.start()
    }

    private fun statusBar(act: Activity): Int = runCatching {
        val insets = act.window.decorView.rootWindowInsets
        insets?.systemWindowInsetTop ?: 0
    }.getOrDefault(0).let { if (it > 0) it else (24 * act.resources.displayMetrics.density).toInt() }

    /** The resumed activity of this process (TikTok's or TikMod's). */
    fun topActivity(): Activity? = runCatching {
        val atClass = Class.forName("android.app.ActivityThread")
        val at = atClass.getMethod("currentActivityThread").invoke(null)
        val f = atClass.getDeclaredField("mActivities").apply { isAccessible = true }
        val map = f.get(at) as Map<*, *>
        var fallback: Activity? = null
        for (rec in map.values) {
            rec ?: continue
            val rc = rec.javaClass
            val act = rc.getDeclaredField("activity").apply { isAccessible = true }.get(rec) as? Activity ?: continue
            if (act.isFinishing) continue
            val paused = runCatching { rc.getDeclaredField("paused").apply { isAccessible = true }.getBoolean(rec) }.getOrDefault(true)
            if (!paused) return@runCatching act
            fallback = act
        }
        fallback
    }.getOrNull()

    /** A thin ring: spinning while the size isn't known, then the share done; turns green (or red) at the end. */
    private class Ring(ctx: Context, d: Float) : View(ctx) {
        private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3 * d; color = Color.parseColor("#33FFFFFF") }
        private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 3 * d; strokeCap = Paint.Cap.ROUND; color = Color.parseColor("#FE2C55")
        }
        private val box = RectF()
        private var shownP = 0f
        private var target = -1f // -1 = unknown: spinning
        private var angle = 0f
        private var anim: ValueAnimator? = null

        fun spin() {
            anim?.cancel()
            anim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 900; repeatCount = ValueAnimator.INFINITE
                addUpdateListener {
                    angle = (angle + 8f) % 360f
                    if (target >= 0f) shownP += (target - shownP) * 0.18f
                    invalidate()
                }
                start()
            }
        }

        fun setProgress(p: Float) { target = p.coerceIn(0f, 1f) }

        fun finish(ok: Boolean) {
            target = 1f; shownP = 1f
            arc.color = Color.parseColor(if (ok) "#2ED573" else "#FF4757")
            anim?.cancel(); invalidate()
        }

        override fun onDetachedFromWindow() { anim?.cancel(); super.onDetachedFromWindow() }

        override fun onDraw(c: Canvas) {
            val inset = arc.strokeWidth
            box.set(inset, inset, width - inset, height - inset)
            c.drawOval(box, track)
            if (target < 0f) c.drawArc(box, angle, 90f, false, arc)
            else c.drawArc(box, -90f, 360f * shownP, false, arc)
        }
    }
}
