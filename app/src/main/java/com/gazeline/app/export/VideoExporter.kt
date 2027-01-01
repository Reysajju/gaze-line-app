package com.gazeline.app.export

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import com.gazeline.app.data.GazeData
import com.gazeline.app.pipeline.FrameDecoder
import com.gazeline.app.pipeline.VideoProbe
import com.gazeline.app.render.GazeRenderer
import com.gazeline.app.render.PersonStyle
import com.gazeline.app.util.Yuv
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Burns the enabled overlay layers into a new MP4 (H.264) and copies the original audio
 * track untouched, so audio stays in sync and nothing is re-encoded needlessly.
 */
class VideoExporter(
    private val context: Context,
    private val videoFile: File,
    private val data: GazeData,
    private val toggles: GazeRenderer.Toggles,
    private val styles: Map<Int, PersonStyle>,
) {
    interface Listener {
        fun onProgress(fraction: Float)
        fun onDone(uri: Uri)
        fun onError(t: Throwable)
        fun onCancelled()
    }

    private val cancelled = AtomicBoolean(false)
    private val main = Handler(Looper.getMainLooper())
    private var videoBaseUs = 0L
    private var thread: Thread? = null

    fun start(listener: Listener) {
        thread = Thread({
            try {
                val uri = export(listener)
                if (cancelled.get()) main.post { listener.onCancelled() } else main.post { listener.onDone(uri) }
            } catch (t: Throwable) {
                if (cancelled.get()) main.post { listener.onCancelled() } else main.post { listener.onError(t) }
            }
        }, "gaze-export").apply { isDaemon = true; start() }
    }

    fun cancel() = cancelled.set(true)

    private fun outputName(): String {
        val n = data.video.file.substringBeforeLast('.')
        return (if (n.isBlank()) "video" else n) + "_gaze.mp4"
    }

    private fun export(listener: Listener): Uri {
        val info = VideoProbe.probe(videoFile.absolutePath)
        val dw = info.displayWidth and 1.inv()
        val dh = info.displayHeight and 1.inv()
        val fps = if (info.fps > 0) info.fps else 30f
        val tmp = File(context.cacheDir, "export_${System.nanoTime()}.mp4")
        var muxer: MediaMuxer? = null
        try {
            muxer = MediaMuxer(tmp.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

            // Audio track is registered first so the muxer can start as soon as the video track exists.
            var audioEx: MediaExtractor? = null
            var audioTrack = -1
            if (info.hasAudio) {
                val ex = MediaExtractor()
                ex.setDataSource(videoFile.absolutePath)
                var track = -1
                for (i in 0 until ex.trackCount) {
                    val m = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
                    if (m.startsWith("audio/")) { track = i; break }
                }
                if (track >= 0) {
                    ex.selectTrack(track)
                    ex.seekTo(0, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                    audioTrack = muxer.addTrack(ex.getTrackFormat(track))
                    audioEx = ex
                } else ex.release()
            }

            FrameDecoder(videoFile.absolutePath).use { decoder ->
                encodeVideo(decoder, muxer, dw, dh, fps, audioTrack, listener)
            }
            if (audioEx != null) {
                if (!cancelled.get()) copyAudio(muxer, audioEx, audioTrack, videoBaseUs)
                else audioEx.release()
            }
            if (cancelled.get()) throw IOException("cancelled")
            muxer.stop()
            muxer.release()
            muxer = null
            return publish(tmp)
        } finally {
            muxer?.release()
            tmp.delete()
        }
    }

    private fun encodeVideo(decoder: FrameDecoder, muxer: MediaMuxer, dw: Int, dh: Int, fps: Float, audioTrack: Int, listener: Listener) {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, dw, dh).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, max(2_000_000, min(20_000_000, (dw * dh * fps * 0.12).toInt())))
            setInteger(MediaFormat.KEY_FRAME_RATE, fps.roundToInt().coerceAtLeast(1))
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        try {
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()
            val renderer = GazeRenderer()
            val canvasBitmap = Bitmap.createBitmap(dw, dh, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(canvasBitmap)
            val dst = RectF(0f, 0f, dw.toFloat(), dh.toFloat())
            val total = max(1, data.frames.size)
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var muxerStarted = false
            var videoTrack = -1
            var baseUs = -1L
            var frameIdx = 0
            var pixels = IntArray(0)
            var lastProgress = -1

            fun maybeStartMuxer() {
                if (!muxerStarted && videoTrack >= 0) { muxer.start(); muxerStarted = true }
            }

            fun drain(timeoutUs: Long): Boolean {
                while (true) {
                    val idx = encoder.dequeueOutputBuffer(info, timeoutUs)
                    if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { videoTrack = muxer.addTrack(encoder.outputFormat); maybeStartMuxer(); continue }
                    if (idx == MediaCodec.INFO_TRY_AGAIN_LATER) return false
                    if (idx < 0) continue
                    if (info.size > 0 && muxerStarted) {
                        val buf = encoder.getOutputBuffer(idx)!!
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        muxer.writeSampleData(videoTrack, buf, info)
                    }
                    encoder.releaseOutputBuffer(idx, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return true
                }
            }

            while (!outputDone && !cancelled.get()) {
                if (drain(0)) break
                if (!inputDone) {
                    val inIdx = encoder.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val frame = decoder.nextFrame(Int.MAX_VALUE)
                        if (frame == null) {
                            encoder.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            val pts = frame.first
                            val bmp = frame.second
                            if (baseUs < 0) { baseUs = pts; videoBaseUs = pts }
                            val bw = bmp.width
                            val bh = bmp.height
                            if (pixels.size < bw * bh) pixels = IntArray(bw * bh)
                            bmp.getPixels(pixels, 0, bw, 0, 0, bw, bh)
                            bmp.recycle()
                            if (bw == dw && bh == dh) {
                                canvasBitmap.setPixels(pixels, 0, dw, 0, 0, dw, dh)
                            } else {
                                val cropped = IntArray(dw * dh)
                                for (y in 0 until dh) System.arraycopy(pixels, y * bw, cropped, y * dw, dw)
                                canvasBitmap.setPixels(cropped, 0, dw, 0, 0, dw, dh)
                            }
                            val t = pts / 1e6
                            val frameData = data.frames.getOrNull(frameIdx) ?: data.frameAt(t)
                            frameIdx++
                            renderer.draw(canvas, frameData, data.video.width.toFloat(), data.video.height.toFloat(), dst, toggles, styles, t.toFloat(), true)
                            val outPixels = IntArray(dw * dh)
                            canvasBitmap.getPixels(outPixels, 0, dw, 0, 0, dw, dh)
                            val image = encoder.getInputImage(inIdx) ?: throw IOException("This device's encoder does not accept raw YUV frames.")
                            Yuv.writeArgb(image, outPixels, dw, dh)
                            encoder.queueInputBuffer(inIdx, 0, dw * dh * 3 / 2, pts - baseUs, 0)
                            val prog = frameIdx * 100 / total
                            if (prog != lastProgress) { lastProgress = prog; main.post { listener.onProgress(prog / 100f) } }
                        }
                    }
                }
            }
            // flush the encoder
            while (!outputDone && !cancelled.get()) outputDone = drain(10_000)
            canvasBitmap.recycle()
        } finally {
            try { encoder.stop() } catch (_: Exception) {}
            encoder.release()
        }
    }

    private fun copyAudio(muxer: MediaMuxer, ex: MediaExtractor, audioTrack: Int, baseUs: Long) {
        try {
            val maxInput = run {
                var m = 0
                for (i in 0 until ex.trackCount) { val f = ex.getTrackFormat(i); if (f.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) m = max(m, f.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)) }
                m.coerceAtLeast(256 * 1024)
            }
            val buf = ByteBuffer.allocate(maxInput)
            val info = MediaCodec.BufferInfo()
            while (true) {
                val n = ex.readSampleData(buf, 0)
                if (n < 0) break
                info.offset = 0
                info.size = n
                info.presentationTimeUs = max(0L, ex.sampleTime - baseUs)
                info.flags = if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                muxer.writeSampleData(audioTrack, buf, info)
                ex.advance()
            }
        } finally {
            ex.release()
        }
    }

    private fun publish(tmp: File): Uri {
        val name = outputName()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Movies/Gaze Line")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: throw IOException("Could not create the output file.")
            resolver.openOutputStream(uri)?.use { out -> FileInputStream(tmp).use { it.copyTo(out) } } ?: throw IOException("Could not open the output file.")
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            return uri
        } else {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "GazeLine").apply { mkdirs() }
            val out = File(dir, name)
            FileInputStream(tmp).use { input -> FileOutputStream(out).use { input.copyTo(it) } }
            return Uri.fromFile(out)
        }
    }
}
