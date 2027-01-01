package com.gazeline.app.pipeline

import android.graphics.Bitmap
import android.graphics.Matrix
import android.media.Image
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import com.gazeline.app.util.Yuv
import java.io.Closeable
import java.io.File
import java.io.IOException
import kotlin.math.max
import kotlin.math.min

class VideoInfo(
    val mime: String,
    val width: Int,
    val height: Int,
    val rotation: Int,
    val fps: Float,
    val durationUs: Long,
    val hasAudio: Boolean,
) {
    /** Dimensions after applying the container rotation (= what the viewer sees). */
    val displayWidth: Int get() = if (rotation % 180 == 0) width else height
    val displayHeight: Int get() = if (rotation % 180 == 0) height else width
    val durationSec: Double get() = durationUs / 1e6
    val estimatedFrameCount: Int get() = if (fps > 0) (durationSec * fps).toInt() else 0
    val frameIntervalSec: Double get() = if (fps > 0) 1.0 / fps else 1.0 / 30
}

object VideoProbe {
    fun probe(path: String): VideoInfo {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(path)
            var video: MediaFormat? = null
            var hasAudio = false
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (video == null && mime.startsWith("video/")) video = f
                else if (mime.startsWith("audio/")) hasAudio = true
            }
            val f = video ?: throw IOException("No video track found in this file.")
            val mime = f.getString(MediaFormat.KEY_MIME)!!
            val rotation = when {
                f.containsKey(MediaFormat.KEY_ROTATION) -> f.getInteger(MediaFormat.KEY_ROTATION)
                f.containsKey("rotation-degrees") -> f.getInteger("rotation-degrees")
                else -> 0
            }
            val fps = if (f.containsKey(MediaFormat.KEY_FRAME_RATE)) f.getInteger(MediaFormat.KEY_FRAME_RATE).toFloat() else 0f
            val dur = if (f.containsKey(MediaFormat.KEY_DURATION)) f.getLong(MediaFormat.KEY_DURATION) else 0L
            return VideoInfo(mime, f.getInteger(MediaFormat.KEY_WIDTH), f.getInteger(MediaFormat.KEY_HEIGHT), rotation, fps, dur, hasAudio)
        } finally {
            ex.release()
        }
    }
}

/** Sequential decoder: yields every frame as a bitmap (optionally down-scaled, rotated for display). */
class FrameDecoder(private val path: String) : Closeable {
    val info: VideoInfo = VideoProbe.probe(path)
    private val extractor = MediaExtractor()
    private val codec: MediaCodec
    private var inputDone = false
    private var outputDone = false

    init {
        extractor.setDataSource(path)
        var track = -1
        for (i in 0 until extractor.trackCount) {
            val m = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
            if (m.startsWith("video/")) { track = i; break }
        }
        if (track < 0) throw IOException("No video track.")
        extractor.selectTrack(track)
        extractor.seekTo(0, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        val format = extractor.getTrackFormat(track)
        codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        codec.configure(format, null, null, 0)
        codec.start()
    }

    /** @return (presentationTimeUs, bitmap) or null at the end of the stream. */
    fun nextFrame(maxLongSide: Int): Pair<Long, Bitmap>? {
        if (outputDone) return null
        val info = MediaCodec.BufferInfo()
        while (true) {
            if (!inputDone) {
                val inIdx = codec.dequeueInputBuffer(10_000)
                if (inIdx >= 0) {
                    val buf = codec.getInputBuffer(inIdx)!!
                    val n = extractor.readSampleData(buf, 0)
                    if (n < 0) {
                        codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        codec.queueInputBuffer(inIdx, 0, n, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            val outIdx = codec.dequeueOutputBuffer(info, 10_000)
            if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) continue
            if (outIdx < 0) continue
            var result: Pair<Long, Bitmap>? = null
            val eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
            if (info.size > 0 && !eos) {
                val image = codec.getOutputImage(outIdx) ?: throw IOException("This device's video decoder cannot output raw frames.")
                result = try {
                    info.presentationTimeUs to toBitmap(image, maxLongSide)
                } finally {
                    image.close()
                }
            }
            codec.releaseOutputBuffer(outIdx, false)
            if (eos) outputDone = true
            if (result != null) return result
            if (outputDone) return null
        }
    }

    private fun toBitmap(image: Image, maxLongSide: Int): Bitmap {
        val w = image.cropRect.width()
        val h = image.cropRect.height()
        val full = Yuv.toBitmap(Yuv.toArgb(image), w, h)
        val scale = min(1f, maxLongSide.toFloat() / max(w, h))
        val m = Matrix()
        if (scale < 1f) m.postScale(scale, scale)
        if (info.rotation != 0) m.postRotate(info.rotation.toFloat())
        val out = Bitmap.createBitmap(full, 0, 0, w, h, m, true)
        if (out !== full) full.recycle()
        return out
    }

    override fun close() {
        try { codec.stop() } catch (_: Exception) {}
        codec.release()
        extractor.release()
    }
}
