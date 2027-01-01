package com.gazeline.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GazeDataTest {
    private fun sample(): GazeData {
        val meta = VideoMeta("clip.mp4", 1920, 1080, 30f, 0, 2.0, 60, "abc")
        val people = listOf(PersonInfo(1, 0xFF22D3EE.toInt()))
        val frames = listOf(
            FrameData(0.0, 0, listOf(DetectedObj("cup", floatArrayOf(120f, 300f, 300f, 460f), 0.81f)),
                listOf(PersonGaze(1, floatArrayOf(812.4f, 400f, 868f, 402f), false, floatArrayOf(1300f, 720f), "cup", floatArrayOf(296f, 500f), false, 0.82f))),
            FrameData(0.033, 0, emptyList(),
                listOf(PersonGaze(1, null, false, null, null, null, false, 0f))),
            FrameData(1.5, 1, emptyList(), listOf(PersonGaze(1, floatArrayOf(10f, 10f, 20f, 10f), true, null, null, null, false, 1f))),
        )
        return GazeData(meta, people, frames)
    }

    @Test fun `json round trip keeps every field`() {
        val text = sample().toJson()
        val back = GazeData.fromJson(text)
        assertEquals("clip.mp4", back.video.file)
        assertEquals(1920, back.video.width)
        assertEquals(60, back.video.frameCount)
        assertEquals(1, back.people.size)
        assertEquals(3, back.frames.size)
        val p = back.frames[0].people[0]
        assertEquals(1, p.id)
        assertEquals(812.4f, p.eyes!![0], 0.01f)
        assertEquals("cup", p.obj)
        assertEquals(296f, p.end!![0], 0.01f)
        assertEquals(0.82f, p.confidence, 0.001f)
        assertEquals("cup", back.frames[0].objects[0].label)
        assertEquals(460f, back.frames[0].objects[0].bottom, 0.01f)
        assertNull(back.frames[1].people[0].eyes)
        assertNull(back.frames[1].people[0].target)
        assertTrue(back.frames[2].people[0].atCamera)
    }

    @Test fun `frame lookup by time picks the last frame at or before t`() {
        val d = sample()
        assertEquals(0, d.frameIndexAt(0.0))
        assertEquals(0, d.frameIndexAt(0.02))
        assertEquals(1, d.frameIndexAt(0.033))
        assertEquals(1, d.frameIndexAt(0.9))
        assertEquals(2, d.frameIndexAt(5.0))
        assertEquals(-1, d.frameIndexAt(-1.0))
    }
}
