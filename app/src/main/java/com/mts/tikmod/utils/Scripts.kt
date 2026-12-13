package com.mts.tikmod.utils

import java.lang.Character.UnicodeScript

/**
 * The writing system a caption is mostly in, for the feed's language filter. Captions without enough letters
 * (emoji, hashtags of numbers, nothing) have no script and always pass.
 */
object Scripts {
    const val HEBREW = "hebrew"
    const val LATIN = "latin"
    const val ARABIC = "arabic"
    const val CYRILLIC = "cyrillic"
    const val CJK = "cjk"
    const val OTHER = "other"
    val ALL = listOf(HEBREW, LATIN, ARABIC, CYRILLIC, CJK, OTHER)

    fun of(script: UnicodeScript): String = when (script) {
        UnicodeScript.HEBREW -> HEBREW
        UnicodeScript.LATIN -> LATIN
        UnicodeScript.ARABIC -> ARABIC
        UnicodeScript.CYRILLIC -> CYRILLIC
        UnicodeScript.HAN, UnicodeScript.HIRAGANA, UnicodeScript.KATAKANA, UnicodeScript.HANGUL -> CJK
        else -> OTHER
    }

    /** The dominant script of [text] (hashtags and @mentions left out), or null when it has under 4 letters. */
    fun dominant(text: String): String? {
        val counts = HashMap<String, Int>()
        val words = text.split(Regex("\\s+")).filterNot { it.startsWith("#") || it.startsWith("@") || it.startsWith("http") }
        var letters = 0
        for (w in words) {
            var i = 0
            while (i < w.length) {
                val cp = w.codePointAt(i)
                if (Character.isLetter(cp)) {
                    letters++
                    val s = of(runCatching { UnicodeScript.of(cp) }.getOrDefault(UnicodeScript.UNKNOWN))
                    counts[s] = (counts[s] ?: 0) + 1
                }
                i += Character.charCount(cp)
            }
        }
        if (letters < 4) return null
        return counts.maxByOrNull { it.value }?.key
    }

    /** Whether a caption may stay, with [allowed] scripts (empty = no filter). */
    fun allowed(text: String, allowed: Set<String>): Boolean {
        if (allowed.isEmpty()) return true
        val d = dominant(text) ?: return true
        return d in allowed
    }
}
