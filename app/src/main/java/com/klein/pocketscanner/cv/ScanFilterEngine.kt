package com.klein.pocketscanner.cv

import android.graphics.Bitmap
import android.graphics.Matrix
import com.klein.pocketscanner.model.AspectRatioPreset
import com.klein.pocketscanner.model.NormalizedQuad
import com.klein.pocketscanner.model.ScanFilterType
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Commercial-grade soft document enhancement & perspective rectification engine (v1.1.0):
 * - Bicubic perspective warp (OpenCV INTER_CUBIC) with metric aspect-ratio recovery
 * - Halo-free morphological illumination field (dilate + median + Gaussian envelope so thick text,
 *   logos, stamps, and ID card portraits NEVER suffer from white-halo ringing!)
 * - Soft-knee continuous tone curves (eliminates harsh blinding white clipping & jagged black pixels)
 * - Auto White-Balance ID Card Natural mode (preserves anti-counterfeit guilloche security patterns)
 * - Smooth 0%..100% filterStrength blending
 */
object ScanFilterEngine {

    fun processScan(
        source: Bitmap,
        quad: NormalizedQuad,
        rotationDegrees: Int = 0,
        filter: ScanFilterType = ScanFilterType.SOFT_ENHANCE,
        filterStrength: Float = filter.defaultStrength,
        aspectPreset: AspectRatioPreset = AspectRatioPreset.AUTO_TRUE,
        contrastBoost: Float = 1.0f,
        brightnessOffset: Float = 0.0f,
        maxOutputDimension: Int = 2400,
        forcedAspectRatio: Float? = null
    ): Bitmap {
        val rotatedSource = rotateBitmapIfNeeded(source, rotationDegrees)
        val warped = warpPerspective(
            source = rotatedSource,
            quad = quad,
            maxDimension = maxOutputDimension,
            forcedAspectRatio = forcedAspectRatio,
            aspectPreset = aspectPreset
        )
        if (rotatedSource !== source) {
            rotatedSource.recycle()
        }

        val filtered = applyFilter(
            bitmap = warped,
            filter = filter,
            filterStrength = filterStrength,
            contrastBoost = contrastBoost,
            brightnessOffset = brightnessOffset
        )
        if (filtered !== warped) {
            warped.recycle()
        }
        return filtered
    }

    fun rotateBitmapIfNeeded(source: Bitmap, degrees: Int): Bitmap {
        val norm = ((degrees % 360) + 360) % 360
        if (norm == 0) return source
        val matrix = Matrix().apply { postRotate(norm.toFloat()) }
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    }

