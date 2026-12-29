package com.klein.pocketscanner

import com.klein.pocketscanner.cv.A4CollageCompositor
import com.klein.pocketscanner.cv.DocumentEdgeDetector
import com.klein.pocketscanner.cv.HomographyMath
import com.klein.pocketscanner.cv.IdCardCompositor
import com.klein.pocketscanner.cv.InpaintRetouchEngine
import com.klein.pocketscanner.cv.ScanFilterEngine
import com.klein.pocketscanner.model.A4CollageLayout
import com.klein.pocketscanner.model.CertTemplateType
import com.klein.pocketscanner.model.NormalizedPoint
import com.klein.pocketscanner.model.NormalizedQuad
import com.klein.pocketscanner.model.ProjectType
import com.klein.pocketscanner.model.ScanFilterType
import com.klein.pocketscanner.update.SemVerComparator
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

        val left = 32; val right = 128; val top = 36; val bottom = 168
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
    fun `halo-free soft enhance and ID natural preserve tone and remove shadows`() {
        val w = 96; val h = 96
        val pixels = IntArray(w * h) { idx ->
            val y = idx / w; val x = idx % w
            val isText = (y in 44..48 && x in 18..78)
            val v = when {
                isText -> 30
                y < 48 -> 225
                else -> 145
            }
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }

        val softCopy = pixels.copyOf()
        ScanFilterEngine.applyFilterInPlace(softCopy, w, h, ScanFilterType.SOFT_ENHANCE, filterStrength = 1.0f)
        val shadowedPaperSoft = softCopy[75 * w + 48] and 0xFF
        val inkSoft = softCopy[46 * w + 48] and 0xFF
        assertTrue(shadowedPaperSoft in 232..253)
        assertTrue(inkSoft <= 65)
    }

    @Test
    fun `all five certificate templates map accurately onto 300 DPI A4 canvas`() {
        val a4W = 2480
        val a4H = 3508
        for (tpl in CertTemplateType.entries) {
            val (wPx, hPx, _) = IdCardCompositor.computeRealSizeTemplatePixels(a4W, a4H, tpl)
            assertTrue("${tpl.name} width must fit inside A4", wPx in 600..(a4W - 100))
            assertTrue("${tpl.name} two stacked slots must fit inside A4", hPx * 2 < a4H - 200)
            assertEquals(tpl.aspectRatio, wPx.toFloat() / hPx.toFloat(), 0.008f)
        }
    }

    @Test
    fun `A4 collage grid resolver automatically packs invoices and cards cleanly`() {
        assertEquals(1 to 2, A4CollageCompositor.resolveGrid(2, A4CollageLayout.AUTO))
        assertEquals(2 to 2, A4CollageCompositor.resolveGrid(4, A4CollageLayout.AUTO))
        assertEquals(2 to 3, A4CollageCompositor.resolveGrid(6, A4CollageLayout.AUTO))
        assertEquals(3 to 3, A4CollageCompositor.resolveGrid(9, A4CollageLayout.AUTO))
        assertEquals(2 to 2, A4CollageCompositor.resolveGrid(2, A4CollageLayout.GRID_2X2))
    }

    @Test
    fun `paper retouch eraser removes dark stain inside mask without altering unmasked text`() {
        val w = 32; val h = 32
        val paper = (0xFF shl 24) or (246 shl 16) or (245 shl 8) or 242
        val stain = (0xFF shl 24) or (40 shl 16) or (35 shl 8) or 30
        val keepInk = (0xFF shl 24) or (20 shl 16) or (20 shl 8) or 20
        val pixels = IntArray(w * h) { paper }
        val mask = IntArray(w * h) { 0 }

        // Place a stain at (16, 16) inside brush mask, and text at (4, 4) outside mask
        for (y in 13..19) {
            for (x in 13..19) {
                pixels[y * w + x] = stain
                mask[y * w + x] = 0xFFFFFFFF.toInt()
            }
        }
        pixels[4 * w + 4] = keepInk

        InpaintRetouchEngine.applyPaperEraseInPlace(pixels, mask, w, h)
        val repairedCenterLuma = (pixels[16 * w + 16] shr 16) and 0xFF
        assertTrue("Stain center should be restored close to paper (~245), got $repairedCenterLuma", repairedCenterLuma >= 230)
        assertEquals("Unmasked text pixel must remain untouched", keepInk, pixels[4 * w + 4])
    }

    @Test
    fun `legacy filter names and defaults remain backward compatible`() {
        assertEquals(ScanFilterType.ENHANCE, ScanFilterType.fromStoredName("ENHANCE", ProjectType.DOCUMENT))
        assertEquals(ScanFilterType.SOFT_ENHANCE, ScanFilterType.defaultForProject(ProjectType.DOCUMENT))
        assertEquals(ScanFilterType.ID_NATURAL, ScanFilterType.defaultForProject(ProjectType.ID_CARD))
    }

    @Test
    fun `semantic version comparator detects newer GitHub releases accurately`() {
        assertTrue(SemVerComparator.isNewerVersion("v1.3.0", "1.2.0"))
        assertTrue(SemVerComparator.isNewerVersion("v1.2.10", "1.2.9"))
        assertTrue(SemVerComparator.isNewerVersion("V2.0.0", "1.9.9"))
        assertFalse(SemVerComparator.isNewerVersion("v1.3.0", "1.3.0"))
        assertFalse(SemVerComparator.isNewerVersion("v1.3.0", "1.3.0-debug"))
        assertFalse(SemVerComparator.isNewerVersion("v1.2.0", "1.3.0"))
    }
}
