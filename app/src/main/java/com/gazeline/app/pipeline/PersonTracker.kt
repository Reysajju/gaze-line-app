package com.gazeline.app.pipeline

/** Colours assigned to people by id (index = (id - 1) % size). ARGB ints. */
object PersonColors {
    val PALETTE = intArrayOf(
        0xFF22D3EE.toInt(), // cyan
        0xFFFBBF24.toInt(), // amber
        0xFFF472B6.toInt(), // pink
        0xFF4ADE80.toInt(), // green
        0xFFA78BFA.toInt(), // violet
        0xFFFB7185.toInt(), // rose
        0xFF38BDF8.toInt(), // sky
        0xFFF97316.toInt(), // orange
    )

    fun colorFor(id: Int): Int = PALETTE[((id - 1).mod(PALETTE.size))]
}

/**
 * Keeps a stable id per face across frames using bounding-box overlap (IoU).
 * Reset at scene cuts; ids then restart at 1 so the UI only shows the people of a scene.
 */
class PersonTracker {
    class Track(val id: Int, var bbox: FloatArray, var missed: Int = 0) {
        val state = PersonState()
    }

    private val tracks = ArrayList<Track>()
    private var nextId = 1

    /** @return for every box (same order) the track it belongs to (created if new). */
    fun update(boxes: List<FloatArray>): List<Track> {
        val used = BooleanArray(tracks.size)
        val match = IntArray(boxes.size) { -1 }
        val cands = ArrayList<Triple<Float, Int, Int>>(tracks.size * boxes.size)
        for (ti in tracks.indices) for (di in boxes.indices) {
            val v = iou(tracks[ti].bbox, boxes[di])
            if (v >= 0.2f) cands.add(Triple(v, ti, di))
        }
        cands.sortByDescending { it.first }
        for (c in cands) {
            if (used[c.second] || match[c.third] >= 0) continue
            used[c.second] = true
            match[c.third] = c.second
        }
        val out = ArrayList<Track>(boxes.size)
        for (di in boxes.indices) {
            val ti = match[di]
            if (ti >= 0) {
                val tr = tracks[ti]
                tr.bbox = boxes[di]; tr.missed = 0
                out.add(tr)
            } else {
                val tr = Track(nextId++, boxes[di])
                tracks.add(tr)
                out.add(tr)
            }
        }
        val it = tracks.iterator()
        while (it.hasNext()) {
            val tr = it.next()
            val matchedNow = out.any { it === tr }
            if (!matchedNow && ++tr.missed > MAX_MISSED) it.remove()
        }
        return out
    }

    /** Ids of tracks that were just removed (for the UI list). */
    fun reset() {
        tracks.clear()
        nextId = 1
    }

    fun people(): List<Pair<Int, Int>> = tracks.map { it.id to PersonColors.colorFor(it.id) }.sortedBy { it.first }

    private fun iou(a: FloatArray, b: FloatArray): Float {
        val ix = maxOf(0f, minOf(a[2], b[2]) - maxOf(a[0], b[0]))
        val iy = maxOf(0f, minOf(a[3], b[3]) - maxOf(a[1], b[1]))
        val inter = ix * iy
        if (inter <= 0f) return 0f
        val areaA = (a[2] - a[0]) * (a[3] - a[1])
        val areaB = (b[2] - b[0]) * (b[3] - b[1])
        return inter / (areaA + areaB - inter)
    }

    companion object { const val MAX_MISSED = 10 }
}
