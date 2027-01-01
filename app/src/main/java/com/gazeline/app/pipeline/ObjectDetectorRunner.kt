package com.gazeline.app.pipeline

import android.content.Context
import android.graphics.Bitmap
import com.gazeline.app.data.DetectedObj
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector
import java.io.Closeable

/** MediaPipe EfficientDet-Lite0 object detector. Boxes are returned in display pixels. */
class ObjectDetectorRunner(context: Context, private val displayWidth: Int, private val displayHeight: Int) : Closeable {
    private val detector: ObjectDetector = ObjectDetector.createFromOptions(
        context,
        ObjectDetector.ObjectDetectorOptions.builder()
            .setBaseOptions(
                BaseOptions.builder()
                    .setModelAssetPath(MODEL_PATH)
                    .setDelegate(Delegate.CPU)
                    .build()
            )
            .setRunningMode(RunningMode.VIDEO)
            .setMaxResults(6)
            .setScoreThreshold(0.35f)
            .build()
    )

    fun detect(bitmap: Bitmap, timestampUs: Long): List<DetectedObj> {
        val result = detector.detectForVideo(BitmapImageBuilder(bitmap).build(), timestampUs)
        val w = displayWidth.toFloat()
        val h = displayHeight.toFloat()
        return result.detections().mapNotNull { d ->
            val cat = d.categories().firstOrNull() ?: return@mapNotNull null
            val b = d.boundingBox()
            DetectedObj(cat.categoryName(), floatArrayOf(b.left * w, b.top * h, b.right * w, b.bottom * h), cat.score())
        }
    }

    override fun close() = detector.close()

    companion object { const val MODEL_PATH = "models/efficientdet_lite0.tflite" }
}
