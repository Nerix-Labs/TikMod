package com.mts.tikmod

import com.mts.tikmod.utils.LinkCleaner
import org.junit.Assert.assertEquals
import org.junit.Test

class LinkCleanerTest {
    @Test fun stripsTrackingFromVideoLinks() {
        assertEquals("https://www.tiktok.com/@user/video/7412345678901234567",
            LinkCleaner.cleanUrl("https://www.tiktok.com/@user/video/7412345678901234567?_t=ZS-8abc&_r=1"))
        assertEquals("https://www.tiktok.com/@user/video/1",
            LinkCleaner.cleanUrl("https://www.tiktok.com/@user/video/1?is_from_webapp=1&sender_device=pc&web_id=123"))
    }

    @Test fun keepsParametersLinksNeed() {
        assertEquals("https://www.tiktok.com/music/x-1?lang=he",
            LinkCleaner.cleanUrl("https://www.tiktok.com/music/x-1?lang=he&u_code=abc&utm_source=copy"))
    }

    @Test fun shortLinksAndOtherSitesUntouched() {
        assertEquals("https://vm.tiktok.com/ZMabc123/", LinkCleaner.cleanUrl("https://vm.tiktok.com/ZMabc123/"))
        assertEquals("see https://example.com/?a=1", LinkCleaner.clean("see https://example.com/?a=1"))
    }

    @Test fun cleansLinksInsideText() {
        assertEquals("Look at this https://www.tiktok.com/@a/video/2 wow",
            LinkCleaner.clean("Look at this https://www.tiktok.com/@a/video/2?_t=8x&_r=1 wow"))
    }
}
