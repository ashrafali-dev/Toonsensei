package com.ashraf.novelstudio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * User-script safety + ABP filter matching. The EasyList lines below are a real
 * fragment of https://easylist.to/easylist/easylist.txt (fetched 2026-12-21);
 * the example.com lines are plain ABP syntax examples.
 */
class ScriptFilterCoreTest {

    private val greasyForkScript = """
        // ==UserScript==
        // @name         Novel Helper
        // @description  Helps reading
        // @version      1.2
        // @match        https://*.example.com/chapter/*
        // @include      *novel-site.test/read*
        // @exclude      https://example.com/chapter/admin*
        // @run-at       document-start
        // ==/UserScript==
        console.log("hi");
    """.trimIndent()

    @Test
    fun metadataIsParsed() {
        val meta = ScriptCore.parseMetadata(greasyForkScript)
        assertEquals("Novel Helper", meta.name)
        assertEquals("1.2", meta.version)
        assertEquals("document-start", meta.runAt)
        assertEquals(listOf("https://*.example.com/chapter/*"), meta.matches)
        assertEquals(listOf("*novel-site.test/read*"), meta.includes)
        assertEquals(listOf("https://example.com/chapter/admin*"), meta.excludes)
    }

    @Test
    fun scriptRunsOnlyOnMatchingReaderPages() {
        val s = ScriptCore.fromCode("t1", greasyForkScript).copy(enabled = true)
        assertTrue(ScriptCore.shouldRun(s, ScriptCore.Pane.READER, "https://www.example.com/chapter/12"))
        assertTrue(ScriptCore.shouldRun(s, ScriptCore.Pane.READER, "https://novel-site.test/read/3"))
        assertFalse(ScriptCore.shouldRun(s, ScriptCore.Pane.READER, "https://example.com/about"))
        assertFalse(ScriptCore.shouldRun(s, ScriptCore.Pane.READER, "https://example.com/chapter/admin"))
        assertFalse(ScriptCore.shouldRun(s.copy(enabled = false), ScriptCore.Pane.READER, "https://www.example.com/chapter/12"))
    }

    @Test
    fun scriptNeverRunsInChatbotPaneOrOnChatbotHosts() {
        val allSites = ScriptCore.UserScript(
            id = "t2", name = "All", code = "1", enabled = true, sites = listOf("*")
        )
        // Even an all-sites script is refused outside the reader pane.
        assertFalse(ScriptCore.shouldRun(allSites, ScriptCore.Pane.CHATBOT, "https://example.com/chapter/1"))
        assertFalse(ScriptCore.shouldRun(allSites, ScriptCore.Pane.PREFETCH, "https://example.com/chapter/1"))
        // And refused on chatbot/login hosts even inside the reader pane.
        assertFalse(ScriptCore.shouldRun(allSites, ScriptCore.Pane.READER, "https://chatgpt.com/"))
        assertFalse(ScriptCore.shouldRun(allSites, ScriptCore.Pane.READER, "https://gemini.google.com/app"))
        assertFalse(ScriptCore.shouldRun(allSites, ScriptCore.Pane.READER, "https://chat.deepseek.com/"))
        assertFalse(ScriptCore.shouldRun(allSites, ScriptCore.Pane.READER, "https://claude.ai/chat"))
        assertFalse(ScriptCore.shouldRun(allSites, ScriptCore.Pane.READER, "https://accounts.google.com/signin"))
        assertTrue(ScriptCore.shouldRun(allSites, ScriptCore.Pane.READER, "https://example.com/chapter/1"))
    }

    @Test
    fun plainDomainSiteScope() {
        val s = ScriptCore.UserScript(
            id = "t3", name = "D", code = "1", enabled = true, sites = listOf("example.com")
        )
        assertTrue(ScriptCore.shouldRun(s, ScriptCore.Pane.READER, "https://example.com/a"))
        assertTrue(ScriptCore.shouldRun(s, ScriptCore.Pane.READER, "https://m.example.com/a"))
        assertFalse(ScriptCore.shouldRun(s, ScriptCore.Pane.READER, "https://notexample.com/a"))
        assertFalse(ScriptCore.shouldRun(s, ScriptCore.Pane.READER, "https://example.com.evil.test/a"))
    }

    @Test
    fun builtinsShipDisabled() {
        val builtins = ScriptCore.builtins()
        assertTrue(builtins.size >= 2)
        assertTrue(builtins.none { it.enabled })
        assertTrue(builtins.any { it.name.contains("Unlock copy") })
        assertTrue(builtins.any { it.name.contains("ad overlays") })
    }

