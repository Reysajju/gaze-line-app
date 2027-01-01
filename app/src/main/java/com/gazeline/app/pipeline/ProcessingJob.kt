package com.gazeline.app.pipeline

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import com.gazeline.app.data.DetectedObj
import com.gazeline.app.data.FrameData
import com.gazeline.app.data.GazeData
import com.gazeline.app.data.PersonGaze
import com.gazeline.app.data.PersonInfo
import com.gazeline.app.data.VideoMeta
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Processes one video end-to-end (decode -> faces -> gaze -> objects -> JSON) on a worker
 * thread. Progress and completion are delivered on the main thread. Cancellation is cooperative.
 */
class ProcessingJob(private val appContext: Context, private val videoFile: File, private val displayName: String) {

    interface Listener {
        fun onProgress(done: Int, total: Int, etaMs: Long)
        fun onDone(data: GazeData, jsonFile: File, cached: Boolean)
        fun onError(t: Throwable)
        fun onCancelled()
    }

    private val cancelled = AtomicBoolean(false)
    private val main = Handler(Looper.getMainLooper())
    private var thread: Thread? = null

    fun start(listener: Listener) {
        thread = Thread({
            try {
                run(listener)
            } catch (t: Throwable) {
                if (cancelled.get()) main.post { listener.onCancelled() } else main.post { listener.onError(t) }
            }
        }, "gaze-process").apply { isDaemon = true; start() }
    }

    fun cancel() = cancelled.set(true)

    fun cancelJoin() {
        cancelled.set(true)
        thread?.join(2000)
    }

    private fun run(listener: Listener) {
        val sha = sha256(videoFile)
        val dir = File(appContext.filesDir, "gaze").apply { mkdirs() }
        val jsonFile = File(dir, "$sha.json")
        if (jsonFile.exists() && jsonFile.length() > 20) {
            val data = GazeData.fromJson(jsonFile.readText())
            main.post { listener.onDone(data, jsonFile, true) }
            return
        }
        FrameDecoder(videoFile.absolutePath).use { decoder ->
            val info = decoder.info
            val dw = info.displayWidth
            val dh = info.displayHeight
            val estimator = GazeEstimator(dw, dh)
            val tracker = PersonTracker()
            val cuts = SceneCutDetector()
            val frames = ArrayList<FrameData>(maxOf(16, info.estimatedFrameCount))
            val total = maxOf(1, info.estimatedFrameCount)
            var lastObjects: List<DetectedObj> = emptyList()
            var frameIndex = 0
            var lastTsUs = -1L
            var maxId = 0
            var thumbnail: IntArray = IntArray(0)
            var pixelBuf: IntArray = IntArray(0)
            val startNs = System.nanoTime()
            FaceAnalyzer(appContext).use { faces ->
                ObjectDetectorRunner(appContext, dw, dh).use { objects ->
                    while (!cancelled.get()) {
                        val f = decoder.nextFrame(PROCESS_LONG_SIDE) ?: break
                        val pts = f.first
                        val bmp = f.second
                        val tsUs = if (pts <= lastTsUs) lastTsUs + 1 else pts
                        lastTsUs = tsUs
                        val t = tsUs / 1e6

                        // scene cut (cheap luma histogram of a strided thumbnail)
                        val bw = bmp.width; val bh = bmp.height
                        if (pixelBuf.size < bw * bh) pixelBuf = IntArray(bw * bh)
                        bmp.getPixels(pixelBuf, 0, bw, 0, 0, bw, bh)
                        val stride = maxOf(1, (bw * bh) / 2304)
                        val n = (bw * bh + stride - 1) / stride
                        if (thumbnail.size < n) thumbnail = IntArray(n)
                        var k = 0
                        var s = 0
                        while (s < bw * bh && k < n) { thumbnail[k++] = pixelBuf[s]; s += stride }
                        val cut = cuts.update(thumbnail.copyOf(k), t)
                        if (cut) { tracker.reset(); lastObjects = emptyList() }

                        // faces + gaze
                        val observations = faces.analyze(bmp, tsUs)
                        val estimates = observations.map { estimator.estimate(it) }
                        val tracks = tracker.update(estimates.map { it.bbox })
                        val people = ArrayList<PersonGaze>(estimates.size)
                        for (i in estimates.indices) {
                            val est = estimates[i]
                            val track = tracks[i]
                            val snap = track.state.update(est, t, dw.toFloat())
                            var target: FloatArray? = null
                            var end: FloatArray? = null
                            var label: String? = null
                            var clipped = false
                            if (snap.lineOn && !snap.atCamera) {
                                target = snap.target
                                val r = ObjectSnap.resolve(snap.eyeL, snap.eyeR, snap.target, lastObjects, dw.toFloat(), dh.toFloat())
                                end = r.end; label = r.label; clipped = r.clipped
                            }
                            val eyes = if (snap.eyeL != null && snap.eyeR != null) floatArrayOf(snap.eyeL[0], snap.eyeL[1], snap.eyeR[0], snap.eyeR[1]) else null
                            people.add(PersonGaze(track.id, eyes, snap.atCamera, target, label, end, clipped, est.confidence))
                            if (track.id > maxId) maxId = track.id
                        }

                        // objects every N-th frame, carried forward in between
                        if (frameIndex % OBJECT_EVERY_N == 0) lastObjects = objects.detect(bmp, tsUs)
                        frames.add(FrameData(t, cuts.scene, lastObjects, people))
                        bmp.recycle()
                        frameIndex++
                        if (frameIndex % PROGRESS_EVERY == 0) {
                            val perFrameNs = (System.nanoTime() - startNs) / frameIndex
                            val remaining = maxOf(0, total - frameIndex)
                            val done = frameIndex; val etaMs = remaining * perFrameNs / 1_000_000L
                            main.post { listener.onProgress(done, total, etaMs) }
                        }
                    }
                }
            }
            if (cancelled.get()) { main.post { listener.onCancelled() }; return }
            val people = (1..maxId).map { PersonInfo(it, PersonColors.colorFor(it)) }
            val meta = VideoMeta(displayName, dw, dh, info.fps, info.rotation, info.durationSec, frames.size, sha)
            val data = GazeData(meta, people, frames)
            jsonFile.writeText(data.toJson())
            RecentStore.add(appContext, sha, displayName, videoFile.absolutePath, info.durationSec)
            main.post { listener.onDone(data, jsonFile, false) }
        }
    }

    companion object {
        const val PROCESS_LONG_SIDE = 960
        const val OBJECT_EVERY_N = 2
        const val PROGRESS_EVERY = 4

        fun sha256(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            FileInputStream(file).use { input ->
                val buf = ByteArray(1 shl 20)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
