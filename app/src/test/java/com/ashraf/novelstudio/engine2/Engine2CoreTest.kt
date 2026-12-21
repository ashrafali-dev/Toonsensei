package com.ashraf.novelstudio.engine2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Engine2CoreTest {

    private fun det(cls: Int, score: Float, x1: Float, y1: Float, x2: Float, y2: Float) =
        Detection(cls, score, BoxF(x1, y1, x2, y2))

    @Test
    fun nmsRemovesOverlappingSameClassOnly() {
        val dets = listOf(
            det(DetClass.BUBBLE, 0.9f, 0f, 0f, 100f, 100f),
            det(DetClass.BUBBLE, 0.8f, 5f, 5f, 105f, 105f),
            det(DetClass.TEXT_BUBBLE, 0.85f, 10f, 10f, 90f, 90f),
        )
        val kept = Engine2Core.nms(dets)
        assertEquals(2, kept.size)
        assertEquals(0.9f, kept.first { it.cls == DetClass.BUBBLE }.score)
    }

    @Test
    fun pairRegionsDedupesTextBubbleAndTextFree() {
        // Same text detected twice (bubble + free) must become ONE region:
        // this was a real double-placement bug in the prototype.
        val dets = listOf(
            det(DetClass.BUBBLE, 0.93f, 0f, 0f, 200f, 120f),
            det(DetClass.TEXT_BUBBLE, 0.90f, 20f, 20f, 180f, 100f),
            det(DetClass.TEXT_FREE, 0.63f, 18f, 18f, 182f, 102f),
        )
        val regions = Engine2Core.pairRegions(dets)
        assertEquals(1, regions.size)
        assertNotNull(regions[0].bubbleBox)
        assertEquals(DetClass.TEXT_BUBBLE, regions[0].label)
    }

    @Test
    fun pairRegionsFreeTextHasNoBubble() {
        val dets = listOf(det(DetClass.TEXT_FREE, 0.8f, 0f, 0f, 100f, 40f))
        val regions = Engine2Core.pairRegions(dets)
        assertEquals(1, regions.size)
        assertNull(regions[0].bubbleBox)
    }

    @Test
    fun sampleBackgroundFindsWhiteBubbleInterior() {
        // White bubble interior with a few dark art pixels mixed in.
        val white = 0xFFFFFFFF.toInt()
        val dark = 0xFF101018.toInt()
        val pixels = IntArray(1000) { if (it % 10 == 0) dark else white }
        val bg = Engine2Core.sampleBackground(pixels)
        assertNotNull(bg)
        assertTrue(bg!!.r > 245 && bg.g > 245 && bg.b > 245)
        assertTrue(bg.isSolid)
    }

    @Test
    fun sampleBackgroundEmptyIsNull() {
        assertNull(Engine2Core.sampleBackground(IntArray(0)))
    }

    @Test
    fun blackCleanOnWhiteBubbleFailsSanityCheck() {
        // The old bug: white bubble, cleaned area ends up black.
        val bg = Engine2Core.BgSample(255, 255, 255, 0.9f, 1f)
        assertFalse(Engine2Core.cleanLooksRight(0f, bg))
        assertTrue(Engine2Core.cleanLooksRight(250f, bg))
    }

    @Test
    fun textColorFollowsBackgroundLuminance() {
        val white = Engine2Core.BgSample(255, 255, 255, 0.9f, 1f)
        val black = Engine2Core.BgSample(10, 10, 12, 0.9f, 1f)
        assertEquals(0xFF141414.toInt(), Engine2Core.textColors(white).first)
        assertEquals(0xFFF5F5F5.toInt(), Engine2Core.textColors(black).first)
    }

    @Test
    fun safeRectNeverSmallerThanTextBox() {
        val region = Region(
            textBox = BoxF(10f, 10f, 190f, 110f),
            bubbleBox = BoxF(0f, 0f, 200f, 120f),
            label = DetClass.TEXT_BUBBLE, score = 0.9f,
        )
        val safe = Engine2Core.safeRect(region)
        assertTrue(safe.x1 <= 10f && safe.y1 <= 10f && safe.x2 >= 190f && safe.y2 >= 110f)
    }

    @Test
    fun ctcDecodeCollapsesRepeatsAndBlanks() {
        // charset: class1='a', class2='b', class3=space
        val charset = listOf("a", "b")
        fun row(best: Int): FloatArray {
            val r = FloatArray(4) { 0f }
            r[best] = 1f
            return r
        }
        val logits = arrayOf(row(1), row(1), row(0), row(2), row(3), row(1))
        assertEquals("ab a", Engine2Core.ctcDecode(logits, charset))
    }

    @Test
    fun verticalJapaneseCropRotates() {
        assertTrue(Engine2Core.shouldRotateForOcr(BoxF(0f, 0f, 60f, 300f), "ja"))
        // Multi-column Japanese bubble: only slightly taller than wide, still vertical.
        assertTrue(Engine2Core.shouldRotateForOcr(BoxF(0f, 0f, 270f, 360f), "ja"))
        assertFalse(Engine2Core.shouldRotateForOcr(BoxF(0f, 0f, 300f, 60f), "ja"))
        // Chinese manhua is horizontal unless clearly vertical.
        assertFalse(Engine2Core.shouldRotateForOcr(BoxF(0f, 0f, 270f, 360f), "zh"))
        assertTrue(Engine2Core.shouldRotateForOcr(BoxF(0f, 0f, 60f, 300f), "zh"))
        assertFalse(Engine2Core.shouldRotateForOcr(BoxF(0f, 0f, 60f, 300f), "ko"))
    }
}