    // Real EasyList fragment (2026-12-21) + ABP syntax examples.
    private val filterText = """
        [Adblock Plus 2.0]
        ! Title: EasyList
        -ad-manager/${'$'}~stylesheet
        -ads/assets/${'$'}script,domain=~web-ads.org
        &rb=&uuid=${'$'}third-party
        /js/doubleclick.min.js?v=
        ##.adsbygoogle-box
        ##.adsbygoogle-wrapper
        ||ads.example.com^
        ||tracker.example.net^${'$'}third-party
        @@||ads.example.com/allowed.js
        example.com##.ad-banner
        example.com#@#.ad-banner-keep
        ##.generic-ad
        0.0.0.0 popads.example.org
        ||cdn.example.com/banner/*${'$'}image
        ||unsupported.example.com^${'$'}redirect=noop.js
    """.trimIndent()

    @Test
    fun networkRulesMatch() {
        val parsed = FilterCore.parse(filterText)
        parsed.buildIndex()
        // ||host^ and subdomains
        assertNotNull(FilterCore.match(parsed, "https://ads.example.com/banner.js", "novel.test"))
        assertNotNull(FilterCore.match(parsed, "https://x.ads.example.com/a.png", "novel.test"))
        // @@ exception wins
        assertNull(FilterCore.match(parsed, "https://ads.example.com/allowed.js", "novel.test"))
        // $third-party: only from another site
        assertNotNull(FilterCore.match(parsed, "https://tracker.example.net/t.js", "novel.test"))
        assertNull(FilterCore.match(parsed, "https://tracker.example.net/t.js", "tracker.example.net"))
        // EasyList pattern rule with ~stylesheet
        assertNotNull(FilterCore.match(parsed, "https://cdn.test/x-ad-manager/y.js", "novel.test"))
        assertNull(FilterCore.match(parsed, "https://cdn.test/x-ad-manager/y.css", "novel.test"))
        // EasyList $script,domain=~web-ads.org
        assertNotNull(FilterCore.match(parsed, "https://cdn.test/a-ads/assets/x.js", "novel.test"))
        assertNull(FilterCore.match(parsed, "https://cdn.test/a-ads/assets/x.js", "web-ads.org"))
        // EasyList literal pattern
        assertNotNull(FilterCore.match(parsed, "https://site.test/js/doubleclick.min.js?v=2", "site.test"))
        // hosts-file line
        assertNotNull(FilterCore.match(parsed, "https://popads.example.org/pop.js", "novel.test"))
        // $image type restriction
        assertNotNull(FilterCore.match(parsed, "https://cdn.example.com/banner/a.png", "novel.test"))
        assertNull(FilterCore.match(parsed, "https://cdn.example.com/banner/a.js", "novel.test"))
        // Unsupported option rules are skipped, not half-applied
        assertNull(FilterCore.match(parsed, "https://unsupported.example.com/x.js", "novel.test"))
        assertTrue(parsed.skipped >= 1)
        // Unrelated request passes
        assertNull(FilterCore.match(parsed, "https://novel.test/chapter/1", "novel.test"))
    }

    @Test
    fun cosmeticRulesMatch() {
        val parsed = FilterCore.parse(filterText)
        val forExample = FilterCore.cosmeticSelectors(parsed, "www.example.com")
        assertTrue(".adsbygoogle-box" in forExample)
        assertTrue(".generic-ad" in forExample)
        assertTrue(".ad-banner" in forExample)
        val forOther = FilterCore.cosmeticSelectors(parsed, "other.test")
        assertTrue(".adsbygoogle-box" in forOther)
        assertFalse(".ad-banner" in forOther)
    }

    @Test
    fun largeListStaysFastEnough() {
        val sb = StringBuilder()
        for (i in 0 until 80_000) sb.append("||ads$i.example.com^\n")
        for (i in 0 until 5_000) sb.append("-banner-ad-$i/${'$'}image\n")
        val parsed = FilterCore.parse(sb.toString())
        parsed.buildIndex()
        assertEquals(85_000, parsed.networkCount)
        val start = System.nanoTime()
        var hits = 0
        for (i in 0 until 1_000) {
            if (FilterCore.match(parsed, "https://ads${i * 37 % 80_000}.example.com/x.js", "novel.test") != null) hits++
            if (FilterCore.match(parsed, "https://novel.test/chapter/$i", "novel.test") != null) hits++
        }
        val ms = (System.nanoTime() - start) / 1_000_000
        assertEquals(1_000, hits)
        // Generous ceiling: this is a smoke bound, not a benchmark.
        assertTrue("2000 matches took ${ms}ms", ms < 5_000)
    }
}
