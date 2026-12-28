package com.klein.pocketscanner.cv

import com.klein.pocketscanner.model.AspectRatioPreset
import com.klein.pocketscanner.model.NormalizedQuad
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Projective homography solver & Zhang-He metric aspect-ratio estimator
 * (recovers true physical paper proportions even under oblique camera tilt).
 */
object HomographyMath {

    private const val ISO_A4_PORTRAIT = 210.0 / 297.0
    private const val ISO_A4_LANDSCAPE = 297.0 / 210.0
    private const val ID_CARD_LANDSCAPE = 85.6 / 54.0
    private const val ID_CARD_PORTRAIT = 54.0 / 85.6

    fun computeDstToSrcHomography(
        dstWidth: Int,
        dstHeight: Int,
        quad: NormalizedQuad,
        srcWidth: Int,
        srcHeight: Int
    ): DoubleArray {
        val dw = max(1.0, (dstWidth - 1).toDouble())
        val dh = max(1.0, (dstHeight - 1).toDouble())
        val sw = max(1.0, (srcWidth - 1).toDouble())
        val sh = max(1.0, (srcHeight - 1).toDouble())

        val dstPts = arrayOf(
            doubleArrayOf(0.0, 0.0),
            doubleArrayOf(dw, 0.0),
            doubleArrayOf(dw, dh),
            doubleArrayOf(0.0, dh)
        )
        val srcPts = arrayOf(
            doubleArrayOf(quad.topLeft.x * sw, quad.topLeft.y * sh),
            doubleArrayOf(quad.topRight.x * sw, quad.topRight.y * sh),
            doubleArrayOf(quad.bottomRight.x * sw, quad.bottomRight.y * sh),
            doubleArrayOf(quad.bottomLeft.x * sw, quad.bottomLeft.y * sh)
        )
        return solveHomography(dstPts, srcPts)
    }

    fun solveHomography(fromPts: Array<DoubleArray>, toPts: Array<DoubleArray>): DoubleArray {
        require(fromPts.size == 4 && toPts.size == 4) { "Homography requires 4 point correspondences" }
        val a = Array(8) { DoubleArray(8) }
        val b = DoubleArray(8)

        for (i in 0 until 4) {
            val u = fromPts[i][0]
            val v = fromPts[i][1]
            val x = toPts[i][0]
            val y = toPts[i][1]

            val r1 = i * 2
            a[r1][0] = u; a[r1][1] = v; a[r1][2] = 1.0
            a[r1][6] = -u * x; a[r1][7] = -v * x
            b[r1] = x

            val r2 = r1 + 1
            a[r2][3] = u; a[r2][4] = v; a[r2][5] = 1.0
            a[r2][6] = -u * y; a[r2][7] = -v * y
            b[r2] = y
        }

        val h8 = solveLinearSystem8x8(a, b)
        return doubleArrayOf(
            h8[0], h8[1], h8[2],
            h8[3], h8[4], h8[5],
            h8[6], h8[7], 1.0
        )
    }

    fun mapPoint(h: DoubleArray, u: Double, v: Double): Pair<Double, Double> {
        val denom = h[6] * u + h[7] * v + h[8]
        val safeDenom = if (abs(denom) < 1e-12) 1e-12 else denom
        val x = (h[0] * u + h[1] * v + h[2]) / safeDenom
        val y = (h[3] * u + h[4] * v + h[5]) / safeDenom
        return x to y
    }

