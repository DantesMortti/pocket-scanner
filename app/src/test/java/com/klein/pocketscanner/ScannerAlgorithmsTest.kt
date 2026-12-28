package com.klein.pocketscanner

import com.klein.pocketscanner.cv.DocumentEdgeDetector
import com.klein.pocketscanner.cv.HomographyMath
import com.klein.pocketscanner.cv.IdCardCompositor
import com.klein.pocketscanner.cv.ScanFilterEngine
import com.klein.pocketscanner.model.NormalizedPoint
import com.klein.pocketscanner.model.NormalizedQuad
import com.klein.pocketscanner.model.ProjectType
import com.klein.pocketscanner.model.ScanFilterType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ScannerAlgorithmsTest {

    @Test
    fun `unordered 4 corners are ordered clockwise starting from top-left`() {
        val shuffled = listOf(
            NormalizedPoint(0.85f, 0.88f),
            NormalizedPoint(0.14f, 0.82f),
            NormalizedPoint(0.82f, 0.12f),
            NormalizedPoint(0.15f, 0.10f)
        )
        val quad = NormalizedQuad.fromUnorderedPoints(shuffled)
        assertTrue(quad.isConvexAndValid())
        assertEquals(0.15f, quad.topLeft.x, 1e-4f)
        assertEquals(0.10f, quad.topLeft.y, 1e-4f)
        assertEquals(0.82f, quad.topRight.x, 1e-4f)
        assertEquals(0.85f, quad.bottomRight.x, 1e-4f)
        assertEquals(0.14f, quad.bottomLeft.x, 1e-4f)
    }

    @Test
    fun `quad lerp and outward breathing margin preserve convexity`() {
        val q1 = NormalizedQuad.defaultInset(0.15f)
        val q2 = NormalizedQuad.defaultInset(0.05f)
        val mid = q1.lerpTo(q2, 0.5f)
        assertTrue(mid.isConvexAndValid())
        assertEquals(0.10f, mid.topLeft.x, 1e-4f)

        val expanded = q1.expandOutward(0.005f)
        assertTrue(expanded.isConvexAndValid())
        assertTrue(expanded.area() > q1.area())
    }

    @Test
    fun `self-intersecting bowtie quad is rejected by convexity check`() {
        val bowtie = NormalizedQuad(
            topLeft = NormalizedPoint(0.1f, 0.1f),
            topRight = NormalizedPoint(0.1f, 0.9f),
            bottomRight = NormalizedPoint(0.9f, 0.1f),
            bottomLeft = NormalizedPoint(0.9f, 0.9f)
        )
        assertFalse(bowtie.isConvexAndValid())
    }

    @Test
    fun `homography maps all four destination rectangle corners back to source quad corners`() {
        val quad = NormalizedQuad(
            topLeft = NormalizedPoint(0.18f, 0.12f),
            topRight = NormalizedPoint(0.84f, 0.16f),
            bottomRight = NormalizedPoint(0.91f, 0.89f),
            bottomLeft = NormalizedPoint(0.11f, 0.85f)
        )
        val srcW = 1000
        val srcH = 1400
        val dstW = 600
        val dstH = 850

        val h = HomographyMath.computeDstToSrcHomography(dstW, dstH, quad, srcW, srcH)

        val (tlX, tlY) = HomographyMath.mapPoint(h, 0.0, 0.0)
        assertEquals(quad.topLeft.x * (srcW - 1), tlX.toFloat(), 0.5f)
        assertEquals(quad.topLeft.y * (srcH - 1), tlY.toFloat(), 0.5f)

        val (trX, trY) = HomographyMath.mapPoint(h, (dstW - 1).toDouble(), 0.0)
        assertEquals(quad.topRight.x * (srcW - 1), trX.toFloat(), 0.5f)
        assertEquals(quad.topRight.y * (srcH - 1), trY.toFloat(), 0.5f)

        val (brX, brY) = HomographyMath.mapPoint(h, (dstW - 1).toDouble(), (dstH - 1).toDouble())
        assertEquals(quad.bottomRight.x * (srcW - 1), brX.toFloat(), 0.5f)
        assertEquals(quad.bottomRight.y * (srcH - 1), brY.toFloat(), 0.5f)

        val (blX, blY) = HomographyMath.mapPoint(h, 0.0, (dstH - 1).toDouble())
        assertEquals(quad.bottomLeft.x * (srcW - 1), blX.toFloat(), 0.5f)
        assertEquals(quad.bottomLeft.y * (srcH - 1), blY.toFloat(), 0.5f)
    }

    @Test
    fun `metric aspect ratio estimator recovers portrait A4 proportions`() {
        val a4Quad = NormalizedQuad(
            topLeft = NormalizedPoint(0.15f, 0.15f),
            topRight = NormalizedPoint(0.85f, 0.15f),
            bottomRight = NormalizedPoint(0.85f, 0.85f),
            bottomLeft = NormalizedPoint(0.15f, 0.85f)
        )
        // On a 1000 x 1414 frame, a centered 0.7 x 0.7 normalized box has physical ratio ~ 0.707 (A4)
        val ratio = HomographyMath.estimatePhysicalAspectRatio(a4Quad, 1000, 1414)
        assertEquals(210.0 / 297.0, ratio, 0.03)
    }

    @Test
    fun `auto edge detector locates bright document with internal text lines on dark desk`() {
        val w = 160
        val h = 200
        val deskColor = (0xFF shl 24) or (55 shl 16) or (42 shl 8) or 34
        val paperColor = (0xFF shl 24) or (238 shl 16) or (236 shl 8) or 232
        val textColor = (0xFF shl 24) or (35 shl 16) or (35 shl 8) or 35
        val pixels = IntArray(w * h) { deskColor }

        val left = 32
        val right = 128
        val top = 36
        val bottom = 168
        for (y in top..bottom) {
            for (x in left..right) {
                val isPrintedLine = (y in 55..145 && y % 9 == 0 && x in (left + 12)..(right - 12))
                pixels[y * w + x] = if (isPrintedLine) textColor else paperColor
            }
        }

        val detected = DocumentEdgeDetector.detectQuadFromPixels(pixels, w, h)
        assertTrue(detected.isConvexAndValid())
        assertTrue(abs(detected.topLeft.x - left.toFloat() / (w - 1)) < 0.07f)
        assertTrue(abs(detected.topLeft.y - top.toFloat() / (h - 1)) < 0.07f)
        assertTrue(abs(detected.bottomRight.x - right.toFloat() / (w - 1)) < 0.07f)
        assertTrue(abs(detected.bottomRight.y - bottom.toFloat() / (h - 1)) < 0.07f)
    }

    @Test
    fun `halo-free soft enhance and soft B&W remove paper shadow while preserving natural tone`() {
        val w = 96
        val h = 96
        // Simulate shadowed paper (luma 145 on bottom half, 225 on top half) with dark text block
        val pixels = IntArray(w * h) { idx ->
            val y = idx / w
            val x = idx % w
            val isText = (y in 44..48 && x in 18..78)
            val v = when {
                isText -> 30
                y < 48 -> 225
                else -> 145
            }
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }

        // 1. SOFT_ENHANCE at 100% strength: lifts shadowed paper smoothly without blinding 255 clip, no bright halo
        val softCopy = pixels.copyOf()
        ScanFilterEngine.applyFilterInPlace(softCopy, w, h, ScanFilterType.SOFT_ENHANCE, filterStrength = 1.0f)
        val shadowedPaperSoft = softCopy[75 * w + 48] and 0xFF
        val inkSoft = softCopy[46 * w + 48] and 0xFF
        assertTrue("Shadowed paper should be softly brightened >= 232, got $shadowedPaperSoft", shadowedPaperSoft >= 232)
        assertTrue("Soft enhance avoids harsh 255 clipping (<= 253), got $shadowedPaperSoft", shadowedPaperSoft <= 253)
        assertTrue("Ink remains crisp dark <= 65, got $inkSoft", inkSoft <= 65)

        // 2. ID_NATURAL preserves subtle security guilloche midtone (~195) without erasing it to pure white
        val idPixels = IntArray(w * h) { idx ->
            val isPattern = (idx % 2 == 0)
            val r = if (isPattern) 215 else 235
            val g = if (isPattern) 210 else 225
            val b = if (isPattern) 195 else 205
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        ScanFilterEngine.applyFilterInPlace(idPixels, w, h, ScanFilterType.ID_NATURAL, filterStrength = 0.85f)
        val p0 = idPixels[20] and 0xFF
        val p1 = idPixels[21] and 0xFF
        assertTrue("ID_NATURAL preserves subtle anti-counterfeit pattern contrast", abs(p1 - p0) >= 5)

        // 3. Soft BLACK_WHITE removes shadow cleanly
        val bwCopy = pixels.copyOf()
        ScanFilterEngine.applyFilterInPlace(bwCopy, w, h, ScanFilterType.BLACK_WHITE, filterStrength = 1.0f)
        val shadowedPaperBw = bwCopy[75 * w + 48] and 0xFF
        val inkBw = bwCopy[46 * w + 48] and 0xFF
        assertTrue("B&W paper >= 245, got $shadowedPaperBw", shadowedPaperBw >= 245)
        assertTrue("B&W ink <= 30, got $inkBw", inkBw <= 30)
    }

    @Test
    fun `legacy v1_0_0 filter names and project defaults resolve cleanly`() {
        assertEquals(ScanFilterType.ENHANCE, ScanFilterType.fromStoredName("ENHANCE", ProjectType.DOCUMENT))
        assertEquals(ScanFilterType.SOFT_ENHANCE, ScanFilterType.defaultForProject(ProjectType.DOCUMENT))
        assertEquals(ScanFilterType.ID_NATURAL, ScanFilterType.defaultForProject(ProjectType.ID_CARD))
    }

    @Test
    fun `ID card 1-to-1 physical size on 300 DPI A4 matches GB-11643 85_6x54mm ratio`() {
        val (cardW, cardH, _) = IdCardCompositor.computeRealSizeCardPixels(2480, 3508)
        assertEquals(1011, cardW)
        assertEquals(638, cardH)
        val ratio = cardW.toFloat() / cardH.toFloat()
        assertEquals(IdCardCompositor.ID_CARD_ASPECT_RATIO, ratio, 0.005f)
    }
}
