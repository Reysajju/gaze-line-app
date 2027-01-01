package com.gazeline.app.render

import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import com.gazeline.app.data.FrameData
import com.gazeline.app.pipeline.PersonColors
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Per-person display settings (toggled/coloured from the UI). */
data class PersonStyle(val visible: Boolean = true, val color: Int = 0) {
    fun colorOr(id: Int): Int = if (color == 0) PersonColors.colorFor(id) else color
}

/**
 * Draws the overlay. Pure Canvas code shared by the player (hardware canvas) and the
 * exporter (software canvas). All sizes scale with the video height.
 */
class GazeRenderer {
    data class Toggles(val eyes: Boolean = true, val lines: Boolean = true, val boxes: Boolean = false)

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
    }
    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
    }
    private val dotFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Color.WHITE }
    private val dotRing = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val knobPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2f; color = 0x99FFFFFF.toInt()
    }
    private val labelBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = 0xCC0B1220.toInt() }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val captionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xB3FFFFFF.toInt() }

    /**
     * @param dst rectangle of the canvas where the video frame is shown (letterboxed).
     * @param caption draw the "Estimated gaze" disclaimer (used for export).
     */
    fun draw(
        canvas: Canvas, frame: FrameData?, videoW: Float, videoH: Float, dst: RectF,
        toggles: Toggles, styles: Map<Int, PersonStyle>, animTimeSec: Float, caption: Boolean,
    ) {
        val s = dst.width() / videoW
        val u = videoH * s
        if (u <= 0f) return
        if (caption) {
            captionPaint.textSize = 0.026f * u
            canvas.drawText("Estimated gaze", dst.left + 0.02f * u, dst.bottom - 0.02f * u, captionPaint)
        }
        if (frame == null) return

        if (toggles.boxes) {
            for (o in frame.objects) {
                canvas.drawRoundRect(RectF(dst.left + o.left * s, dst.top + o.top * s, dst.left + o.right * s, dst.top + o.bottom * s), 0.006f * u, 0.006f * u, boxPaint)
                drawLabel(canvas, o.label, dst.left + o.left * s, dst.top + o.top * s, u)
            }
        }

        for (p in frame.people) {
            val style = styles[p.id]
            if (style?.visible == false) continue
            val color = style?.colorOr(p.id) ?: PersonColors.colorFor(p.id)
            val eyes = p.eyes

            if (toggles.lines && !p.atCamera && p.end != null && eyes != null && eyes.size >= 4) {
                drawLines(canvas, p.end!!, eyes, color, dst, s, u, animTimeSec, p.clipped)
                if (p.obj != null && !toggles.boxes) {
                    drawLabel(canvas, p.obj!!, dst.left + p.end[0] * s, dst.top + p.end[1] * s - 0.03f * u, u, color)
                }
            }
            if (toggles.eyes && eyes != null && eyes.size >= 4) {
                for (e in 0 until 2) {
                    val x = dst.left + eyes[e * 2] * s
                    val y = dst.top + eyes[e * 2 + 1] * s
                    val r = 0.0075f * u
                    dotFill.color = Color.WHITE
                    canvas.drawCircle(x, y, r, dotFill)
                    dotRing.color = color
                    dotRing.strokeWidth = max(1.5f, 0.0022f * u)
                    canvas.drawCircle(x, y, r + 0.0015f * u, dotRing)
                }
            }
        }
    }

    private fun drawLines(canvas: Canvas, end: FloatArray, eyes: FloatArray, color: Int, dst: RectF, s: Float, u: Float, animTime: Float, clipped: Boolean) {
        val ex = dst.left + end[0] * s
        val ey = dst.top + end[1] * s
        val coreColor = lighten(color, 0.55f)
        for (e in 0 until 2) {
            val x = dst.left + eyes[e * 2] * s
            val y = dst.top + eyes[e * 2 + 1] * s
            val shader = if (clipped) {
                LinearGradient(x, y, ex, ey, intArrayOf(color, color, color and 0x00FFFFFF), floatArrayOf(0f, 0.72f, 1f), Shader.TileMode.CLAMP)
            } else null
            glowPaint.color = color
            glowPaint.alpha = 120
            glowPaint.strokeWidth = 0.016f * u
            glowPaint.maskFilter = BlurMaskFilter(0.012f * u, BlurMaskFilter.Blur.NORMAL)
            glowPaint.shader = shader
            canvas.drawLine(x, y, ex, ey, glowPaint)
            glowPaint.shader = null
            glowPaint.maskFilter = null
            corePaint.color = coreColor
            corePaint.alpha = 255
            corePaint.strokeWidth = max(1.5f, 0.0034f * u)
            corePaint.shader = if (clipped) LinearGradient(x, y, ex, ey, intArrayOf(coreColor, coreColor, coreColor and 0x00FFFFFF), floatArrayOf(0f, 0.72f, 1f), Shader.TileMode.CLAMP) else null
            canvas.drawLine(x, y, ex, ey, corePaint)
            corePaint.shader = null
        }
        if (!clipped) {
            val pulse = 1f + 0.22f * sin((animTime * 2.0 * Math.PI * 1.2).toFloat())
            ringPaint.color = coreColor
            ringPaint.alpha = 235
            ringPaint.strokeWidth = max(1.5f, 0.003f * u)
            canvas.drawCircle(ex, ey, 0.017f * u * pulse, ringPaint)
            knobPaint.color = color
            canvas.drawCircle(ex, ey, 0.0065f * u, knobPaint)
        }
    }

    private fun drawLabel(canvas: Canvas, text: String, x: Float, y: Float, u: Float, accent: Int = 0xCC0B1220.toInt()) {
        labelPaint.textSize = 0.022f * u
        val pad = 0.006f * u
        val w = labelPaint.measureText(text)
        val h = 0.03f * u
        val top = max(0f, y - h)
        val rect = RectF(x, top, min(canvas.width.toFloat(), x + w + 2 * pad), top + h)
        labelBg.color = accent
        canvas.drawRoundRect(rect, h / 3, h / 3, labelBg)
        canvas.drawText(text, rect.left + pad, rect.bottom - pad * 0.9f, labelPaint)
    }

    private fun lighten(c: Int, f: Float): Int {
        val r = Color.red(c) + ((255 - Color.red(c)) * f).toInt()
        val g = Color.green(c) + ((255 - Color.green(c)) * f).toInt()
        val b = Color.blue(c) + ((255 - Color.blue(c)) * f).toInt()
        return Color.argb(255, r, g, b)
    }
}
