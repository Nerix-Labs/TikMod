package com.mts.tikmod

import com.mts.tikmod.utils.Scripts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScriptsTest {
    @Test fun findsTheDominantScript() {
        assertEquals(Scripts.HEBREW, Scripts.dominant("כשאתם תקועים עם האחד הזה בעבודה #fyp #viral"))
        assertEquals(Scripts.LATIN, Scripts.dominant("When you are stuck at work #פוריו"))
        assertEquals(Scripts.CYRILLIC, Scripts.dominant("Привет всем, как дела"))
        assertEquals(Scripts.CJK, Scripts.dominant("今日はとても楽しい一日でした"))
        assertEquals(Scripts.ARABIC, Scripts.dominant("مرحبا بكم جميعا"))
    }

    @Test fun captionsWithoutWordsHaveNoScript() {
        assertNull(Scripts.dominant("😂😂😂 #fyp #foryou"))
        assertNull(Scripts.dominant(""))
    }

    @Test fun filter() {
        val keep = setOf(Scripts.HEBREW, Scripts.LATIN)
        assertTrue(Scripts.allowed("שלום לכולם מה קורה", keep))
        assertTrue(Scripts.allowed("🔥🔥", keep))
        assertFalse(Scripts.allowed("Привет всем, как дела", keep))
        assertTrue(Scripts.allowed("Привет всем, как дела", emptySet()))
    }
}
