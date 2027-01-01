package com.gazeline.app.pipeline

import com.gazeline.app.data.DetectedObj

/**
 * Decides where a gaze line ends: on the first detected object the line crosses,
 * otherwise at the estimated target point; clipped at the frame edge when it leaves the frame.
 */
object ObjectSnap {
    class Result(val end: FloatArray, val label: String?, val clipped: Boolean)

    fun resolve(eyeL: FloatArray?, eyeR: FloatArray?, target: FloatArray, boxes: List<DetectedObj>, w: Float, h: Float): Result {
        val sx: Float; val sy: Float
        if (eyeL != null && eyeR != null) { sx = (eyeL[0] + eyeR[0]) / 2f; sy = (eyeL[1] + eyeR[1]) / 2f }
        else if (eyeL != null) { sx = eyeL[0]; sy = eyeL[1] }
        else if (eyeR != null) { sx = eyeR[0]; sy = eyeR[1] }
        else { sx = target[0]; sy = target[1] }

        var bestT = Float.MAX_VALUE
        var label: String? = null
        for (b in boxes) {
            val bw = b.right - b.left; val bh = b.bottom - b.top
            val padX = bw * 0.04f; val padY = bh * 0.04f
            val l = b.left - padX; val t = b.top - padY; val r = b.right + padX; val bt = b.bottom + padY
            if (sx in l..r && sy in t..bt) continue // the viewer's own body / face box
            val enter = segmentRectEntry(sx, sy, target[0], target[1], l, t, r, bt)
            if (enter != null && enter > 0.05f && enter < bestT) { bestT = enter; label = b.label }
        }
        var ex = if (label != null) sx + (target[0] - sx) * bestT else target[0]
        var ey = if (label != null) sy + (target[1] - sy) * bestT else target[1]

        val exit = segmentRectExit(sx, sy, ex, ey, 0f, 0f, w, h)
        var clipped = false
        if (exit != null && exit < 1f) {
            ex = sx + (ex - sx) * exit; ey = sy + (ey - sy) * exit
            clipped = true
        }
        return Result(floatArrayOf(ex, ey), label, clipped)
    }

    /** Liang-Barsky: fraction along the segment where it enters the rect, null if it never enters. */
    fun segmentRectEntry(x0: Float, y0: Float, x1: Float, y1: Float, l: Float, t: Float, r: Float, b: Float): Float? {
        val dx = x1 - x0; val dy = y1 - y0
        var tEnter = 0f; var tExit = 1f
        val p = floatArrayOf(-dx, dx, -dy, dy)
        val q = floatArrayOf(x0 - l, r - x0, y0 - t, b - y0)
        for (i in 0 until 4) {
            if (p[i] == 0f) { if (q[i] < 0) return null; continue }
            val tt = q[i] / p[i]
            if (p[i] < 0) { if (tt > tExit) return null; if (tt > tEnter) tEnter = tt }
            else { if (tt < tEnter) return null; if (tt < tExit) tExit = tt }
        }
        return tEnter.toFloat()
    }

    /** Fraction along the segment where it leaves the rect (1 if it stays inside), null if it starts outside. */
    fun segmentRectExit(x0: Float, y0: Float, x1: Float, y1: Float, l: Float, t: Float, r: Float, b: Float): Float? {
        val dx = x1 - x0; val dy = y1 - y0
        var tEnter = 0f; var tExit = 1f
        val p = floatArrayOf(-dx, dx, -dy, dy)
        val q = floatArrayOf(x0 - l, r - x0, y0 - t, b - y0)
        for (i in 0 until 4) {
            if (p[i] == 0f) { if (q[i] < 0) return null; continue }
            val tt = q[i] / p[i]
            if (p[i] < 0) { if (tt > tExit) return null; if (tt > tEnter) tEnter = tt }
            else { if (tt < tEnter) return null; if (tt < tExit) tExit = tt }
        }
        return tExit.toFloat()
    }
}
