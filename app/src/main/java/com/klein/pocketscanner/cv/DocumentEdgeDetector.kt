package com.klein.pocketscanner.cv

import android.graphics.Bitmap
import com.klein.pocketscanner.model.DetectionGuidance
import com.klein.pocketscanner.model.LiveQuadDetection
import com.klein.pocketscanner.model.NormalizedPoint
import com.klein.pocketscanner.model.NormalizedQuad
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfDouble
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

data class ImageQualityReport(
    val sharpnessVariance: Double,
    val isLikelyBlurry: Boolean,
    val hintMessage: String?
)

/**
 * Standardized commercial-grade document & rounded-card quadrilateral detector:
 * - Primary engine: OpenCV 4.10 multi-channel (Closed-Luma + CIE Lab Color Opponent) Canny/Otsu contours,
 *   Douglas-Peucker approximation + 4-dominant-line intersection (accurately frames rounded ID cards!)
 *   + soft outward breathing margin (0.45%) so edge text/borders are never harshly clipped.
 * - Fallback engine: Pure Kotlin morphological + Sobel detector (also used in local JVM unit tests).
 */
object DocumentEdgeDetector {

    fun detectQuad(bitmap: Bitmap): NormalizedQuad {
        val live = detectQuadWithConfidence(bitmap, fastPreviewMode = false)
        return live.quad ?: NormalizedQuad.defaultInset(0.055f)
    }

    /**
     * Used by both Live Camera preview (fastPreviewMode = true) and Still Capture (fastPreviewMode = false).
     */
    fun detectQuadWithConfidence(
        bitmap: Bitmap,
        fastPreviewMode: Boolean = false
    ): LiveQuadDetection {
        if (OpenCvBridge.ensureInitialized()) {
            return detectWithOpenCv(bitmap, fastPreviewMode)
        }
        // Fallback if native OpenCV is unavailable
        val targetMax = if (fastPreviewMode) 180 else 240
        val scale = min(1f, targetMax.toFloat() / max(bitmap.width, bitmap.height).toFloat())
        val w = (bitmap.width * scale).roundToInt().coerceAtLeast(48)
        val h = (bitmap.height * scale).roundToInt().coerceAtLeast(48)
        val small = if (w == bitmap.width && h == bitmap.height) bitmap else Bitmap.createScaledBitmap(bitmap, w, h, true)
        val pixels = IntArray(w * h)
        small.getPixels(pixels, 0, w, 0, 0, w, h)
        if (small !== bitmap) small.recycle()

        val quad = detectQuadFromPixels(pixels, w, h)
        val isFallback = quad == NormalizedQuad.defaultInset(0.06f)
        return if (isFallback) {
            LiveQuadDetection(null, 0f, DetectionGuidance.SEARCHING)
        } else {
            classifyGuidance(quad, 0.78f)
        }
    }

