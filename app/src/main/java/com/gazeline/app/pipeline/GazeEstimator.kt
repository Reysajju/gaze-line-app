package com.gazeline.app.pipeline

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Raw observation of one face in one frame (from MediaPipe Face Landmarker). */
class FaceObservation(
    /** 478 * 3 floats: x, y, z normalised to the analysed image. */
    val landmarks: FloatArray,
    /** 4x4 canonical-face -> camera matrix (16 floats, row- or column-major; auto-detected). */
    val matrix: FloatArray?,
    val blinkLeft: Float,
    val blinkRight: Float,
)

class GazeEstimate(
    /** Iris centres [x, y] in output pixels (left eye, right eye) or null if the eyes are unusable. */
    val eyeL: FloatArray?,
    val eyeR: FloatArray?,
    /** Angle in degrees between the gaze ray and the ray from the eyes to the camera. */
    val camAngleDeg: Float,
    /** Estimated target point in output pixels (always computed; callers gate it with [confidence]). */
    val target: FloatArray,
    val confidence: Float,
    val faceWidthPx: Float,
    /** Face bounding box in output pixels (l, t, r, b) for tracking. */
    val bbox: FloatArray,
)

/**
 * Geometric gaze estimator: head pose (MediaPipe transformation matrix) plus iris offset
 * inside each eye. Everything here is pure Kotlin so it is unit-tested on the JVM.
 *
 * Camera space (MediaPipe convention): x = image right, y = up, the face looks along +z
 * (towards the camera, which sits at the origin). Output coordinates are display pixels.
 */
class GazeEstimator(private val outWidth: Int, private val outHeight: Int) {

