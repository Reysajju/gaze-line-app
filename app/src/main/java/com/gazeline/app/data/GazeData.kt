package com.gazeline.app.data

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToLong

/** One detected object in a frame. Coordinates are pixels in the display (rotated) frame. */
class DetectedObj(val label: String, val box: FloatArray, val score: Float) {
    val left get() = box[0]
    val top get() = box[1]
    val right get() = box[2]
    val bottom get() = box[3]
}

/** Estimated gaze of one person in one frame (pixels in the display frame). */
class PersonGaze(
    val id: Int,
    /** Iris centres of the left and right eye, or null when the eyes are not usable. */
    val eyes: FloatArray?,
    val atCamera: Boolean,
    /** Estimated gaze target point, or null when confidence is too low (no line). */
    val target: FloatArray?,
    /** Label of the object the line ends on, or null. */
    val obj: String?,
    /** Where the drawn line ends (target, object edge or clipped frame edge). */
    val end: FloatArray?,
    /** True when the line was clipped at the frame edge (renderer fades it). */
    val clipped: Boolean,
    val confidence: Float,
)

class FrameData(
    val t: Double,
    val scene: Int,
    val objects: List<DetectedObj>,
    val people: List<PersonGaze>,
)

class VideoMeta(
    val file: String,
    val width: Int,
    val height: Int,
    val fps: Float,
    val rotation: Int,
    val duration: Double,
    val frameCount: Int,
    val sha256: String,
)

class PersonInfo(val id: Int, val color: Int)

/** Everything the player and the exporter need. One instance per processed video. */
class GazeData(val video: VideoMeta, val people: List<PersonInfo>, val frames: List<FrameData>) {