    fun warpPerspective(
        source: Bitmap,
        quad: NormalizedQuad,
        maxDimension: Int = 2400,
        forcedAspectRatio: Float? = null,
        aspectPreset: AspectRatioPreset = AspectRatioPreset.AUTO_TRUE
    ): Bitmap {
        val srcW = source.width
        val srcH = source.height
        val (dstW, dstH) = HomographyMath.estimateTargetSize(
            quad = quad,
            srcWidth = srcW,
            srcHeight = srcH,
            maxDimension = maxDimension,
            forcedAspectRatio = forcedAspectRatio,
            aspectPreset = aspectPreset
        )

        if (OpenCvBridge.ensureInitialized()) {
            val srcMat = Mat()
            val dstMat = Mat()
            var transform: Mat? = null
            val srcPts = MatOfPoint2f(
                Point((quad.topLeft.x * (srcW - 1)).toDouble(), (quad.topLeft.y * (srcH - 1)).toDouble()),
                Point((quad.topRight.x * (srcW - 1)).toDouble(), (quad.topRight.y * (srcH - 1)).toDouble()),
                Point((quad.bottomRight.x * (srcW - 1)).toDouble(), (quad.bottomRight.y * (srcH - 1)).toDouble()),
                Point((quad.bottomLeft.x * (srcW - 1)).toDouble(), (quad.bottomLeft.y * (srcH - 1)).toDouble())
            )
            val dstPts = MatOfPoint2f(
                Point(0.0, 0.0),
                Point((dstW - 1).toDouble(), 0.0),
                Point((dstW - 1).toDouble(), (dstH - 1).toDouble()),
                Point(0.0, (dstH - 1).toDouble())
            )
            try {
                Utils.bitmapToMat(source, srcMat)
                transform = Imgproc.getPerspectiveTransform(srcPts, dstPts)
                Imgproc.warpPerspective(
                    srcMat,
                    dstMat,
                    transform,
                    Size(dstW.toDouble(), dstH.toDouble()),
                    Imgproc.INTER_CUBIC,
                    Core.BORDER_REPLICATE
                )
                val out = Bitmap.createBitmap(dstW, dstH, Bitmap.Config.ARGB_8888)
                Utils.matToBitmap(dstMat, out)
                return out
            } catch (_: Throwable) {
                // Fall through to pure Kotlin bilinear warp
            } finally {
                srcMat.release()
                dstMat.release()
                transform?.release()
                srcPts.release()
                dstPts.release()
            }
        }

        // Pure Kotlin fallback warp
        val h = HomographyMath.computeDstToSrcHomography(dstW, dstH, quad, srcW, srcH)
        val srcPixels = IntArray(srcW * srcH)
        source.getPixels(srcPixels, 0, srcW, 0, 0, srcW, srcH)
        val dstPixels = IntArray(dstW * dstH)

        val maxX = srcW - 1
        val maxY = srcH - 1
        val h0 = h[0]; val h1 = h[1]; val h2 = h[2]
        val h3 = h[3]; val h4 = h[4]; val h5 = h[5]
        val h6 = h[6]; val h7 = h[7]; val h8 = h[8]

        for (v in 0 until dstH) {
            val vd = v.toDouble()
            val baseX = h1 * vd + h2
            val baseY = h4 * vd + h5
            val baseW = h7 * vd + h8
            val rowOffset = v * dstW

            for (u in 0 until dstW) {
                val ud = u.toDouble()
                val denom = h6 * ud + baseW
                val invDenom = if (denom > -1e-12 && denom < 1e-12) 1e12 else 1.0 / denom
                val sx = ((h0 * ud + baseX) * invDenom).coerceIn(0.0, maxX.toDouble())
                val sy = ((h3 * ud + baseY) * invDenom).coerceIn(0.0, maxY.toDouble())

                val x0 = sx.toInt().coerceIn(0, maxX)
                val y0 = sy.toInt().coerceIn(0, maxY)
                val x1 = min(maxX, x0 + 1)
                val y1 = min(maxY, y0 + 1)

                val fx = (sx - x0).toFloat()
                val fy = (sy - y0).toFloat()
                val w00 = (1f - fx) * (1f - fy)
                val w10 = fx * (1f - fy)
                val w01 = (1f - fx) * fy
                val w11 = fx * fy

                val c00 = srcPixels[y0 * srcW + x0]
                val c10 = srcPixels[y0 * srcW + x1]
                val c01 = srcPixels[y1 * srcW + x0]
                val c11 = srcPixels[y1 * srcW + x1]

                val r = (
                    ((c00 shr 16) and 0xFF) * w00 +
                    ((c10 shr 16) and 0xFF) * w10 +
                    ((c01 shr 16) and 0xFF) * w01 +
                    ((c11 shr 16) and 0xFF) * w11
                ).roundToInt().coerceIn(0, 255)
                val g = (
                    ((c00 shr 8) and 0xFF) * w00 +
                    ((c10 shr 8) and 0xFF) * w10 +
                    ((c01 shr 8) and 0xFF) * w01 +
                    ((c11 shr 8) and 0xFF) * w11
                ).roundToInt().coerceIn(0, 255)
                val b = (
                    (c00 and 0xFF) * w00 +
                    (c10 and 0xFF) * w10 +
                    (c01 and 0xFF) * w01 +
                    (c11 and 0xFF) * w11
                ).roundToInt().coerceIn(0, 255)

                dstPixels[rowOffset + u] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }

        val out = Bitmap.createBitmap(dstW, dstH, Bitmap.Config.ARGB_8888)
        out.setPixels(dstPixels, 0, dstW, 0, 0, dstW, dstH)
        return out
    }

    fun applyFilter(
        bitmap: Bitmap,
        filter: ScanFilterType,
        filterStrength: Float = filter.defaultStrength,
        contrastBoost: Float = 1.0f,
        brightnessOffset: Float = 0.0f
    ): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)

