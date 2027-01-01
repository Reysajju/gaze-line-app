package com.gazeline.app.pipeline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class GazeEstimatorTest {
    private val w = 1000
    private val h = 600

    /** Synthetic frontal face: eyes level, nose centred, iris at the "straight ahead" reference. */
    private fun face(irisDx: Float = 0f, irisDy: Float = 0f, aperture: Float = 0.3f, blink: Float = 0f,
                     yawDeg: Float = 0f, pitchDeg: Float = 0f, columnMajor: Boolean = false, scale: Float = 1f): FaceObservation {
        // geometry in PIXELS (1000x600 frame), then stored normalised
        val lm = FloatArray(478 * 3)
        fun put(i: Int, x: Float, y: Float) { lm[i * 3] = (500f + (x - 500f) * scale) / w; lm[i * 3 + 1] = (300f + (y - 300f) * scale) / h; lm[i * 3 + 2] = 0f }
        for (i in 0 until 478) put(i, 500f, 300f)
        val halfW = 30f
        put(33, 400f, 300f); put(133, 460f, 300f); put(159, 430f, 300f - halfW * aperture); put(145, 430f, 300f + halfW * aperture)
        put(263, 600f, 300f); put(362, 540f, 300f); put(386, 570f, 300f - halfW * aperture); put(374, 570f, 300f + halfW * aperture)
        put(1, 500f, 360f); put(234, 380f, 330f); put(454, 620f, 330f)
        put(468, 430f + irisDx * halfW, 300f + (GazeEstimator.RV0 + irisDy) * halfW)
        put(473, 570f + irisDx * halfW, 300f + (GazeEstimator.RV0 + irisDy) * halfW)
        // rotation about y (yaw) then x (pitch); translation 50 cm in front of the camera
        val cy = cos(Math.toRadians(yawDeg.toDouble())); val sy = sin(Math.toRadians(yawDeg.toDouble()))
        val cp = cos(Math.toRadians(pitchDeg.toDouble())); val sp = sin(Math.toRadians(pitchDeg.toDouble()))
        // R = Rx(pitch) * Ry(yaw)
        val r00 = cy; val r01 = 0.0; val r02 = sy
        val r10 = sp * sy; val r11 = cp; val r12 = -sp * cy
        val r20 = -cp * sy; val r21 = sp; val r22 = cp * cy
        val m = FloatArray(16)
        val vals = arrayOf(
            floatArrayOf(r00.toFloat(), r01.toFloat(), r02.toFloat(), 0f),
            floatArrayOf(r10.toFloat(), r11.toFloat(), r12.toFloat(), 0f),
            floatArrayOf(r20.toFloat(), r21.toFloat(), r22.toFloat(), -50f),
            floatArrayOf(0f, 0f, 0f, 1f),
        )
        for (i in 0 until 4) for (j in 0 until 4) m[if (columnMajor) j * 4 + i else i * 4 + j] = vals[i][j]
        return FaceObservation(lm, m, blink, blink)
    }

    @Test fun `frontal face looking straight ahead is at the camera`() {
        val e = GazeEstimator(w, h).estimate(face())
        assertTrue("camAngle=${e.camAngleDeg}", e.camAngleDeg < 3f)
        assertEquals(1f, e.confidence, 0.01f)
        assertNotNull(e.eyeL); assertNotNull(e.eyeR)
        assertNotNull(e.target)
        assertEquals(430f, e.eyeL!![0], 1f)
        assertEquals(570f, e.eyeR!![0], 1f)
    }

    @Test fun `row-major and column-major matrices give the same result`() {
        val a = GazeEstimator(w, h).estimate(face(yawDeg = 20f, pitchDeg = -10f, columnMajor = false))
        val b = GazeEstimator(w, h).estimate(face(yawDeg = 20f, pitchDeg = -10f, columnMajor = true))
        assertEquals(a.camAngleDeg, b.camAngleDeg, 0.01f)
        assertEquals(a.target[0], b.target[0], 0.01f)
    }

    @Test fun `eyes turned to the side are not at the camera`() {
        val e = GazeEstimator(w, h).estimate(face(irisDx = -0.8f))
        assertTrue("camAngle=${e.camAngleDeg}", e.camAngleDeg > GazeEstimator.CAMERA_ANGLE_OFF)
    }

    @Test fun `eyes turned right send the target to the right of the face`() {
        val e = GazeEstimator(w, h).estimate(face(irisDx = +0.8f))
        assertTrue(e.target[0] > e.eyeR!![0] + 100f)
    }

    @Test fun `closed eyes give no confidence and no eye points`() {
        val e = GazeEstimator(w, h).estimate(face(aperture = 0.05f))
        assertEquals(0f, e.confidence, 0.001f)
        assertNull(e.eyeL); assertNull(e.eyeR)
    }

    @Test fun `blink blendshape gives no confidence`() {
        assertEquals(0f, GazeEstimator(w, h).estimate(face(blink = 0.9f)).confidence, 0.001f)
    }

    @Test fun `extreme head turn gives no confidence`() {
        val e = GazeEstimator(w, h).estimate(face(yawDeg = 70f))
        assertEquals(0f, e.confidence, 0.001f)
    }

    @Test fun `moderate head turn keeps a line`() {
        val e = GazeEstimator(w, h).estimate(face(yawDeg = 30f))
        assertTrue("conf=${e.confidence}", e.confidence >= GazeEstimator.CONF_LINE_ON)
        assertTrue(e.camAngleDeg > GazeEstimator.CAMERA_ANGLE_OFF)
    }

    @Test fun `tiny face gives no confidence`() {
        assertEquals(0f, GazeEstimator(w, h).estimate(face(scale = 0.1f)).confidence, 0.001f)
    }

    @Test fun `person state needs several frames to switch camera look`() {
        val est = GazeEstimator(w, h)
        val state = PersonState()
        var atCam = false
        for (i in 0 until 5) atCam = state.update(est.estimate(face()), i / 30.0, w.toFloat()).atCamera
        assertTrue(atCam)
        // then the person looks away: off after 2 frames
        var snap = state.update(est.estimate(face(irisDx = -0.8f)), 0.2, w.toFloat())
        snap = state.update(est.estimate(face(irisDx = -0.8f)), 0.23, w.toFloat())
        assertFalse(snap.atCamera)
        assertTrue(snap.lineOn)
    }

    @Test fun `smoothing reduces jitter of the eye dots`() {
        val est = GazeEstimator(w, h)
        val state = PersonState()
        var last = Float.NaN
        var maxJump = 0f
        for (i in 0 until 30) {
            val jitter = if (i % 2 == 0) 0.03f else -0.03f
            val s = state.update(est.estimate(face(irisDx = jitter)), i / 30.0, w.toFloat())
            val x = s.eyeL!![0]
            if (!last.isNaN()) maxJump = maxOf(maxJump, abs(x - last))
            last = x
        }
        assertTrue("maxJump=$maxJump", maxJump < 1.0f) // raw jitter is ~1.8 px per frame
    }
}