    /**
     * Evaluates focus sharpness via OpenCV Laplacian variance so blurry handheld captures get a gentle tip.
     */
    fun assessSharpness(bitmap: Bitmap): ImageQualityReport {
        if (!OpenCvBridge.ensureInitialized()) {
            return ImageQualityReport(200.0, false, null)
        }
        val targetMax = 640
        val scale = min(1f, targetMax.toFloat() / max(bitmap.width, bitmap.height).toFloat())
        val w = (bitmap.width * scale).roundToInt().coerceAtLeast(64)
        val h = (bitmap.height * scale).roundToInt().coerceAtLeast(64)
        val small = if (w == bitmap.width && h == bitmap.height) bitmap else Bitmap.createScaledBitmap(bitmap, w, h, true)

        val rgba = Mat()
        val gray = Mat()
        val lap = Mat()
        val mean = MatOfDouble()
        val std = MatOfDouble()
        return try {
            Utils.bitmapToMat(small, rgba)
            Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY)
            Imgproc.Laplacian(gray, lap, CvType.CV_64F)
            Core.meanStdDev(lap, mean, std)
            val stdVal = std.toArray().firstOrNull() ?: 20.0
            val variance = stdVal * stdVal
            val blurry = variance < 58.0
            ImageQualityReport(
                sharpnessVariance = variance,
                isLikelyBlurry = blurry,
                hintMessage = if (blurry) "检测到画面略微模糊，若字迹不清建议手稳重拍" else null
            )
        } catch (_: Throwable) {
            ImageQualityReport(200.0, false, null)
        } finally {
            if (small !== bitmap) small.recycle()
            rgba.release()
            gray.release()
            lap.release()
            mean.release()
            std.release()
        }
    }

    private fun detectWithOpenCv(bitmap: Bitmap, fastPreviewMode: Boolean): LiveQuadDetection {
        val targetMax = if (fastPreviewMode) 280 else 420
        val scale = min(1.0, targetMax.toDouble() / max(bitmap.width, bitmap.height).toDouble())
        val w = (bitmap.width * scale).roundToInt().coerceAtLeast(64)
        val h = (bitmap.height * scale).roundToInt().coerceAtLeast(64)

        val srcRgba = Mat()
        val resizedRgba = Mat()
        val rgb = Mat()
        val lab = Mat()
        val gray = Mat()
        val closedGray = Mat()
        val gradMag = Mat()

        try {
            Utils.bitmapToMat(bitmap, srcRgba)
            if (w != bitmap.width || h != bitmap.height) {
                Imgproc.resize(srcRgba, resizedRgba, Size(w.toDouble(), h.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
            } else {
                srcRgba.copyTo(resizedRgba)
            }

            Imgproc.cvtColor(resizedRgba, rgb, Imgproc.COLOR_RGBA2RGB)
            Imgproc.cvtColor(rgb, gray, Imgproc.COLOR_RGB2GRAY)
            Imgproc.cvtColor(rgb, lab, Imgproc.COLOR_RGB2Lab)

            // 1. Morphological Closing erases dark printed characters inside the document while keeping outer borders crisp!
            val closeSize = if (fastPreviewMode) 7.0 else 9.0
            val closeKernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(closeSize, closeSize))
            Imgproc.morphologyEx(gray, closedGray, Imgproc.MORPH_CLOSE, closeKernel)
            Imgproc.GaussianBlur(closedGray, closedGray, Size(5.0, 5.0), 0.0)
            closeKernel.release()

            // Precompute Sobel gradient magnitude on closedGray for truthful edge scoring
            val gx = Mat()
            val gy = Mat()
            val absGx = Mat()
            val absGy = Mat()
            Imgproc.Sobel(closedGray, gx, CvType.CV_16S, 1, 0, 3)
            Imgproc.Sobel(closedGray, gy, CvType.CV_16S, 0, 1, 3)
            Core.convertScaleAbs(gx, absGx)
            Core.convertScaleAbs(gy, absGy)
            Core.addWeighted(absGx, 0.5, absGy, 0.5, 0.0, gradMag)
            gx.release(); gy.release(); absGx.release(); absGy.release()

            val candidateQuads = ArrayList<NormalizedQuad>(16)
            val dilate3 = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(3.0, 3.0))

            // Pipeline A: Multi-threshold Canny on text-erased Closed Grayscale
            val thresholds = if (fastPreviewMode) {
                arrayOf(32.0 to 96.0, 55.0 to 160.0)
            } else {
                arrayOf(24.0 to 72.0, 45.0 to 130.0, 70.0 to 195.0)
            }
            for ((t1, t2) in thresholds) {
                val edges = Mat()
                Imgproc.Canny(closedGray, edges, t1, t2)
                Imgproc.dilate(edges, edges, dilate3)
                collectQuadsFromBinary(edges, w, h, candidateQuads)
                edges.release()
            }

            // Pipeline B: Otsu Foreground Mask on Closed Grayscale
            run {
                val otsuMask = Mat()
                Imgproc.threshold(closedGray, otsuMask, 0.0, 255.0, Imgproc.THRESH_BINARY or Imgproc.THRESH_OTSU)
                collectQuadsFromBinary(otsuMask, w, h, candidateQuads)
                otsuMask.release()
            }

            // Pipeline C: Lab Border Color-Difference Segmentation (catches white/tinted cards on bright/wooden desks!)
            if (!fastPreviewMode || candidateQuads.isEmpty()) {
                val channels = ArrayList<Mat>(3)
                Core.split(lab, channels)
                val borderMean = estimateBorderMeanScalar(lab)
                val diffL = Mat()
                val diffA = Mat()
                val diffB = Mat()
                Core.absdiff(channels[0], Scalar(borderMean.`val`[0]), diffL)
                Core.absdiff(channels[1], Scalar(borderMean.`val`[1]), diffA)
                Core.absdiff(channels[2], Scalar(borderMean.`val`[2]), diffB)

                val colorDist = Mat()
                Core.addWeighted(diffL, 0.55, diffA, 0.85, 0.0, colorDist)
                Core.addWeighted(colorDist, 1.0, diffB, 0.85, 0.0, colorDist)
                Imgproc.GaussianBlur(colorDist, colorDist, Size(5.0, 5.0), 0.0)

                val colorMask = Mat()
                Imgproc.threshold(colorDist, colorMask, 0.0, 255.0, Imgproc.THRESH_BINARY or Imgproc.THRESH_OTSU)
                collectQuadsFromBinary(colorMask, w, h, candidateQuads)

                val colorEdges = Mat()
                Imgproc.Canny(colorDist, colorEdges, 28.0, 84.0)
                Imgproc.dilate(colorEdges, colorEdges, dilate3)
                collectQuadsFromBinary(colorEdges, w, h, candidateQuads)

                channels.forEach { it.release() }
                diffL.release(); diffA.release(); diffB.release()
                colorDist.release(); colorMask.release(); colorEdges.release()
            }

            dilate3.release()

            // Score all candidate quads against Sobel gradient support, convexity, interior angles & framing
            val gradBytes = ByteArray(w * h)
            gradMag.get(0, 0, gradBytes)
            val gradInts = IntArray(w * h) { idx -> gradBytes[idx].toInt() and 0xFF }

            var bestQuad: NormalizedQuad? = null
            var bestScore = Double.NEGATIVE_INFINITY

            for (rawCandidate in candidateQuads) {
                val candidate = rawCandidate.clamp()
                if (!candidate.isConvexAndValid(minArea = 0.055f)) continue
                val area = candidate.area()
                if (area > 0.965f) continue
                if (!hasHealthyInteriorAngles(candidate, w, h)) continue

                val gradSupport = scoreQuadAlongGradient(candidate, gradInts, w, h)
                val borderHugPenalty = countBorderHuggingCorners(candidate) * 12.0
                val centerBias = 1.0 - centerOffsetNormalized(candidate) * 0.35
                val areaTerm = sqrt(area.toDouble()) * 26.0
                val score = (gradSupport * 1.35 + areaTerm) * centerBias - borderHugPenalty

                if (score > bestScore) {
                    bestScore = score
                    bestQuad = candidate
                }
            }

            if (bestQuad == null || bestScore < 22.0) {
                return LiveQuadDetection(null, 0f, DetectionGuidance.SEARCHING)
            }

            // Refine corners gently along local gradient & add 0.42% soft outward breathing margin
            val refined = refineQuadToLocalGradient(bestQuad, gradInts, w, h)
                .expandOutward(margin = 0.0042f)
            val confidence = ((bestScore - 20.0) / 55.0).toFloat().coerceIn(0.25f, 0.99f)
            return classifyGuidance(refined, confidence)
        } catch (_: Throwable) {
            return LiveQuadDetection(null, 0f, DetectionGuidance.SEARCHING)
        } finally {
            srcRgba.release()
            resizedRgba.release()
            rgb.release()
            lab.release()
            gray.release()
            closedGray.release()
            gradMag.release()
        }
    }

    /**
     * Extracts convex 4-corner candidates from an OpenCV binary edge/mask image, including
     * 4-dominant-line intersection recovery for rounded-corner ID cards & notebooks!
     */
    private fun collectQuadsFromBinary(
        binary: Mat,
        width: Int,
        height: Int,
        outQuads: MutableList<NormalizedQuad>
    ) {
        val contours = ArrayList<MatOfPoint>()
        val hierarchy = Mat()
        Imgproc.findContours(binary, contours, hierarchy, Imgproc.RETR_LIST, Imgproc.CHAIN_APPROX_SIMPLE)
        hierarchy.release()

        val frameArea = (width * height).toDouble()
        val sorted = contours
            .asSequence()
            .map { it to Imgproc.contourArea(it) }
            .filter { (_, area) -> area >= frameArea * 0.055 && area <= frameArea * 0.965 }
            .sortedByDescending { it.second }
            .take(6)
            .toList()

        val wf = (width - 1).toFloat().coerceAtLeast(1f)
        val hf = (height - 1).toFloat().coerceAtLeast(1f)

        for ((contour, _) in sorted) {
            val hullIndices = org.opencv.core.MatOfInt()
            Imgproc.convexHull(contour, hullIndices, false)
            val contourPts = contour.toArray()
            val idxs = hullIndices.toArray()
            hullIndices.release()
            if (idxs.size < 4) continue

            val hullPts = Array(idxs.size) { i -> contourPts[idxs[i]] }
            val hull2f = MatOfPoint2f(*hullPts)
            val peri = Imgproc.arcLength(hull2f, true)

            for (epsFactor in doubleArrayOf(0.016, 0.024, 0.035, 0.048)) {
                val approx = MatOfPoint2f()
                Imgproc.approxPolyDP(hull2f, approx, epsFactor * peri, true)
                val pts = approx.toArray()
                approx.release()

                if (pts.size == 4) {
                    val normPts = pts.map { p ->
                        NormalizedPoint((p.x.toFloat() / wf).coerceIn(0f, 1f), (p.y.toFloat() / hf).coerceIn(0f, 1f))
                    }
                    outQuads.add(NormalizedQuad.fromUnorderedPoints(normPts))
                } else if (pts.size in 5..8) {
                    // Rounded ID card / notebook recovery: intersect the 4 longest edges of the polygon!
                    intersectFourDominantEdges(pts, wf, hf)?.let { outQuads.add(it) }
                }
            }
            hull2f.release()
        }

        contours.forEach { it.release() }
    }

    /**
     * Given a 5..8-vertex convex polygon (e.g. rounded-corner ID card), picks the 4 longest straight
     * sides in cyclic order and intersects adjacent lines to recover the true unclipped 4 corners!
     */
    private fun intersectFourDominantEdges(pts: Array<Point>, wf: Float, hf: Float): NormalizedQuad? {
        val n = pts.size
        data class Seg(val index: Int, val p1: Point, val p2: Point, val length: Double)
        val segs = (0 until n).map { i ->
            val a = pts[i]
            val b = pts[(i + 1) % n]
            Seg(i, a, b, hypot(b.x - a.x, b.y - a.y))
        }
        val top4 = segs.sortedByDescending { it.length }.take(4).sortedBy { it.index }
        if (top4.size < 4) return null

        val intersections = ArrayList<NormalizedPoint>(4)
        for (i in 0 until 4) {
            val s1 = top4[i]
            val s2 = top4[(i + 1) % 4]
            val inter = lineIntersection(s1.p1, s1.p2, s2.p1, s2.p2) ?: return null
            val nx = inter.x.toFloat() / wf
            val ny = inter.y.toFloat() / hf
            if (nx < -0.05f || nx > 1.05f || ny < -0.05f || ny > 1.05f) return null
            intersections.add(NormalizedPoint(nx.coerceIn(0f, 1f), ny.coerceIn(0f, 1f)))
        }
        val quad = NormalizedQuad.fromUnorderedPoints(intersections)
        return if (quad.isConvexAndValid(0.05f)) quad else null
    }

    private fun lineIntersection(p1: Point, p2: Point, p3: Point, p4: Point): Point? {
        val x1 = p1.x; val y1 = p1.y
        val x2 = p2.x; val y2 = p2.y
        val x3 = p3.x; val y3 = p3.y
        val x4 = p4.x; val y4 = p4.y
        val denom = (x1 - x2) * (y3 - y4) - (y1 - y2) * (x3 - x4)
        if (abs(denom) < 1e-6) return null
        val det1 = x1 * y2 - y1 * x2
        val det2 = x3 * y4 - y3 * x4
        val px = (det1 * (x3 - x4) - (x1 - x2) * det2) / denom
        val py = (det1 * (y3 - y4) - (y1 - y2) * det2) / denom
        return Point(px, py)
    }

    private fun estimateBorderMeanScalar(lab: Mat): Scalar {
        val w = lab.cols()
        val h = lab.rows()
        val band = max(2, min(w, h) / 20)
        val top = lab.submat(0, band, 0, w)
        val bottom = lab.submat(h - band, h, 0, w)
        val mTop = Core.mean(top)
        val mBot = Core.mean(bottom)
        top.release()
        bottom.release()
        return Scalar(
            (mTop.`val`[0] + mBot.`val`[0]) * 0.5,
            (mTop.`val`[1] + mBot.`val`[1]) * 0.5,
            (mTop.`val`[2] + mBot.`val`[2]) * 0.5
        )
    }

    private fun classifyGuidance(quad: NormalizedQuad, confidence: Float): LiveQuadDetection {
        val area = quad.area()
        if (area < 0.14f) {
            return LiveQuadDetection(quad, confidence, DetectionGuidance.TOO_SMALL)
        }
        val topW = quad.topLeft.distanceTo(quad.topRight)
        val botW = quad.bottomLeft.distanceTo(quad.bottomRight)
        val leftH = quad.topLeft.distanceTo(quad.bottomLeft)
        val rightH = quad.topRight.distanceTo(quad.bottomRight)
        val wSkew = min(topW, botW) / max(topW, botW).coerceAtLeast(1e-4f)
        val hSkew = min(leftH, rightH) / max(leftH, rightH).coerceAtLeast(1e-4f)
        if (wSkew < 0.52f || hSkew < 0.52f) {
            return LiveQuadDetection(quad, confidence, DetectionGuidance.TOO_SKEWED)
        }
        return LiveQuadDetection(quad, confidence, DetectionGuidance.HOLD_STEADY)
    }

    private fun centerOffsetNormalized(quad: NormalizedQuad): Double {
        val cx = (quad.topLeft.x + quad.topRight.x + quad.bottomRight.x + quad.bottomLeft.x) * 0.25
        val cy = (quad.topLeft.y + quad.topRight.y + quad.bottomRight.y + quad.bottomLeft.y) * 0.25
        return hypot(cx - 0.5, cy - 0.5)
    }

    /**
     * Pure-Kotlin pixel-array detector (used in JVM unit tests and as native-free fallback).
     */
    fun detectQuadFromPixels(pixels: IntArray, width: Int, height: Int): NormalizedQuad {
        if (width < 24 || height < 24) return NormalizedQuad.defaultInset()

        val paperScore = IntArray(width * height)
        val luma = IntArray(width * height)

        for (i in pixels.indices) {
            val c = pixels[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            val y = (r * 77 + g * 150 + b * 29) shr 8
            val maxCh = max(r, max(g, b))
            val minCh = min(r, min(g, b))
            val sat = maxCh - minCh
            luma[i] = y
            paperScore[i] = (y - (sat * 3) / 10).coerceIn(0, 255)
        }

        // Morphological close (3x3 dilate -> 3x3 erode) to suppress thin text noise inside paper
        val closedLuma = erode3x3(dilate3x3(luma, width, height), width, height)
        val blurredLuma = boxBlur3x3(closedLuma, width, height)
        val blurredPaper = boxBlur3x3(erode3x3(dilate3x3(paperScore, width, height), width, height), width, height)
        val gradient = computeSobelMagnitude(blurredLuma, width, height)

        val candidates = mutableListOf<NormalizedQuad>()

        val otsu = computeOtsuThreshold(blurredPaper)
        for (offset in intArrayOf(-12, 0, 14)) {
            val thresh = (otsu + offset).coerceIn(30, 235)
            val mask = BooleanArray(width * height) { idx -> blurredPaper[idx] >= thresh }
            extractComponentQuad(mask, width, height)?.let { candidates.add(it) }
        }

        var sr = 0L; var sg = 0L; var sb = 0L; var cnt = 0
        val margin = max(2, min(width, height) / 25)
        for (y in 0 until height) {
            for (x in 0 until width) {
                if (x < margin || x >= width - margin || y < margin || y >= height - margin) {
                    val c = pixels[y * width + x]
                    sr += (c shr 16) and 0xFF
                    sg += (c shr 8) and 0xFF
                    sb += c and 0xFF
                    cnt++
                }
            }
        }
        val borderMeanR = (sr / max(1, cnt)).toInt()
        val borderMeanG = (sg / max(1, cnt)).toInt()
        val borderMeanB = (sb / max(1, cnt)).toInt()

        val diffField = IntArray(width * height) { idx ->
            val c = pixels[idx]
            val dr = abs(((c shr 16) and 0xFF) - borderMeanR)
            val dg = abs(((c shr 8) and 0xFF) - borderMeanG)
            val db = abs((c and 0xFF) - borderMeanB)
            (dr + dg + db).coerceIn(0, 255)
        }
        val blurredDiff = boxBlur3x3(diffField, width, height)
        val diffThreshold = computeOtsuThreshold(blurredDiff).coerceAtLeast(28)
        val diffMask = BooleanArray(width * height) { idx -> blurredDiff[idx] >= diffThreshold }
        extractComponentQuad(diffMask, width, height)?.let { candidates.add(it) }

        detectGradientBoxQuad(gradient, width, height)?.let { candidates.add(it) }

        var bestQuad: NormalizedQuad? = null
        var bestScore = Double.NEGATIVE_INFINITY

        for (quad in candidates) {
            if (!quad.isConvexAndValid(minArea = 0.08f)) continue
            val area = quad.area()
            if (area > 0.96f) continue
            if (!hasHealthyInteriorAngles(quad, width, height)) continue

            val edgeGradScore = scoreQuadAlongGradient(quad, gradient, width, height)
            val borderPenalty = countBorderHuggingCorners(quad) * 14.0
            val areaBonus = sqrt(area.toDouble()) * 22.0
            val totalScore = edgeGradScore + areaBonus - borderPenalty

            if (totalScore > bestScore) {
                bestScore = totalScore
                bestQuad = quad
            }
        }

        return if (bestQuad != null && bestScore > 26.0) {
            refineQuadToLocalGradient(bestQuad, gradient, width, height)
                .expandOutward(0.004f)
        } else {
            NormalizedQuad.defaultInset(0.06f)
        }
    }

    private fun extractComponentQuad(mask: BooleanArray, width: Int, height: Int): NormalizedQuad? {
        val visited = BooleanArray(width * height)
        val queue = IntArray(width * height)
        val centerX = width / 2
        val centerY = height / 2

        var bestComponentPoints: IntArray? = null
        var bestWeight = -1.0

        for (startY in 2 until height - 2 step 2) {
            for (startX in 2 until width - 2 step 2) {
                val startIdx = startY * width + startX
                if (!mask[startIdx] || visited[startIdx]) continue

                var head = 0
                var tail = 0
                queue[tail++] = startIdx
                visited[startIdx] = true

                var sumX = 0L
                var sumY = 0L
                var touchesLeft = false
                var touchesRight = false
                var touchesTop = false
                var touchesBottom = false

                while (head < tail) {
                    val curr = queue[head++]
                    val cx = curr % width
                    val cy = curr / width
                    sumX += cx
                    sumY += cy

                    if (cx <= 1) touchesLeft = true
                    if (cx >= width - 2) touchesRight = true
                    if (cy <= 1) touchesTop = true
                    if (cy >= height - 2) touchesBottom = true

                    if (cx > 0) {
                        val n = curr - 1
                        if (mask[n] && !visited[n]) { visited[n] = true; queue[tail++] = n }
                    }
                    if (cx < width - 1) {
                        val n = curr + 1
                        if (mask[n] && !visited[n]) { visited[n] = true; queue[tail++] = n }
                    }
                    if (cy > 0) {
                        val n = curr - width
                        if (mask[n] && !visited[n]) { visited[n] = true; queue[tail++] = n }
                    }
                    if (cy < height - 1) {
                        val n = curr + width
                        if (mask[n] && !visited[n]) { visited[n] = true; queue[tail++] = n }
                    }
                }

                val count = tail
                val areaRatio = count.toDouble() / (width * height).toDouble()
                if (areaRatio < 0.07 || areaRatio > 0.94) continue
                var touchesBorders = 0
                if (touchesLeft) touchesBorders++
                if (touchesRight) touchesBorders++
                if (touchesTop) touchesBorders++
                if (touchesBottom) touchesBorders++
                if (touchesBorders >= 4) continue

                val meanX = sumX.toDouble() / count
                val meanY = sumY.toDouble() / count
                val distFromCenter = hypot((meanX - centerX) / width, (meanY - centerY) / height)
                val weight = count * (1.15 - distFromCenter)
                if (weight > bestWeight) {
                    bestWeight = weight
                    bestComponentPoints = queue.copyOfRange(0, count)
                }
            }
        }

        val comp = bestComponentPoints ?: return null
        val inComp = BooleanArray(width * height)
        for (idx in comp) inComp[idx] = true

        val boundaryX = ArrayList<Int>(512)
        val boundaryY = ArrayList<Int>(512)
        for (idx in comp) {
            val x = idx % width
            val y = idx / width
            val isBoundary = x == 0 || x == width - 1 || y == 0 || y == height - 1 ||
                !inComp[idx - 1] || !inComp[idx + 1] || !inComp[idx - width] || !inComp[idx + width]
            if (isBoundary) {
                boundaryX.add(x)
                boundaryY.add(y)
            }
        }
        if (boundaryX.size < 16) return null

        var bestRotatedQuad: NormalizedQuad? = null
        var maxQuadArea = 0f

        for (deg in intArrayOf(0, 12, -12, 24, -24, 36, -36)) {
            val rad = Math.toRadians((45 + deg).toDouble())
            val c1 = cos(rad)
            val s1 = sin(rad)
            val c2 = -s1
            val s2 = c1

            var minU = Double.POSITIVE_INFINITY; var maxU = Double.NEGATIVE_INFINITY
            var minV = Double.POSITIVE_INFINITY; var maxV = Double.NEGATIVE_INFINITY
            var iMinU = 0; var iMaxU = 0; var iMinV = 0; var iMaxV = 0

            for (i in boundaryX.indices) {
                val px = boundaryX[i].toDouble() / (width - 1).toDouble()
                val py = boundaryY[i].toDouble() / (height - 1).toDouble()
                val u = px * c1 + py * s1
                val v = px * c2 + py * s2
                if (u < minU) { minU = u; iMinU = i }
                if (u > maxU) { maxU = u; iMaxU = i }
                if (v < minV) { minV = v; iMinV = i }
                if (v > maxV) { maxV = v; iMaxV = i }
            }

            if (setOf(iMinU, iMaxU, iMinV, iMaxV).size < 4) continue
            val pts = listOf(iMinU, iMaxU, iMinV, iMaxV).map { idx ->
                NormalizedPoint(
                    x = boundaryX[idx].toFloat() / (width - 1).toFloat(),
                    y = boundaryY[idx].toFloat() / (height - 1).toFloat()
                )
            }
            val quad = NormalizedQuad.fromUnorderedPoints(pts)
            val area = quad.area()
            if (quad.isConvexAndValid(0.06f) && area > maxQuadArea) {
                maxQuadArea = area
                bestRotatedQuad = quad
            }
        }
        return bestRotatedQuad
    }

    private fun detectGradientBoxQuad(gradient: IntArray, width: Int, height: Int): NormalizedQuad? {
        val rowEnergy = IntArray(height)
        val colEnergy = IntArray(width)
        val xStart = width / 5; val xEnd = (width * 4) / 5
        val yStart = height / 5; val yEnd = (height * 4) / 5

        for (y in 2 until height - 2) {
            var sum = 0
            for (x in xStart until xEnd) sum += gradient[y * width + x]
            rowEnergy[y] = sum / max(1, xEnd - xStart)
        }
        for (x in 2 until width - 2) {
            var sum = 0
            for (y in yStart until yEnd) sum += gradient[y * width + x]
            colEnergy[x] = sum / max(1, yEnd - yStart)
        }

        val topY = (3 until height * 2 / 5).maxByOrNull { rowEnergy[it] } ?: return null
        val bottomY = (height * 3 / 5 until height - 3).maxByOrNull { rowEnergy[it] } ?: return null
        val leftX = (3 until width * 2 / 5).maxByOrNull { colEnergy[it] } ?: return null
        val rightX = (width * 3 / 5 until width - 3).maxByOrNull { colEnergy[it] } ?: return null

        if (rowEnergy[topY] < 22 || rowEnergy[bottomY] < 22 || colEnergy[leftX] < 22 || colEnergy[rightX] < 22) {
            return null
        }

        val wf = (width - 1).toFloat()
        val hf = (height - 1).toFloat()
        return NormalizedQuad(
            topLeft = NormalizedPoint(leftX / wf, topY / hf),
            topRight = NormalizedPoint(rightX / wf, topY / hf),
            bottomRight = NormalizedPoint(rightX / wf, bottomY / hf),
            bottomLeft = NormalizedPoint(leftX / wf, bottomY / hf)
        )
    }

    private fun refineQuadToLocalGradient(
        quad: NormalizedQuad,
        gradient: IntArray,
        width: Int,
        height: Int
    ): NormalizedQuad {
        val stepX = 1f / (width - 1).toFloat()
        val stepY = 1f / (height - 1).toFloat()
        var currentScore = scoreQuadAlongGradient(quad, gradient, width, height)
        val corners = quad.toList().toMutableList()

        for (cornerIdx in 0 until 4) {
            var bestCorner = corners[cornerIdx]
            for (dy in -2..2) {
                for (dx in -2..2) {
                    if (dx == 0 && dy == 0) continue
                    val candidatePt = NormalizedPoint(
                        x = (corners[cornerIdx].x + dx * stepX).coerceIn(0.005f, 0.995f),
                        y = (corners[cornerIdx].y + dy * stepY).coerceIn(0.005f, 0.995f)
                    )
                    val tempList = corners.toMutableList()
                    tempList[cornerIdx] = candidatePt
                    val testQuad = NormalizedQuad(tempList[0], tempList[1], tempList[2], tempList[3])
                    if (!testQuad.isConvexAndValid(0.06f)) continue
                    val s = scoreQuadAlongGradient(testQuad, gradient, width, height)
                    if (s > currentScore) {
                        currentScore = s
                        bestCorner = candidatePt
                    }
                }
            }
            corners[cornerIdx] = bestCorner
        }
        return NormalizedQuad(corners[0], corners[1], corners[2], corners[3]).clamp()
    }

    private fun scoreQuadAlongGradient(
        quad: NormalizedQuad,
        gradient: IntArray,
        width: Int,
        height: Int
    ): Double {
        val pts = quad.toList()
        val samplesPerEdge = 40
        var total = 0.0
        for (i in 0 until 4) {
            val a = pts[i]
            val b = pts[(i + 1) % 4]
            for (s in 1 until samplesPerEdge) {
                val t = s.toFloat() / samplesPerEdge.toFloat()
                val px = ((a.x + (b.x - a.x) * t) * (width - 1)).roundToInt().coerceIn(1, width - 2)
                val py = ((a.y + (b.y - a.y) * t) * (height - 1)).roundToInt().coerceIn(1, height - 2)
                var localMax = 0
                for (oy in -1..1) {
                    for (ox in -1..1) {
                        val g = gradient[(py + oy) * width + (px + ox)]
                        if (g > localMax) localMax = g
                    }
                }
                total += localMax
            }
        }
        return total / (4.0 * (samplesPerEdge - 1))
    }

    private fun hasHealthyInteriorAngles(quad: NormalizedQuad, width: Int, height: Int): Boolean {
        val pts = quad.toList().map { NormalizedPoint(it.x * width, it.y * height) }
        for (i in 0 until 4) {
            val prev = pts[(i + 3) % 4]
            val curr = pts[i]
            val next = pts[(i + 1) % 4]
            val v1x = (prev.x - curr.x).toDouble()
            val v1y = (prev.y - curr.y).toDouble()
            val v2x = (next.x - curr.x).toDouble()
            val v2y = (next.y - curr.y).toDouble()
            val n1 = hypot(v1x, v1y)
            val n2 = hypot(v2x, v2y)
            if (n1 < 12.0 || n2 < 12.0) return false
            val cosTheta = (v1x * v2x + v1y * v2y) / (n1 * n2)
            if (abs(cosTheta) > 0.74) return false
        }
        return true
    }

    private fun countBorderHuggingCorners(quad: NormalizedQuad): Int {
        val eps = 0.014f
        return quad.toList().count { pt ->
            pt.x < eps || pt.x > 1f - eps || pt.y < eps || pt.y > 1f - eps
        }
    }

    private fun dilate3x3(src: IntArray, width: Int, height: Int): IntArray {
        val dst = IntArray(src.size)
        for (y in 0 until height) {
            val y0 = max(0, y - 1); val y2 = min(height - 1, y + 1)
            for (x in 0 until width) {
                val x0 = max(0, x - 1); val x2 = min(width - 1, x + 1)
                var m = 0
                for (yy in y0..y2) {
                    for (xx in x0..x2) {
                        val v = src[yy * width + xx]
                        if (v > m) m = v
                    }
                }
                dst[y * width + x] = m
            }
        }
        return dst
    }

    private fun erode3x3(src: IntArray, width: Int, height: Int): IntArray {
        val dst = IntArray(src.size)
        for (y in 0 until height) {
            val y0 = max(0, y - 1); val y2 = min(height - 1, y + 1)
            for (x in 0 until width) {
                val x0 = max(0, x - 1); val x2 = min(width - 1, x + 1)
                var m = 255
                for (yy in y0..y2) {
                    for (xx in x0..x2) {
                        val v = src[yy * width + xx]
                        if (v < m) m = v
                    }
                }
                dst[y * width + x] = m
            }
        }
        return dst
    }

    private fun boxBlur3x3(src: IntArray, width: Int, height: Int): IntArray {
        val dst = IntArray(src.size)
        for (y in 0 until height) {
            val y0 = max(0, y - 1); val y2 = min(height - 1, y + 1)
            for (x in 0 until width) {
                val x0 = max(0, x - 1); val x2 = min(width - 1, x + 1)
                val sum =
                    src[y0 * width + x0] + src[y0 * width + x] + src[y0 * width + x2] +
                    src[y * width + x0] + src[y * width + x] + src[y * width + x2] +
                    src[y2 * width + x0] + src[y2 * width + x] + src[y2 * width + x2]
                dst[y * width + x] = sum / 9
            }
        }
        return dst
    }

    private fun computeSobelMagnitude(luma: IntArray, width: Int, height: Int): IntArray {
        val grad = IntArray(width * height)
        for (y in 1 until height - 1) {
            val rowAbove = (y - 1) * width
            val rowCurr = y * width
            val rowBelow = (y + 1) * width
            for (x in 1 until width - 1) {
                val gx =
                    -luma[rowAbove + x - 1] + luma[rowAbove + x + 1] -
                    2 * luma[rowCurr + x - 1] + 2 * luma[rowCurr + x + 1] -
                    luma[rowBelow + x - 1] + luma[rowBelow + x + 1]
                val gy =
                    -luma[rowAbove + x - 1] - 2 * luma[rowAbove + x] - luma[rowAbove + x + 1] +
                    luma[rowBelow + x - 1] + 2 * luma[rowBelow + x] + luma[rowBelow + x + 1]
                grad[rowCurr + x] = min(255, (abs(gx) + abs(gy)) shr 2)
            }
        }
        return grad
    }

    private fun computeOtsuThreshold(values: IntArray): Int {
        val hist = IntArray(256)
        for (v in values) hist[v.coerceIn(0, 255)]++
        val total = values.size
        var sumAll = 0L
        for (i in 0..255) sumAll += i.toLong() * hist[i]

        var sumB = 0L
        var wB = 0
        var maxVar = -1.0
        var bestT = 128

        for (t in 0..255) {
            wB += hist[t]
            if (wB == 0) continue
            val wF = total - wB
            if (wF == 0) break

            sumB += t.toLong() * hist[t]
            val mB = sumB.toDouble() / wB
            val mF = (sumAll - sumB).toDouble() / wF
            val diff = mB - mF
            val betweenVar = wB.toDouble() * wF.toDouble() * diff * diff
            if (betweenVar > maxVar) {
                maxVar = betweenVar
                bestT = t
            }
        }
        return bestT
    }
}
