package com.mts.tikmod.hooks

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import com.mts.tikmod.Prefs
import com.mts.tikmod.R
import com.mts.tikmod.utils.L
import com.mts.tikmod.utils.MediaContext
import com.mts.tikmod.utils.TikModDownloader
import com.mts.tikmod.utils.XLog
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedHelpers

/**
 * The enlarged profile picture (tap the picture on someone's profile): a "Save HD" button on it, top corner,
 * opposite TikTok's close button. Saves the 1080x1080 picture, freshly looked up, the way the share sheet card does.
 */
class ProfileAvatarHook : BaseHook() {
    override val name: String = "Profile picture download"

    private val TAG = "tikmod_avatar_btn"

    override fun apply(classLoader: ClassLoader, context: Context?) {
        tryHook {
            val enlarge = XposedHelpers.findClassIfExists(ENLARGE, classLoader)
            part("enlarged picture screen", enlarge != null)
            XposedHelpers.findAndHookMethod(Activity::class.java, "onResume", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val act = param.thisObject as? Activity ?: return
                    if (!act.javaClass.name.contains("EnlargeAvatar")) return
                    if (!Prefs.isDownloadAvatar(act)) return
                    act.window?.decorView?.postDelayed({ runCatching { inject(act) }.onFailure { XLog.log("AvatarBtn: ${it.message}") } }, 150)
                }
            })
        }
    }

    private fun inject(act: Activity) {
        val decor = act.window?.decorView as? ViewGroup ?: return
        if (decor.findViewWithTag<View>(TAG) != null) return
        val who = profileFromIntent(act) ?: MediaContext.lastProfile
        XLog.log("AvatarBtn: enlarged picture of @${who?.handle} (${who?.avatars?.size} urls)")
        if (who == null) return
        val d = act.resources.displayMetrics.density
        fun dp(v: Float) = (v * d).toInt()
        val btn = TextView(act).apply {
            tag = TAG
            text = "⬇  " + L.t(R.string.avatar_save_hd)
            setTextColor(Color.WHITE); textSize = 14f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(0xFF25F4EE.toInt(), 0xFFFE2C55.toInt()))
                .apply { cornerRadius = dp(22f).toFloat() }
            setPadding(dp(22f), dp(12f), dp(22f), dp(12f))
            elevation = dp(6f).toFloat()
            setOnClickListener { v ->
                v.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                v.animate().scaleX(0.92f).scaleY(0.92f).setDuration(90).withEndAction { v.animate().scaleX(1f).scaleY(1f).setDuration(140).start() }.start()
                TikModDownloader.downloadAvatarOf(act, who.handle, who.nickname, who.avatars)
            }
        }
        // Under the picture, centered: clear of TikTok's close button (top corner) and its share row (bottom).
        val lp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(178f) }
        decor.addView(btn, lp)
        btn.alpha = 0f; btn.scaleX = 0.7f; btn.scaleY = 0.7f; btn.translationY = dp(24f).toFloat()
        btn.animate().alpha(1f).scaleX(1f).scaleY(1f).translationY(0f).setDuration(360).setInterpolator(android.view.animation.OvershootInterpolator(1.6f)).start()
    }

    /** The user the screen was opened for, when its intent carries one (a User object, or their handle / picture). */
    private fun profileFromIntent(act: Activity): MediaContext.Profile? = runCatching {
        val extras = act.intent?.extras ?: return@runCatching null
        var handle = ""; var nick = ""
        val urls = ArrayList<String>()
        fun walk(b: Bundle, depth: Int) {
            for (k in b.keySet()) {
                @Suppress("DEPRECATION") val v = runCatching { b.get(k) }.getOrNull() ?: continue
                if (depth == 0) XLog.log("AvatarBtn: extra $k = ${v.javaClass.name}")
                when {
                    v is Bundle && depth < 2 -> walk(v, depth + 1)
                    v.javaClass.name.endsWith(".User") -> MediaContext.profileOf(v)?.let { p ->
                        if (handle.isBlank()) handle = p.handle; if (nick.isBlank()) nick = p.nickname; urls += p.avatars
                    }
                    v is String && v.startsWith("http") && (k.contains("avatar", true) || k.contains("url", true)) -> urls += v
                    v is String && (k.equals("unique_id", true) || k.equals("uniqueId", true)) && handle.isBlank() -> handle = v
                    v is java.util.ArrayList<*> -> v.filterIsInstance<String>().filter { it.startsWith("http") }.let { urls += it }
                }
            }
        }
        walk(extras, 0)
        val last = MediaContext.lastProfile
        if (handle.isBlank() && last != null && (urls.isEmpty() || urls.any { u -> last.avatars.any { it.substringBefore('?') == u.substringBefore('?') } })) {
            handle = last.handle; nick = last.nickname
        }
        if (handle.isBlank() && urls.isEmpty()) null else MediaContext.Profile(handle, nick, urls.distinct())
    }.getOrNull()

    companion object {
        const val ENLARGE = "com.ss.android.ugc.profile.business.ur.enlarge.EnlargeAvatarActivity"
    }
}