    /**
     * Recovers true physical width/height ratio using Zhang & He's projective whiteboard rectification
     * (Microsoft Lens method), compensating for camera perspective foreshortening, with gentle snapping
     * when very close to standard ISO A4 or ID-1 card proportions.
     */
    fun estimatePhysicalAspectRatio(
        quad: NormalizedQuad,
        srcWidth: Int,
        srcHeight: Int
    ): Double {
        val m1 = doubleArrayOf(quad.topLeft.x * srcWidth.toDouble(), quad.topLeft.y * srcHeight.toDouble(), 1.0)
        val m2 = doubleArrayOf(quad.topRight.x * srcWidth.toDouble(), quad.topRight.y * srcHeight.toDouble(), 1.0)
        val m3 = doubleArrayOf(quad.bottomLeft.x * srcWidth.toDouble(), quad.bottomLeft.y * srcHeight.toDouble(), 1.0)
        val m4 = doubleArrayOf(quad.bottomRight.x * srcWidth.toDouble(), quad.bottomRight.y * srcHeight.toDouble(), 1.0)

        val topW = hypot(m2[0] - m1[0], m2[1] - m1[1])
        val bottomW = hypot(m4[0] - m3[0], m4[1] - m3[1])
        val leftH = hypot(m3[0] - m1[0], m3[1] - m1[1])
        val rightH = hypot(m4[0] - m2[0], m4[1] - m2[1])
        val euclideanRatio = ((topW + bottomW) * 0.5) / ((leftH + rightH) * 0.5).coerceAtLeast(1.0)

        // Camera intrinsics approximation (typical smartphone ~26mm equiv -> f ~ 0.92 * maxSide)
        val u0 = srcWidth * 0.5
        val v0 = srcHeight * 0.5
        val f = max(srcWidth, srcHeight) * 0.92

        val denomK2 = dot3(cross3(m2, m4), m3)
        val denomK3 = dot3(cross3(m3, m4), m2)
        if (abs(denomK2) < 1e-6 || abs(denomK3) < 1e-6) {
            return snapNearStandardRatio(euclideanRatio)
        }

        val num = dot3(cross3(m1, m4), m3)
        val num3 = dot3(cross3(m1, m4), m2)
        val k2 = num / denomK2
        val k3 = num3 / denomK3

        if (k2 <= 0.15 || k2 >= 6.5 || k3 <= 0.15 || k3 >= 6.5) {
            return snapNearStandardRatio(euclideanRatio)
        }

        val c1 = doubleArrayOf(m1[0] - u0, m1[1] - v0, f)
        val c2 = doubleArrayOf(m2[0] - u0, m2[1] - v0, f)
        val c3 = doubleArrayOf(m3[0] - u0, m3[1] - v0, f)

        val n2x = k2 * c2[0] - c1[0]
        val n2y = k2 * c2[1] - c1[1]
        val n2z = k2 * c2[2] - c1[2]

        val n3x = k3 * c3[0] - c1[0]
        val n3y = k3 * c3[1] - c1[1]
        val n3z = k3 * c3[2] - c1[2]

        val norm2Sq = n2x * n2x + n2y * n2y + n2z * n2z
        val norm3Sq = n3x * n3x + n3y * n3y + n3z * n3z
        if (norm2Sq <= 1e-6 || norm3Sq <= 1e-6) {
            return snapNearStandardRatio(euclideanRatio)
        }

        val metricRatio = sqrt(norm2Sq / norm3Sq)
        // Blend 80% metric + 20% Euclidean and guard against wild focal divergence
        val safeRatio = if (metricRatio / euclideanRatio in 0.62..1.62) {
            metricRatio * 0.82 + euclideanRatio * 0.18
        } else {
            euclideanRatio
        }
        return snapNearStandardRatio(safeRatio)
    }

