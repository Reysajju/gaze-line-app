package com.gazeline.app.pipeline

import kotlin.math.max
import kotlin.math.min

/**
 * Scene-cut detection from a coarse luma histogram (32 bins) of a heavily down-sampled
 * frame. A cut is declared when the histogram intersection distance exceeds [threshold]
 * and at least [minGapSec] passed since the previous cut.
 */
class SceneCutDetector(private val threshold: Float = 0.45f, private val minGapSec: Double = 0.5) {
    private val prev = FloatArray(BINS)
    private var hasPrev = false
    private var lastCut = -1e9
    var scene = 0
        private set

    /** @param pixels ARGB pixels of a small (e.g. 64x36) thumbnail. @return true when a new scene starts here. */
    fun update(pixels: IntArray, t: Double): Boolean {
        val hist = histogram(pixels) ?: return false
        var cut = false
        if (hasPrev) {
            var inter = 0f
            for (i in 0 until BINS) inter += min(hist[i], prev[i])
            cut = (1f - inter) > threshold && (t - lastCut) >= minGapSec
        }
        if (cut) { scene++; lastCut = t }
        System.arraycopy(hist, 0, prev, 0, BINS)
        hasPrev = true
        return cut
    }

    /** Soft-binned (linear interpolation between neighbouring bins) normalised luma histogram. */
    private fun histogram(pixels: IntArray): FloatArray? {
        val hist = FloatArray(BINS)
        var n = 0
        for (p in pixels) {
            val l = ((p shr 16 and 255) * 299 + (p shr 8 and 255) * 587 + (p and 255) * 114) / 1000f
            val pos = l * (BINS - 1) / 255f
            val b0 = pos.toInt().coerceIn(0, BINS - 1)
            val f = pos - b0
            val b1 = (b0 + 1).coerceAtMost(BINS - 1)
            hist[b0] += 1f - f; hist[b1] += f
            n++
        }
        if (n == 0) return null
        val inv = 1f / n
        for (i in 0 until BINS) hist[i] *= inv
        return hist
    }

    fun distance(pixels: IntArray): Float {
        val hist = histogram(pixels) ?: return 0f
        if (!hasPrev) return 0f
        var inter = 0f
        for (i in 0 until BINS) inter += min(hist[i], prev[i])
        return 1f - inter
    }

    companion object { const val BINS = 32 }
}
