package com.ashraf.novelstudio

import com.ashraf.novelstudio.BubbleDetectorCore as C
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Bubble-position arithmetic: detector model pixels -> slice pixels -> image fractions.
 * The example throughout is a 800x2000 webtoon slice on a low-RAM phone, where Koharu's
 * long side is capped at 384px (BubbleDetector.recommendedInputSize).
 */
class BubblePositionTest {

    /**
     * Real (non-identity) letterbox round trip. Tile (0,480,800,2000) is 800x1520; at a 384px
     * long side prepareTile resizes it to 202x384 on a 224x384 canvas, padX=11, padY=0,
     * scaleX=202/800, scaleY=384/1520. A balloon at slice (100,900)-(430,1140) therefore sits
     * at model (36.25,106.1)-(119.6,166.7), and decode must hand the slice box back (+-1px for
     * the floor/ceil). This pins the pad/scale/tile-offset algebra: it is exact, so position
     * error comes from model resolution, not from this transform.
     */
    @Test fun koharuLetterboxRoundTripIsExact() {
        val row = FloatArray(KoharuSegCore.ROW_SIZE)
        row[0] = 36.25f; row[1] = 106.1f; row[2] = 119.6f; row[3] = 166.7f
        row[4] = 0.9f; row[5] = 2f // balloon
        val proto = FloatArray(KoharuSegCore.PROTO_CHANNELS * 56 * 96) { 1f }
        val dets = KoharuSegCore.decode(
            row, proto, 56, 96, 224, 384,
            intArrayOf(0, 480, 800, 2000),
            KoharuSegCore.Letterbox(202f / 800f, 384f / 1520f, 11, 0, 202, 384)
        )
        assertEquals(1, dets.size)
        val d = dets[0]
        assertTrue("l=${d.l}", abs(d.l - 100) <= 1)
        assertTrue("t=${d.t}", abs(d.t - 900) <= 1)
        assertTrue("r=${d.r}", abs(d.r - 430) <= 1)
        assertTrue("b=${d.b}", abs(d.b - 1140) <= 1)
    }

    /**
     * A balloon crossing a tile edge: truncated to 120px tall in tile 1 (higher score),
     * whole 200px in the overlapping tile 2. IoU is 0.6, so the old merge kept both and the
     * smallest-area selection then placed the translation from the truncated box.
     * The fuller box must be the only survivor.
     */
    @Test fun mergeDropsTileEdgeTruncatedBox() {
        val truncated = C.Det(C.CLS_BUBBLE, 0.95f, 100, 1400, 400, 1520)
        val whole = C.Det(C.CLS_BUBBLE, 0.80f, 100, 1400, 400, 1600)
        val m = C.merge(listOf(truncated, whole))
        assertEquals(1, m.size)
        assertEquals(1600, m[0].b)
        // Order must not matter.
        val m2 = C.merge(listOf(whole, truncated))
        assertEquals(1, m2.size)
        assertEquals(1600, m2[0].b)
    }

    /** Two genuinely different neighbouring balloons must both survive the containment rule. */
    @Test fun mergeKeepsDistinctNeighbours() {
        val a = C.Det(C.CLS_BUBBLE, 0.9f, 100, 100, 400, 300)
        val b = C.Det(C.CLS_BUBBLE, 0.9f, 350, 250, 650, 450) // overlaps a corner only
        assertEquals(2, C.merge(listOf(a, b)).size)
        // A dialogue_text box inside a balloon is a different label: never merged away.
        val text = C.Det(C.CLS_TEXT_BUBBLE, 0.9f, 150, 150, 350, 250)
        assertEquals(2, C.merge(listOf(a, text)).size)
    }

    /**
     * Tiles cover the whole slice with overlap, so a balloon on a tile edge is seen
     * whole by the neighbouring tile (merge then keeps the bigger box, above).
     */
    @Test fun tallSliceTilesCoverWithOverlap() {
        val t = C.planTiles(800, 2000)
        assertEquals(2, t.size)
        for (tile in t) assertEquals(800, tile[2] - tile[0])
        assertEquals(0, t.first()[1])
        assertEquals(2000, t.last()[3])
        assertTrue("tiles overlap", t[1][1] < t[0][3])
    }
}