    /**
     * Estimates target rectified dimensions preserving true perspective-recovered proportions.
     */
    fun estimateTargetSize(
        quad: NormalizedQuad,
        srcWidth: Int,
        srcHeight: Int,
        maxDimension: Int = 2400,
        forcedAspectRatio: Float? = null,
        aspectPreset: AspectRatioPreset = AspectRatioPreset.AUTO_TRUE
    ): Pair<Int, Int> {
        val tlX = quad.topLeft.x * srcWidth
        val tlY = quad.topLeft.y * srcHeight
        val trX = quad.topRight.x * srcWidth
        val trY = quad.topRight.y * srcHeight
        val brX = quad.bottomRight.x * srcWidth
        val brY = quad.bottomRight.y * srcHeight
        val blX = quad.bottomLeft.x * srcWidth
        val blY = quad.bottomLeft.y * srcHeight

        val topW = hypot((trX - tlX).toDouble(), (trY - tlY).toDouble())
        val bottomW = hypot((brX - blX).toDouble(), (brY - blY).toDouble())
        val leftH = hypot((blX - tlX).toDouble(), (blY - tlY).toDouble())
        val rightH = hypot((brX - trX).toDouble(), (brY - trY).toDouble())

        val baseMaxEdge = max(max(topW, bottomW), max(leftH, rightH)).coerceAtLeast(64.0)
        val isNaturalLandscape = max(topW, bottomW) >= max(leftH, rightH)

        val targetRatio: Double = when {
            forcedAspectRatio != null && forcedAspectRatio > 0f -> forcedAspectRatio.toDouble()
            aspectPreset.portraitRatioWidthOverHeight != null -> {
                val r = aspectPreset.portraitRatioWidthOverHeight.toDouble()
                val minR = if (r < 1.0) r else 1.0 / r
                val maxR = if (r > 1.0) r else 1.0 / r
                if (isNaturalLandscape) maxR else minR
            }
            else -> estimatePhysicalAspectRatio(quad, srcWidth, srcHeight)
        }

        var rawW: Double
        var rawH: Double
        if (targetRatio >= 1.0) {
            rawW = baseMaxEdge
            rawH = baseMaxEdge / targetRatio
        } else {
            rawH = baseMaxEdge
            rawW = baseMaxEdge * targetRatio
        }

        val maxSide = max(rawW, rawH)
        if (maxSide > maxDimension) {
            val scale = maxDimension.toDouble() / maxSide
            rawW *= scale
            rawH *= scale
        }

        return rawW.roundToInt().coerceAtLeast(64) to rawH.roundToInt().coerceAtLeast(64)
    }

    private fun snapNearStandardRatio(ratio: Double): Double {
        val standards = doubleArrayOf(ISO_A4_PORTRAIT, ISO_A4_LANDSCAPE, ID_CARD_LANDSCAPE, ID_CARD_PORTRAIT)
        for (std in standards) {
            val relDiff = abs(ratio - std) / std
            if (relDiff < 0.042) {
                // Soft magnetic pull toward standard ISO ratio
                return std * 0.75 + ratio * 0.25
            }
        }
        return ratio
    }

    private fun cross3(a: DoubleArray, b: DoubleArray): DoubleArray = doubleArrayOf(
        a[1] * b[2] - a[2] * b[1],
        a[2] * b[0] - a[0] * b[2],
        a[0] * b[1] - a[1] * b[0]
    )

    private fun dot3(a: DoubleArray, b: DoubleArray): Double =
        a[0] * b[0] + a[1] * b[1] + a[2] * b[2]

    private fun solveLinearSystem8x8(a: Array<DoubleArray>, b: DoubleArray): DoubleArray {
        val n = 8
        for (col in 0 until n) {
            var pivotRow = col
            var maxVal = abs(a[col][col])
            for (row in col + 1 until n) {
                val candidate = abs(a[row][col])
                if (candidate > maxVal) {
                    maxVal = candidate
                    pivotRow = row
                }
            }
            if (pivotRow != col) {
                val tmpRow = a[col]
                a[col] = a[pivotRow]
                a[pivotRow] = tmpRow
                val tmpB = b[col]
                b[col] = b[pivotRow]
                b[pivotRow] = tmpB
            }

            val pivot = if (abs(a[col][col]) < 1e-12) 1e-12 else a[col][col]
            for (row in col + 1 until n) {
                val factor = a[row][col] / pivot
                if (factor == 0.0) continue
                for (k in col until n) {
                    a[row][k] -= factor * a[col][k]
                }
                b[row] -= factor * b[col]
            }
        }

        val x = DoubleArray(n)
        for (row in n - 1 downTo 0) {
            var sum = b[row]
            for (col in row + 1 until n) {
                sum -= a[row][col] * x[col]
            }
            val diag = if (abs(a[row][row]) < 1e-12) 1e-12 else a[row][row]
            x[row] = sum / diag
        }
        return x
    }
}