    fun estimate(obs: FaceObservation): GazeEstimate {
        val lm = obs.landmarks
        val w = outWidth.toFloat()
        val h = outHeight.toFloat()

        // --- head pose ---------------------------------------------------------------
        var r00 = 1f; var r01 = 0f; var r02 = 0f
        var r10 = 0f; var r11 = 1f; var r12 = 0f
        var r20 = 0f; var r21 = 0f; var r22 = 1f
        var ex = 0f; var ey = 0f; var ez = -50f
        val m = obs.matrix
        if (m != null && m.size >= 16) {
            // Detect layout: the bottom row (0,0,0,1) sits at 12..15 when row-major and the
            // translation column sits at 12..14 when column-major.
            val rowMajor = abs(m[12]) + abs(m[13]) + abs(m[14]) < 1e-3f
            fun e(i: Int, j: Int) = if (rowMajor) m[i * 4 + j] else m[j * 4 + i]
            r00 = e(0, 0); r01 = e(0, 1); r02 = e(0, 2)
            r10 = e(1, 0); r11 = e(1, 1); r12 = e(1, 2)
            r20 = e(2, 0); r21 = e(2, 1); r22 = e(2, 2)
            ex = e(0, 3); ey = e(1, 3); ez = e(2, 3)
        }
        // Face forward = head-frame +z = third column of R.
        val fx = r02; val fy = r12; val fz = r22
        val yawM = Math.toDegrees(atan2(fx.toDouble(), fz.toDouble())).toFloat()
        val pitchM = Math.toDegrees(atan2(fy.toDouble(), hypot(fx.toDouble(), fz.toDouble()))).toFloat()

        // Landmark-based yaw (nose tip between the outer eye corners) guards against the
        // matrix under-estimating large turns.
        val ro = px(lm, 33, w, h); val lo = px(lm, 263, w, h); val nose = px(lm, 1, w, h)
        val cornerSpan = max(dist(ro, lo), 1e-3f)
        val offx = ((nose[0] - (ro[0] + lo[0]) / 2f) / cornerSpan).toDouble()
        val yawLM = Math.toDegrees(atan(2 * abs(offx))).toFloat()

        // --- eyes ----------------------------------------------------------------------
        val re = eyeMeasure(lm, R_EYE, w, h)
        val le = eyeMeasure(lm, L_EYE, w, h)
        val closed = min(re.aperture, le.aperture) < CLOSED_APERTURE ||
            max(obs.blinkLeft, obs.blinkRight) > BLINK_SCORE

        val r = (re.r + le.r) / 2f
        val rv = (re.rv + le.rv) / 2f
        val eyeYaw = Math.toRadians((r * EYE_YAW_MAX_DEG).toDouble()).toFloat()
        val eyePitch = Math.toRadians((-(rv - RV0) * EYE_PITCH_GAIN).toDouble()).toFloat()

        // gaze in head frame, then rotate into camera space: g = R * gazeHead
        val cy = cos(eyeYaw); val sy = sin(eyeYaw); val cp = cos(eyePitch); val sp = sin(eyePitch)
        val gx0 = sy * cp; val gy0 = sp; val gz0 = cy * cp
        var gx = r00 * gx0 + r01 * gy0 + r02 * gz0
        var gy = r10 * gx0 + r11 * gy0 + r12 * gz0
        var gz = r20 * gx0 + r21 * gy0 + r22 * gz0
        val gn = sqrt((gx * gx + gy * gy + gz * gz).toDouble()).toFloat().let { if (it < 1e-6f) 1f else it }
        gx /= gn; gy /= gn; gz /= gn

        val eLen = sqrt((ex * ex + ey * ey + ez * ez).toDouble()).toFloat()
        val cosA = (((gx * -ex + gy * -ey + gz * -ez) / eLen).toDouble()).coerceIn(-1.0, 1.0)
        val camAngle = if (eLen < 1e-3f) 180f else Math.toDegrees(acos(cosA)).toFloat()

        // --- target point in the image ------------------------------------------------------
        val eyeMidX = (re.cx + le.cx) / 2f
        val eyeMidY = (re.cy + le.cy) / 2f
        var dx: Float; var dy: Float
        if (gz < -0.05f) {
            // Looking into the scene behind the person: head towards the vanishing point of the ray.
            val f = FOCAL_SCALE * w
            val vpx = w / 2f + f * gx / -gz
            val vpy = h / 2f - f * gy / -gz
            dx = vpx - eyeMidX; dy = vpy - eyeMidY
        } else {
            dx = gx * w / 2f; dy = -gy * w / 2f
        }
        val dn = hypot(dx.toDouble(), dy.toDouble()).let { if (it < 1e-6) 1.0 else it }.toFloat()
        dx /= dn; dy /= dn

        val faceW = dist(px(lm, 234, w, h), px(lm, 454, w, h))
        val lMin = 2f * faceW
        val lMax = (0.8 * hypot(w.toDouble(), h.toDouble())).toFloat()
        var length = Float.POSITIVE_INFINITY
        if (gz < -MIN_DEPTH_ANGLE_SIN) {
            // Follow the ray until it is as far behind the face as the face is from the camera.
            val s = abs(ez) / -gz
            val px3 = ex + s * gx; val py3 = ey + s * gy; val pz3 = ez + s * gz
            if (pz3 < -1e-3f) {
                val f = FOCAL_SCALE * w
                val ux = w / 2f + f * px3 / -pz3
                val uy = h / 2f - f * py3 / -pz3
                length = hypot((ux - eyeMidX).toDouble(), (uy - eyeMidY).toDouble()).toFloat()
            }
        }
        length = min(max(length, lMin), lMax)
        val target = floatArrayOf(eyeMidX + dx * length, eyeMidY + dy * length)

        // --- confidence --------------------------------------------------------------------
        val fw = faceW / w
        val cSize = ramp(fw, MIN_FACE_W, FULL_FACE_W)
        val hp = max(max(abs(yawM), abs(yawLM)), abs(pitchM))
        val cPose = 1f - ramp(hp, MAX_TURN_FULL, MAX_TURN_ZERO)
        val cEyes = if (closed) 0f else 1f
        val ratio = min(re.halfW, le.halfW) / max(max(re.halfW, le.halfW), 1e-6f)
        val cVis = ramp(ratio, MIN_EYE_RATIO, FULL_EYE_RATIO)
        val conf = (cSize * cPose * cEyes * cVis).coerceIn(0f, 1f)

        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        var i = 0
        while (i < lm.size) {
            val x = lm[i] * w; val y = lm[i + 1] * h
            if (x < minX) minX = x; if (x > maxX) maxX = x
            if (y < minY) minY = y; if (y > maxY) maxY = y
            i += 3
        }
        val eyeL = if (closed) null else floatArrayOf(re.ix, re.iy)
        val eyeR = if (closed) null else floatArrayOf(le.ix, le.iy)
        return GazeEstimate(eyeL, eyeR, camAngle, target, conf, faceW, floatArrayOf(minX, minY, maxX, maxY))
    }

    private class Eye(val cx: Float, val cy: Float, val halfW: Float, val r: Float, val rv: Float, val aperture: Float, val ix: Float, val iy: Float)

    private fun eyeMeasure(lm: FloatArray, e: IntArray, w: Float, h: Float): Eye {
        val o = px(lm, e[0], w, h); val n = px(lm, e[1], w, h)
        val t = px(lm, e[2], w, h); val b = px(lm, e[3], w, h)
        val ir = px(lm, e[4], w, h)
        val cx = (o[0] + n[0]) / 2f; val cy = (o[1] + n[1]) / 2f
        val eyeW = max(dist(o, n), 1e-3f)
        val halfW = eyeW / 2f
        return Eye(
            cx = cx, cy = cy, halfW = halfW,
            r = (ir[0] - cx) / halfW,
            rv = (ir[1] - cy) / halfW,
            aperture = dist(t, b) / eyeW,
            ix = ir[0], iy = ir[1],
        )
    }

