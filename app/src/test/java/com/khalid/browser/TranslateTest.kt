package com.khalid.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.2.0 page translation: batching and language codes (no network). */
class TranslateTest {
    @Test fun batchesKeepOrderAndLimits() {
        val texts = (0 until 250).map { "word $it ".repeat(it % 7 + 1) }
        val b = TrBatch.split(texts, maxItems = 60, maxChars = 900)
        assertEquals(0, b.first().first); assertEquals(texts.size - 1, b.last().last)
        b.zipWithNext().forEach { (x, y) -> assertEquals(x.last + 1, y.first) }
        b.forEach { r -> assertTrue(r.count() <= 60); assertTrue(r.count() == 1 || r.sumOf { texts[it].length } <= 900) }
        assertEquals(listOf(0 until 1), TrBatch.split(listOf("x".repeat(9000)), maxChars = 4000))
        assertTrue(TrBatch.split(emptyList()).isEmpty())
    }

    @Test fun languageCodes() {
        assertEquals("en", Langs.norm("en-US")); assertEquals("zh-TW", Langs.norm("zh-Hant")); assertEquals("zh-CN", Langs.norm("zh"))
        assertEquals("he", Langs.norm("iw")); assertEquals("", Langs.norm(null))
        assertTrue(Langs.same("en-GB", "en")); assertTrue(!Langs.same("zh-CN", "zh-TW")); assertTrue(!Langs.same("", "en"))
        assertEquals("It's <b> & \"x\"", TrBatch.unescape("It&#39;s &lt;b&gt; &amp; &quot;x&quot;"))
    }
}