class OneEuroFilterTest {
    @Test fun `constant signal stays constant`() {
        val f = OneEuroFilter2(1.0, 0.1, 1.0)
        for (i in 0 until 50) {
            val p = f.filter(0.3f, 0.7f, i / 30.0)
            assertEquals(0.3f, p[0], 1e-4f); assertEquals(0.7f, p[1], 1e-4f)
        }
    }

    @Test fun `step input converges`() {
        val f = OneEuroFilter2(1.0, 0.5, 1.0)
        var p = floatArrayOf(0f, 0f)
        for (i in 0 until 120) p = f.filter(if (i < 10) 0f else 1f, 0f, i / 30.0)
        assertEquals(1f, p[0], 0.02f)
    }
}

class PersonTrackerTest {
    @Test fun `two moving people keep their ids`() {
        val t = PersonTracker()
        val a = t.update(listOf(floatArrayOf(0f, 0f, 10f, 10f), floatArrayOf(100f, 0f, 110f, 10f)))
        val b = t.update(listOf(floatArrayOf(101f, 0f, 111f, 10f), floatArrayOf(1f, 1f, 11f, 11f)))
        assertEquals(listOf(1, 2), a.map { it.id })
        assertEquals(2, b[0].id); assertEquals(1, b[1].id)
    }

