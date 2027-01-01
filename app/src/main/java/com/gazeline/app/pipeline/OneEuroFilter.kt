package com.gazeline.app.pipeline

import kotlin.math.PI

/** One Euro filter for a scalar signal (Casiez et al. 2012). Time in seconds. */
class OneEuroFilter(private val minCutoff: Double, private val beta: Double, private val dCutoff: Double) {
    private var xPrev = 0.0
    private var dxPrev = 0.0
    private var started = false

    fun filter(x: Double, t: Double, dt: Double): Double {
        if (!started) { xPrev = x; dxPrev = 0.0; started = true; return x }
        val d = if (dt <= 0.0) 1e-3 else dt
        val dx = (x - xPrev) / d
        val dxHat = lowpass(dx, dxPrev, alpha(d, dCutoff))
        val cutoff = minCutoff + beta * kotlin.math.abs(dxHat)
        val xHat = lowpass(x, xPrev, alpha(d, cutoff))
        xPrev = xHat; dxPrev = dxHat
        return xHat
    }

    fun reset() { started = false }

    private fun alpha(dt: Double, cutoff: Double): Double {
        val tau = 1.0 / (2 * PI * cutoff)
        return 1.0 / (1.0 + tau / dt)
    }

    private fun lowpass(x: Double, prev: Double, a: Double) = a * x + (1 - a) * prev
}

/** Two One Euro filters bundled for (x, y) points. */
class OneEuroFilter2(minCutoff: Double, beta: Double, dCutoff: Double) {
    private val fx = OneEuroFilter(minCutoff, beta, dCutoff)
    private val fy = OneEuroFilter(minCutoff, beta, dCutoff)
    private var tPrev = Double.NaN

    fun filter(x: Float, y: Float, t: Double): FloatArray {
        val dt = if (tPrev.isNaN()) 1.0 / 30 else (t - tPrev).let { if (it <= 0) 1.0 / 30 else it }
        tPrev = t
        return floatArrayOf(fx.filter(x.toDouble(), t, dt).toFloat(), fy.filter(y.toDouble(), t, dt).toFloat())
    }

    fun reset() { fx.reset(); fy.reset(); tPrev = Double.NaN }
}
