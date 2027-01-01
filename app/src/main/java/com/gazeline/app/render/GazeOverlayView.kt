package com.gazeline.app.render

import android.content.Context
import android.graphics.Canvas
import android.graphics.RectF
import android.util.AttributeSet
import android.view.Choreographer
import android.view.View
import com.gazeline.app.data.GazeData

/**
 * Transparent layer on top of the video. Redraws every animation frame while playing;
 * the current time comes from [timeProvider] (the player's position) so seeking stays in sync.
 */
class GazeOverlayView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    var data: GazeData? = null
    var toggles = GazeRenderer.Toggles()
    var styles: Map<Int, PersonStyle> = emptyMap()
    var timeProvider: (() -> Double)? = null
    private val renderer = GazeRenderer()
    private val choreographer = Choreographer.getInstance()
    private var animating = false

    private val tick = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!animating) return
            invalidate()
            choreographer.postFrameCallback(this)
        }
    }

    fun setAnimating(on: Boolean) {
        if (on == animating) return
        animating = on
        if (on) choreographer.postFrameCallback(tick) else choreographer.removeFrameCallback(tick)
    }

    /** One-off redraw (after a seek or a toggle change). */
    fun refresh() = invalidate()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val d = data ?: return
        val w = d.video.width.toFloat()
        val h = d.video.height.toFloat()
        if (w <= 0f || h <= 0f || width == 0 || height == 0) return
        val t = timeProvider?.invoke() ?: 0.0
        val anim = android.os.SystemClock.uptimeMillis() / 1000f
        renderer.draw(canvas, d.frameAt(t), w, h, RectF(0f, 0f, width.toFloat(), height.toFloat()), toggles, styles, anim, false)
    }

    override fun onDetachedFromWindow() {
        choreographer.removeFrameCallback(tick)
        animating = false
        super.onDetachedFromWindow()
    }
}