    companion object {
        // Landmark indices: outer corner, inner corner, upper lid, lower lid, iris centre.
        val R_EYE = intArrayOf(33, 133, 159, 145, 468)
        val L_EYE = intArrayOf(263, 362, 386, 374, 473)

        const val EYE_YAW_MAX_DEG = 30f     // iris at a corner -> 30 deg eye-in-head yaw
        const val RV0 = -0.22f              // iris y offset (corner line, half widths) when looking straight ahead
        const val EYE_PITCH_GAIN = 50f      // degrees per unit of (rv - RV0)
        const val FOCAL_SCALE = 0.85f       // fx = fy = FOCAL_SCALE * width (unknown camera, ~60 deg FOV)
        const val MIN_DEPTH_ANGLE_SIN = 0.139f // sin(8 deg)
        const val MIN_FACE_W = 0.04f
        const val FULL_FACE_W = 0.08f
        const val MAX_TURN_FULL = 40f
        const val MAX_TURN_ZERO = 58f
        const val CLOSED_APERTURE = 0.12f
        const val BLINK_SCORE = 0.5f
        const val MIN_EYE_RATIO = 0.15f
        const val FULL_EYE_RATIO = 0.4f

        const val CONF_LINE_ON = 0.35f
        const val CONF_LINE_OFF = 0.25f
        const val CAMERA_ANGLE_ON = 10f
        const val CAMERA_ANGLE_OFF = 14f
        const val CONF_CAMERA = 0.5f

        fun ramp(v: Float, lo: Float, hi: Float): Float = ((v - lo) / (hi - lo)).coerceIn(0f, 1f)

        private fun px(lm: FloatArray, i: Int, w: Float, h: Float) = floatArrayOf(lm[i * 3] * w, lm[i * 3 + 1] * h)
        private fun dist(a: FloatArray, b: FloatArray): Float = hypot((a[0] - b[0]).toDouble(), (a[1] - b[1]).toDouble()).toFloat()
    }
}

/**
 * Per-person temporal state: camera-look hysteresis, line hysteresis and One Euro smoothing.
 * Reset on scene cuts (never smooth across a cut or an identity change).
 */
class PersonState {
    @Volatile var atCamera = false; private set
    @Volatile var lineOn = false; private set
    private var camOnCount = 0
    private var camOffCount = 0
    private var lineOnCount = 0
    private var lineOffCount = 0
    private var fEyeL: OneEuroFilter2? = null
    private var fEyeR: OneEuroFilter2? = null
    private var fTarget: OneEuroFilter2? = null

    /** [refWidth] normalises pixel units so the filter behaviour is resolution independent. */
    fun update(est: GazeEstimate, t: Double, refWidth: Float): Snapshot {
        // camera look: needs CAMERA_ON_FRAMES consecutive frames to switch on, 2 to switch off
        if (!atCamera) {
            if (est.camAngleDeg < GazeEstimator.CAMERA_ANGLE_ON && est.confidence >= GazeEstimator.CONF_CAMERA) {
                if (++camOnCount >= CAMERA_ON_FRAMES) { atCamera = true; camOffCount = 0 }
            } else camOnCount = 0
        } else {
            if (est.camAngleDeg > GazeEstimator.CAMERA_ANGLE_OFF || est.confidence < GazeEstimator.CONF_LINE_OFF) {
                if (++camOffCount >= 2) { atCamera = false; camOnCount = 0 }
            } else camOffCount = 0
        }
        if (!lineOn) {
            if (est.confidence >= GazeEstimator.CONF_LINE_ON) { if (++lineOnCount >= LINE_ON_FRAMES) { lineOn = true; lineOffCount = 0 } } else lineOnCount = 0
        } else {
            if (est.confidence < GazeEstimator.CONF_LINE_OFF) { if (++lineOffCount >= 2) { lineOn = false; lineOnCount = 0 } } else lineOffCount = 0
        }

        // One Euro smoothing in normalised units (0..1 of the frame width).
        val k = 1f / refWidth
        val eyeL = est.eyeL; val eyeR = est.eyeR
        var eL: FloatArray? = null; var eR: FloatArray? = null
        if (eyeL != null && eyeR != null) {
            val fl = fEyeL ?: OneEuroFilter2(2.5, 1.2, 1.0).also { fEyeL = it }
            val fr = fEyeR ?: OneEuroFilter2(2.5, 1.2, 1.0).also { fEyeR = it }
            val a = fl.filter(eyeL[0] * k, eyeL[1] * k, t)
            val b = fr.filter(eyeR[0] * k, eyeR[1] * k, t)
            eL = floatArrayOf(a[0] * refWidth, a[1] * refWidth)
            eR = floatArrayOf(b[0] * refWidth, b[1] * refWidth)
        } else {
            fEyeL = null; fEyeR = null
        }
        val target = est.target
        val ft = fTarget ?: OneEuroFilter2(0.8, 0.6, 1.0).also { fTarget = it }
        val sm = ft.filter(target[0] * k, target[1] * k, t)
        val smooth = floatArrayOf(sm[0] * refWidth, sm[1] * refWidth)
        return Snapshot(atCamera, lineOn, eL, eR, smooth)
    }

    fun reset() {
        atCamera = false; lineOn = false
        camOnCount = 0; camOffCount = 0; lineOnCount = 0; lineOffCount = 0
        fEyeL = null; fEyeR = null; fTarget = null
    }

    class Snapshot(val atCamera: Boolean, val lineOn: Boolean, val eyeL: FloatArray?, val eyeR: FloatArray?, val target: FloatArray)

    companion object { const val CAMERA_ON_FRAMES = 5; const val LINE_ON_FRAMES = 3 }
}