    @Test fun `a new face gets a new id and reset restarts numbering`() {
        val t = PersonTracker()
        t.update(listOf(floatArrayOf(0f, 0f, 10f, 10f)))
        val two = t.update(listOf(floatArrayOf(0f, 0f, 10f, 10f), floatArrayOf(50f, 50f, 60f, 60f)))
        assertEquals(listOf(1, 2), two.map { it.id })
        t.reset()
        val after = t.update(listOf(floatArrayOf(50f, 50f, 60f, 60f)))
        assertEquals(1, after[0].id)
    }

    @Test fun `a lost track disappears after MAX_MISSED frames`() {
        val t = PersonTracker()
        t.update(listOf(floatArrayOf(0f, 0f, 10f, 10f)))
        repeat(PersonTracker.MAX_MISSED + 1) { t.update(emptyList()) }
        val again = t.update(listOf(floatArrayOf(0f, 0f, 10f, 10f)))
        assertEquals(2, again[0].id)
    }

    @Test fun `colors are stable per id`() {
        assertEquals(PersonColors.colorFor(1), PersonColors.colorFor(1))
        assertTrue(PersonColors.colorFor(1) != PersonColors.colorFor(2))
    }
}

class SceneCutDetectorTest {
    /** A 64x36 frame with a horizontal gradient from [lo] to [hi] luma. */
    private fun frame(lo: Int, hi: Int): IntArray = IntArray(64 * 36) { i -> val l = (lo + (hi - lo) * (i % 64) / 63).coerceIn(0, 255); (0xFF shl 24) or (l shl 16) or (l shl 8) or l }

    @Test fun `similar frames are one scene`() {
        val d = SceneCutDetector()
        assertFalse(d.update(frame(60, 200), 0.0))
        assertFalse(d.update(frame(62, 205), 0.03))
        assertEquals(0, d.scene)
    }

    @Test fun `a hard cut starts a new scene but not twice in a row`() {
        val d = SceneCutDetector()
        d.update(frame(20, 90), 0.0)
        assertTrue(d.update(frame(160, 250), 0.03))
        assertEquals(1, d.scene)
        // a second flash right after the cut is ignored because of the minimum gap
        assertFalse(d.update(frame(20, 90), 0.06))
        assertEquals(1, d.scene)
    }
}

class ObjectSnapTest {
    private val cup = com.gazeline.app.data.DetectedObj("cup", floatArrayOf(300f, 50f, 400f, 150f), 0.9f)
    private val eyes = floatArrayOf(100f, 95f, 100f, 105f)

    @Test fun `line ends on the object it crosses`() {
        val r = ObjectSnap.resolve(floatArrayOf(100f, 95f), floatArrayOf(100f, 105f), floatArrayOf(600f, 100f), listOf(cup), 1000f, 600f)
        assertEquals("cup", r.label)
        assertTrue("end x=${r.end[0]}", r.end[0] in 290f..300f)
        assertFalse(r.clipped)
    }

    @Test fun `target inside a box attaches the object`() {
        val r = ObjectSnap.resolve(floatArrayOf(100f, 95f), floatArrayOf(100f, 105f), floatArrayOf(350f, 100f), listOf(cup), 1000f, 600f)
        assertEquals("cup", r.label)
    }

    @Test fun `target outside the frame is clipped at the edge`() {
        val r = ObjectSnap.resolve(floatArrayOf(100f, 95f), floatArrayOf(100f, 105f), floatArrayOf(1400f, 100f), emptyList(), 1000f, 600f)
        assertTrue(r.clipped)
        assertEquals(1000f, r.end[0], 0.5f)
        assertEquals(100f, r.end[1], 0.5f)
    }

    @Test fun `the viewers own body box is ignored`() {
        val person = com.gazeline.app.data.DetectedObj("person", floatArrayOf(20f, 20f, 500f, 580f), 0.9f)
        val r = ObjectSnap.resolve(floatArrayOf(100f, 95f), floatArrayOf(100f, 105f), floatArrayOf(600f, 100f), listOf(person), 1000f, 600f)
        assertNull(r.label)
        assertEquals(600f, r.end[0], 0.1f)
    }
}