        // Precompute OpenCV morphological halo-free illumination map if OpenCV is loaded
        val openCvIllum = if (filter != ScanFilterType.ORIGINAL && OpenCvBridge.ensureInitialized()) {
            computeMorphologicalIlluminationOpenCv(bitmap)
        } else {
            null
        }

        applyFilterInPlace(
            pixels = pixels,
            width = w,
            height = h,
            filter = filter,
            filterStrength = filterStrength,
            contrastBoost = contrastBoost,
            brightnessOffset = brightnessOffset,
            precomputedIllumination = openCvIllum
        )

        val result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        result.setPixels(pixels, 0, w, 0, 0, w, h)
        return result
    }

    /**
     * OpenCV native morphological background illumination estimator:
     * Downscales 4x -> Elliptical Dilate (erases dark ink & portraits completely so they don't pull down
     * background estimates!) -> Median Blur -> Wide Gaussian Blur -> Smooth Cubic Upsample.
     */
    private fun computeMorphologicalIlluminationOpenCv(bitmap: Bitmap): ByteArray? {
        val w = bitmap.width
        val h = bitmap.height
        val smallW = (w / 4).coerceAtLeast(32)
        val smallH = (h / 4).coerceAtLeast(32)

        val rgba = Mat()
        val gray = Mat()
        val smallGray = Mat()
        val dilated = Mat()
        val smoothed = Mat()
        val fullIllum = Mat()
        val kernelSize = (max(smallW, smallH) / 14).coerceIn(13, 35) or 1
        val kernel = Imgproc.getStructuringElement(
            Imgproc.MORPH_ELLIPSE,
            Size(kernelSize.toDouble(), kernelSize.toDouble())
        )

        return try {
            Utils.bitmapToMat(bitmap, rgba)
            Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY)
            Imgproc.resize(gray, smallGray, Size(smallW.toDouble(), smallH.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
            Imgproc.dilate(smallGray, dilated, kernel)
            Imgproc.medianBlur(dilated, smoothed, 9)
            val gaussK = ((kernelSize * 2) or 1).coerceAtMost(51).toDouble()
            Imgproc.GaussianBlur(smoothed, smoothed, Size(gaussK, gaussK), 0.0)
            Imgproc.resize(smoothed, fullIllum, Size(w.toDouble(), h.toDouble()), 0.0, 0.0, Imgproc.INTER_CUBIC)
            val out = ByteArray(w * h)
            fullIllum.get(0, 0, out)
            out
        } catch (_: Throwable) {
            null
        } finally {
            kernel.release()
            rgba.release()
            gray.release()
            smallGray.release()
            dilated.release()
            smoothed.release()
            fullIllum.release()
        }
    }

    /**
     * Pure pixel processor supporting both OpenCV morphological illumination map and JVM morphological fallback.
     */
    fun applyFilterInPlace(
        pixels: IntArray,
        width: Int,
        height: Int,
        filter: ScanFilterType,
        filterStrength: Float = filter.defaultStrength,
        contrastBoost: Float = 1.0f,
        brightnessOffset: Float = 0.0f,
        precomputedIllumination: ByteArray? = null
    ) {
        val strength = filterStrength.coerceIn(0f, 1f)
        val hasToneTweak = contrastBoost != 1.0f || brightnessOffset != 0.0f
        if ((filter == ScanFilterType.ORIGINAL || strength <= 0.005f) && !hasToneTweak) return

        val brightAdd = (brightnessOffset * 255f).roundToInt()
        val contrast = contrastBoost.coerceIn(0.65f, 1.65f)

        if (filter == ScanFilterType.ORIGINAL || strength <= 0.005f) {
            for (i in pixels.indices) {
                val c = pixels[i]
                val r = adjustTone((c shr 16) and 0xFF, contrast, brightAdd)
                val g = adjustTone((c shr 8) and 0xFF, contrast, brightAdd)
                val b = adjustTone(c and 0xFF, contrast, brightAdd)
                pixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
            return
        }

        val luma = IntArray(width * height)
        for (i in pixels.indices) {
            val c = pixels[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            luma[i] = (r * 77 + g * 150 + b * 29) shr 8
        }

        // Halo-free background illumination map (either OpenCV morphological envelope or dilated-grid envelope)
        val bgIllum: IntArray = if (precomputedIllumination != null && precomputedIllumination.size == width * height) {
            IntArray(width * height) { idx -> (precomputedIllumination[idx].toInt() and 0xFF).coerceAtLeast(44) }
        } else {
            computePureKotlinMorphIllumination(luma, width, height)
        }

        // For ID_NATURAL: compute 92nd-percentile white-patch channel gains for gentle auto white balance
        var wbGainR = 1.0f
        var wbGainG = 1.0f
        var wbGainB = 1.0f
        if (filter == ScanFilterType.ID_NATURAL || filter == ScanFilterType.SOFT_ENHANCE) {
            val gains = estimateSoftWhiteBalanceGains(pixels)
            val wbWeight = if (filter == ScanFilterType.ID_NATURAL) 0.78f else 0.45f
            wbGainR = 1f + (gains[0] - 1f) * wbWeight
            wbGainG = 1f + (gains[1] - 1f) * wbWeight
            wbGainB = 1f + (gains[2] - 1f) * wbWeight
        }

        // Soft-knee LUTs for 0..255 normalized reflectance -> natural output luminance
        val softEnhanceLut = IntArray(256) { v ->
            val x = v / 255.0
            // Soft S-curve with gentle paper roll-off to warm-clean 252 (no harsh posterization!)
            val mapped = when {
                x <= 0.18 -> (x * 0.78 + 0.015) * 255.0
                x >= 0.85 -> {
                    val t = ((x - 0.85) / 0.15).coerceIn(0.0, 1.0)
                    val ease = 1.0 - (1.0 - t) * (1.0 - t)
                    226.0 + ease * (252.0 - 226.0)
                }
                else -> {
                    val t = (x - 0.18) / (0.85 - 0.18)
                    val smooth = t * (0.88 + 0.12 * t * (3.0 - 2.0 * t))
                    39.6 + smooth * (226.0 - 39.6)
                }
            }
            mapped.roundToInt().coerceIn(0, 255)
        }

        val vividLut = IntArray(256) { v ->
            val x = v / 255.0
            val mapped = when {
                x <= 0.20 -> (x * 0.65) * 255.0
                x >= 0.83 -> {
                    val t = ((x - 0.83) / 0.17).coerceIn(0.0, 1.0)
                    val ease = 1.0 - (1.0 - t).pow(2.4)
                    228.0 + ease * (255.0 - 228.0)
                }
                else -> {
                    val t = (x - 0.20) / (0.83 - 0.20)
                    val smooth = t * t * (3.0 - 2.0 * t)
                    33.0 + smooth * (228.0 - 33.0)
                }
            }
            mapped.roundToInt().coerceIn(0, 255)
        }

        // Smooth continuous sigmoid LUT for anti-aliased ink-saver B&W (never jagged 1-bit!)
        val softBwLut = IntArray(256) { v ->
            val x = v / 255.0
            val center = 0.74
            val slope = 12.5
            val sig = 1.0 / (1.0 + exp(-slope * (x - center)))
            // Normalize endpoints so 0 -> ~10 (rich print black) and 1 -> 255 (clean white)
            val s0 = 1.0 / (1.0 + exp(-slope * (0.0 - center)))
            val s1 = 1.0 / (1.0 + exp(-slope * (1.0 - center)))
            val norm = ((sig - s0) / (s1 - s0)).coerceIn(0.0, 1.0)
            (8.0 + norm * 247.0).roundToInt().coerceIn(0, 255)
        }

        val invStrength = 1.0f - strength

        for (idx in pixels.indices) {
            val c = pixels[idx]
            val origR = (c shr 16) and 0xFF
            val origG = (c shr 8) and 0xFF
            val origB = c and 0xFF
            val lum = luma[idx]
            val bg = max(bgIllum[idx], lum).coerceAtLeast(48)
            val refl255 = ((lum * 255) / bg).coerceIn(0, 255)

            var filtR: Int
            var filtG: Int
            var filtB: Int

            when (filter) {
                ScanFilterType.SOFT_ENHANCE -> {
                    val targetLum = softEnhanceLut[refl255]
                    val wbR = (origR * wbGainR).coerceIn(0f, 255f)
                    val wbG = (origG * wbGainG).coerceIn(0f, 255f)
                    val wbB = (origB * wbGainB).coerceIn(0f, 255f)
                    val wbLum = (wbR * 0.299f + wbG * 0.587f + wbB * 0.114f).coerceAtLeast(4f)
                    val ratio = targetLum.toFloat() / wbLum
                    // Soft chroma damping near pure paper highlights so shadows don't leave color tint
                    val paperChromaDamp = if (refl255 > 215) 1f - ((refl255 - 215) / 55f).coerceIn(0f, 0.7f) else 1.06f
                    filtR = (targetLum + (wbR - wbLum) * ratio * paperChromaDamp).roundToInt().coerceIn(0, 255)
                    filtG = (targetLum + (wbG - wbLum) * ratio * paperChromaDamp).roundToInt().coerceIn(0, 255)
                    filtB = (targetLum + (wbB - wbLum) * ratio * paperChromaDamp).roundToInt().coerceIn(0, 255)
                }

                ScanFilterType.ENHANCE -> {
                    val targetLum = vividLut[refl255]
                    val safeLum = lum.coerceAtLeast(4).toFloat()
                    val ratio = targetLum.toFloat() / safeLum
                    val chromaBoost = if (refl255 > 220) 0.45f else 1.16f
                    filtR = (targetLum + (origR - lum) * ratio * chromaBoost).roundToInt().coerceIn(0, 255)
                    filtG = (targetLum + (origG - lum) * ratio * chromaBoost).roundToInt().coerceIn(0, 255)
                    filtB = (targetLum + (origB - lum) * ratio * chromaBoost).roundToInt().coerceIn(0, 255)
                }

                ScanFilterType.ID_NATURAL -> {
                    // Gentle auto white balance + mild 35% illumination leveling + soft gamma lift (preserves ID guilloche!)
                    val wbR = (origR * wbGainR).coerceIn(0f, 255f)
                    val wbG = (origG * wbGainG).coerceIn(0f, 255f)
                    val wbB = (origB * wbGainB).coerceIn(0f, 255f)
                    val wbLum = (wbR * 0.299f + wbG * 0.587f + wbB * 0.114f).coerceAtLeast(4f)
                    val gentleLevel = wbLum * 0.65f + refl255 * 0.35f
                    val liftedLum = (255.0 * (gentleLevel / 255.0).pow(0.88)).toFloat().coerceIn(0f, 253f)
                    val scale = liftedLum / wbLum
                    filtR = (wbR * scale).roundToInt().coerceIn(0, 255)
                    filtG = (wbG * scale).roundToInt().coerceIn(0, 255)
                    filtB = (wbB * scale).roundToInt().coerceIn(0, 255)
                }

                ScanFilterType.BLACK_WHITE -> {
                    val bw = softBwLut[refl255]
                    filtR = bw; filtG = bw; filtB = bw
                }

                ScanFilterType.GRAYSCALE -> {
                    val graySoft = (softEnhanceLut[refl255] * 72 + lum * 28) / 100
                    filtR = graySoft; filtG = graySoft; filtB = graySoft
                }

                ScanFilterType.ORIGINAL -> {
                    filtR = origR; filtG = origG; filtB = origB
                }
            }

            // Smooth blend between original warped color and filtered color according to filterStrength
            val blendR = (filtR * strength + origR * invStrength).roundToInt()
            val blendG = (filtG * strength + origG * invStrength).roundToInt()
            val blendB = (filtB * strength + origB * invStrength).roundToInt()

            val outR = adjustTone(blendR, contrast, brightAdd)
            val outG = adjustTone(blendG, contrast, brightAdd)
            val outB = adjustTone(blendB, contrast, brightAdd)

            pixels[idx] = (0xFF shl 24) or (outR shl 16) or (outG shl 8) or outB
        }
    }

    /**
     * Pure-Kotlin block-max (morphological dilation) + bilinear smoothed illumination estimator
     * so even without native OpenCV (e.g. JVM tests), text never creates dark halo dips!
     */
    private fun computePureKotlinMorphIllumination(luma: IntArray, width: Int, height: Int): IntArray {
        val cell = max(8, max(width, height) / 28)
        val gw = (width + cell - 1) / cell
        val gh = (height + cell - 1) / cell
        val gridMax = IntArray(gw * gh)

        for (gy in 0 until gh) {
            val y0 = gy * cell
            val y1 = min(height, y0 + cell)
            for (gx in 0 until gw) {
                val x0 = gx * cell
                val x1 = min(width, x0 + cell)
                var localMax = 48
                for (y in y0 until y1) {
                    val row = y * width
                    for (x in x0 until x1) {
                        val v = luma[row + x]
                        if (v > localMax) localMax = v
                    }
                }
                gridMax[gy * gw + gx] = localMax
            }
        }

        // 3x3 max dilation + 3x3 Gaussian-weighted box blur on coarse grid
        val dilatedGrid = IntArray(gw * gh)
        for (gy in 0 until gh) {
            for (gx in 0 until gw) {
                var m = 48
                for (dy in -1..1) {
                    val yy = (gy + dy).coerceIn(0, gh - 1)
                    for (dx in -1..1) {
                        val xx = (gx + dx).coerceIn(0, gw - 1)
                        val v = gridMax[yy * gw + xx]
                        if (v > m) m = v
                    }
                }
                dilatedGrid[gy * gw + gx] = m
            }
        }

        val smoothGrid = IntArray(gw * gh)
        for (gy in 0 until gh) {
            for (gx in 0 until gw) {
                var sum = 0
                var wSum = 0
                for (dy in -1..1) {
                    val yy = (gy + dy).coerceIn(0, gh - 1)
                    for (dx in -1..1) {
                        val xx = (gx + dx).coerceIn(0, gw - 1)
                        val wt = if (dx == 0 && dy == 0) 4 else if (dx == 0 || dy == 0) 2 else 1
                        sum += dilatedGrid[yy * gw + xx] * wt
                        wSum += wt
                    }
                }
                smoothGrid[gy * gw + gx] = sum / wSum
            }
        }

        // Bilinearly interpolate coarse illumination grid back to full resolution
        val full = IntArray(width * height)
        for (y in 0 until height) {
            val fy = ((y + 0.5f) / cell - 0.5f).coerceIn(0f, (gh - 1).toFloat())
            val gy0 = fy.toInt().coerceIn(0, gh - 1)
            val gy1 = min(gh - 1, gy0 + 1)
            val ty = fy - gy0
            val rowOff = y * width

            for (x in 0 until width) {
                val fx = ((x + 0.5f) / cell - 0.5f).coerceIn(0f, (gw - 1).toFloat())
                val gx0 = fx.toInt().coerceIn(0, gw - 1)
                val gx1 = min(gw - 1, gx0 + 1)
                val tx = fx - gx0

                val v00 = smoothGrid[gy0 * gw + gx0]
                val v10 = smoothGrid[gy0 * gw + gx1]
                val v01 = smoothGrid[gy1 * gw + gx0]
                val v11 = smoothGrid[gy1 * gw + gx1]

                val top = v00 + (v10 - v00) * tx
                val bot = v01 + (v11 - v01) * tx
                full[rowOff + x] = (top + (bot - top) * ty).roundToInt().coerceAtLeast(48)
            }
        }
        return full
    }

    private fun estimateSoftWhiteBalanceGains(pixels: IntArray): FloatArray {
        val step = max(1, pixels.size / 4000)
        var sumR = 0L
        var sumG = 0L
        var sumB = 0L
        var count = 0
        for (i in pixels.indices step step) {
            val c = pixels[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            val maxC = max(r, max(g, b))
            val minC = min(r, min(g, b))
            // Sample bright neutral-ish paper/card background pixels (avoid saturated stamps or dark ink)
            if (maxC in 135..250 && (maxC - minC) < 48) {
                sumR += r
                sumG += g
                sumB += b
                count++
            }
        }
        if (count < 25) return floatArrayOf(1f, 1f, 1f)
        val meanR = sumR.toFloat() / count
        val meanG = sumG.toFloat() / count
        val meanB = sumB.toFloat() / count
        val avg = (meanR + meanG + meanB) / 3f
        return floatArrayOf(
            (avg / meanR.coerceAtLeast(1f)).coerceIn(0.86f, 1.16f),
            (avg / meanG.coerceAtLeast(1f)).coerceIn(0.86f, 1.16f),
            (avg / meanB.coerceAtLeast(1f)).coerceIn(0.86f, 1.16f)
        )
    }

    private fun adjustTone(value: Int, contrast: Float, brightAdd: Int): Int {
        val v = ((value - 128) * contrast + 128f + brightAdd).roundToInt()
        return v.coerceIn(0, 255)
    }
}
