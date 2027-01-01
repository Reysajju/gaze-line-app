package com.gazeline.app.util

import android.graphics.Bitmap
import android.media.Image
import java.nio.ByteBuffer

/** YUV_420_888 <-> ARGB conversions for MediaCodec images (BT.601 limited range). */
object Yuv {

    private fun bytes(b: ByteBuffer): ByteArray {
        val d = b.duplicate()
        val arr = ByteArray(d.remaining())
        d.get(arr)
        return arr
    }

    /** Converts a decoder output image to ARGB pixels (w*h ints, row-major). */
    fun toArgb(image: Image): IntArray {
        val crop = image.cropRect
        val w = crop.width()
        val h = crop.height()
        val yP = image.planes[0]; val uP = image.planes[1]; val vP = image.planes[2]
        val y = bytes(yP.buffer); val u = bytes(uP.buffer); val v = bytes(vP.buffer)
        val yRow = yP.rowStride; val uRow = uP.rowStride; val vRow = vP.rowStride
        val yPix = yP.pixelStride; val uPix = uP.pixelStride; val vPix = vP.pixelStride
        val yOff = crop.top * yRow + crop.left * yPix
        val uOff = (crop.top shr 1) * uRow + (crop.left shr 1) * uPix
        val vOff = (crop.top shr 1) * vRow + (crop.left shr 1) * vPix
        val out = IntArray(w * h)
        var o = 0
        for (j in 0 until h) {
            val yBase = yOff + j * yRow
            val cBase = (j shr 1) * uRow
            val cBaseV = (j shr 1) * vRow
            var i = 0
            while (i < w) {
                val Y = y[yBase + i * yPix].toInt() and 255
                val U = u[uOff + cBase + (i shr 1) * uPix].toInt() and 255
                val V = v[vOff + cBaseV + (i shr 1) * vPix].toInt() and 255
                var C = Y - 16; if (C < 0) C = 0
                val D = U - 128
                val E = V - 128
                var R = (298 * C + 409 * E + 128) shr 8
                var G = (298 * C - 100 * D - 208 * E + 128) shr 8
                var B = (298 * C + 516 * D + 128) shr 8
                if (R > 255) R = 255 else if (R < 0) R = 0
                if (G > 255) G = 255 else if (G < 0) G = 0
                if (B > 255) B = 255 else if (B < 0) B = 0
                out[o++] = (0xFF shl 24) or (R shl 16) or (G shl 8) or B
                i++
            }
        }
        return out
    }

    /** Writes ARGB pixels (w*h) into an encoder input image (planar or semi-planar layout). */
    fun writeArgb(image: Image, argb: IntArray, w: Int, h: Int) {
        val yP = image.planes[0]; val uP = image.planes[1]; val vP = image.planes[2]
        val yB = yP.buffer; val uB = uP.buffer; val vB = vP.buffer
        val yRow = yP.rowStride; val uRow = uP.rowStride; val vRow = vP.rowStride
        val yPix = yP.pixelStride; val uPix = uP.pixelStride; val vPix = vP.pixelStride
        val cw = (w + 1) shr 1
        val ch = (h + 1) shr 1
        var idx = 0
        for (j in 0 until h) {
            val base = j * yRow
            var i = 0
            while (i < w) {
                val p = argb[idx + i]
                val r = p shr 16 and 255; val g = p shr 8 and 255; val b = p and 255
                val y = ((66 * r + 129 * g + 25 * b + 128) shr 8) + 16
                yB.put(base + i * yPix, y.toByte())
                i++
            }
            idx += w
        }
        for (j in 0 until ch) {
            val baseU = j * uRow; val baseV = j * vRow
            var i = 0
            while (i < cw) {
                // average the 2x2 block for chroma
                val x0 = i * 2; val y0 = j * 2
                var r = 0; var g = 0; var b = 0; var n = 0
                var dy = 0
                while (dy < 2 && y0 + dy < h) {
                    var dx = 0
                    while (dx < 2 && x0 + dx < w) {
                        val p = argb[(y0 + dy) * w + x0 + dx]
                        r += p shr 16 and 255; g += p shr 8 and 255; b += p and 255; n++
                        dx++
                    }
                    dy++
                }
                r /= n; g /= n; b /= n
                val uu = (((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128).coerceIn(0, 255)
                val vv = (((112 * r - 94 * g - 18 * b + 128) shr 8) + 128).coerceIn(0, 255)
                uB.put(baseU + i * uPix, uu.toByte())
                vB.put(baseV + i * vPix, vv.toByte())
                i++
            }
        }
    }

    fun toBitmap(argb: IntArray, w: Int, h: Int): Bitmap =
        Bitmap.createBitmap(argb, w, h, Bitmap.Config.ARGB_8888)

    fun toArgb(bitmap: Bitmap): IntArray {
        val out = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(out, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return out
    }
}