    /** Binary search: the last frame with t <= time, or -1. */
    fun frameIndexAt(time: Double): Int {
        var lo = 0
        var hi = frames.size - 1
        var ans = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (frames[mid].t <= time) { ans = mid; lo = mid + 1 } else hi = mid - 1
        }
        return ans
    }

    fun frameAt(time: Double): FrameData? {
        val i = frameIndexAt(time)
        return if (i < 0) null else frames[i]
    }

    fun toJson(): String {
        val sb = StringBuilder(64 * frames.size + 512)
        sb.append("{\"version\":1,\"video\":{")
        sb.append("\"file\":").append(JSONObject.quote(video.file))
        sb.append(",\"width\":").append(video.width).append(",\"height\":").append(video.height)
        sb.append(",\"fps\":").append(video.fps).append(",\"rotation\":").append(video.rotation)
        sb.append(",\"duration\":").append(fmt(video.duration)).append(",\"frame_count\":").append(video.frameCount)
        sb.append(",\"sha256\":").append(JSONObject.quote(video.sha256)).append("},\"people\":[")
        for ((i, p) in people.withIndex()) {
            if (i > 0) sb.append(',')
            sb.append("{\"id\":").append(p.id).append(",\"color\":").append(p.color).append('}')
        }
        sb.append("],\"frames\":[")
        for ((i, f) in frames.withIndex()) {
            if (i > 0) sb.append(',')
            sb.append("{\"t\":").append(fmt(f.t)).append(",\"scene\":").append(f.scene)
            sb.append(",\"objects\":[")
            for ((j, o) in f.objects.withIndex()) {
                if (j > 0) sb.append(',')
                sb.append("{\"label\":").append(JSONObject.quote(o.label)).append(",\"box\":[")
                sb.append(fmt(o.box[0].toFloat())).append(',').append(fmt(o.box[1].toFloat())).append(',')
                sb.append(fmt(o.box[2].toFloat())).append(',').append(fmt(o.box[3].toFloat()))
                sb.append("],\"score\":").append(fmt(o.score)).append('}')
            }
            sb.append("],\"people\":[")
            for ((j, p) in f.people.withIndex()) {
                if (j > 0) sb.append(',')
                sb.append("{\"id\":").append(p.id)
                sb.append(",\"eyes\":").append(p.eyes?.let { pts(it) } ?: "null")
                sb.append(",\"at_camera\":").append(p.atCamera)
                sb.append(",\"target\":").append(p.target?.let { pt(it) } ?: "null")
                sb.append(",\"object\":").append(p.obj?.let { JSONObject.quote(it) } ?: "null")
                sb.append(",\"end\":").append(p.end?.let { pt(it) } ?: "null")
                sb.append(",\"clipped\":").append(p.clipped)
                sb.append(",\"confidence\":").append(fmt(p.confidence)).append('}')
            }
            sb.append("]}")
        }
        sb.append("]}")
        return sb.toString()
    }

    companion object {
        private fun fmt(v: Float): String = if (v.isNaN() || v.isInfinite()) "0" else {
            val r = (v * 1000).roundToLong()
            if (r % 1000 == 0L) (r / 1000).toString() else (r / 1000.0).toString()
        }

        private fun fmt(v: Double): String = fmt(v.toFloat())

        private fun pt(p: FloatArray): String = "[" + fmt(p[0]) + "," + fmt(p[1]) + "]"

        private fun pts(p: FloatArray): String = "[" + pt(floatArrayOf(p[0], p[1])) + "," + pt(floatArrayOf(p[2], p[3])) + "]"

        fun fromJson(text: String): GazeData {
            val root = JSONObject(text)
            val v = root.getJSONObject("video")
            val meta = VideoMeta(
                file = v.optString("file"),
                width = v.optInt("width"), height = v.optInt("height"),
                fps = v.optDouble("fps", 30.0).toFloat(), rotation = v.optInt("rotation"),
                duration = v.optDouble("duration"), frameCount = v.optInt("frame_count", 0),
                sha256 = v.optString("sha256"),
            )
            val people = ArrayList<PersonInfo>()
            val pa = root.optJSONArray("people") ?: JSONArray()
            for (i in 0 until pa.length()) {
                val o = pa.getJSONObject(i)
                people.add(PersonInfo(o.optInt("id"), o.optInt("color")))
            }
            val frames = ArrayList<FrameData>()
            val fa = root.getJSONArray("frames")
            for (i in 0 until fa.length()) {
                val f = fa.getJSONObject(i)
                val objs = ArrayList<DetectedObj>()
                val oa = f.optJSONArray("objects") ?: JSONArray()
                for (j in 0 until oa.length()) {
                    val o = oa.getJSONObject(j)
                    val b = o.getJSONArray("box")
                    objs.add(DetectedObj(o.optString("label"), floatArrayOf(b.getDouble(0).toFloat(), b.getDouble(1).toFloat(), b.getDouble(2).toFloat(), b.getDouble(3).toFloat()), o.optDouble("score", 0.0).toFloat()))
                }
                val ps = ArrayList<PersonGaze>()
                val pea = f.optJSONArray("people") ?: JSONArray()
                for (j in 0 until pea.length()) {
                    val p = pea.getJSONObject(j)
                    ps.add(PersonGaze(
                        id = p.optInt("id"),
                        eyes = p.optJSONArray("eyes")?.let { a -> floatArrayOf(a.getJSONArray(0).getDouble(0).toFloat(), a.getJSONArray(0).getDouble(1).toFloat(), a.getJSONArray(1).getDouble(0).toFloat(), a.getJSONArray(1).getDouble(1).toFloat()) },
                        atCamera = p.optBoolean("at_camera"),
                        target = p.optJSONArray("target")?.let { a -> floatArrayOf(a.getDouble(0).toFloat(), a.getDouble(1).toFloat()) },
                        obj = if (p.isNull("object")) null else p.optString("object"),
                        end = p.optJSONArray("end")?.let { a -> floatArrayOf(a.getDouble(0).toFloat(), a.getDouble(1).toFloat()) },
                        clipped = p.optBoolean("clipped"),
                        confidence = p.optDouble("confidence", 0.0).toFloat(),
                    ))
                }
                frames.add(FrameData(f.optDouble("t"), f.optInt("scene"), objs, ps))
            }
            return GazeData(meta, people, frames)
        }
    }
}
