package com.gazeline.app.pipeline

import android.content.Context
import android.graphics.Bitmap
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import java.io.Closeable

/** MediaPipe Face Landmarker wrapper (VIDEO mode, synchronous, called from one worker thread only). */
class FaceAnalyzer(context: Context, maxFaces: Int = 5) : Closeable {
    private val landmarker: FaceLandmarker = FaceLandmarker.createFromOptions(
        context,
        FaceLandmarker.FaceLandmarkerOptions.builder()
            .setBaseOptions(
                BaseOptions.builder()
                    .setModelAssetPath(MODEL_PATH)
                    .setDelegate(Delegate.CPU)
                    .build()
            )
            .setRunningMode(RunningMode.VIDEO)
            .setNumFaces(maxFaces)
            .setOutputFaceBlendshapes(true)
            .setOutputFacialTransformationMatrixes(true)
            .setMinFaceDetectionConfidence(0.5f)
            .setMinFacePresenceConfidence(0.5f)
            .setMinTrackingConfidence(0.5f)
            .build()
    )

    /** [timestampUs] must increase strictly between calls. Landmarks are normalised to the bitmap. */
    fun analyze(bitmap: Bitmap, timestampUs: Long): List<FaceObservation> {
        val result = landmarker.detectForVideo(BitmapImageBuilder(bitmap).build(), timestampUs)
        val faces = result.faceLandmarks()
        val blendshapes = result.faceBlendshapes().orElse(null)
        val matrices = result.facialTransformationMatrixes().orElse(null)
        val out = ArrayList<FaceObservation>(faces.size)
        for (i in faces.indices) {
            val lms = faces[i]
            val arr = FloatArray(lms.size * 3)
            for (k in lms.indices) {
                val p = lms[k]
                arr[k * 3] = p.x(); arr[k * 3 + 1] = p.y(); arr[k * 3 + 2] = p.z()
            }
            var blinkLeft = 0f
            var blinkRight = 0f
            blendshapes?.getOrNull(i)?.forEach { c ->
                when (c.categoryName()) {
                    "eyeBlinkLeft" -> blinkLeft = c.score()
                    "eyeBlinkRight" -> blinkRight = c.score()
                }
            }
            val m = matrices?.getOrNull(i)?.let { src -> FloatArray(16) { src[it] } }
            out.add(FaceObservation(arr, m, blinkLeft, blinkRight))
        }
        return out
    }

    override fun close() = landmarker.close()

    companion object { const val MODEL_PATH = "models/face_landmarker.task" }
}
