package com.xpanmode.app

import android.graphics.Bitmap
import kotlin.math.abs

/** Menyamakan terang, kontras, dan saturasi foto dengan pratinjau pada saat tombol rana ditekan. */
object PreviewMatch {
    private class Stats(val cdf: FloatArray, val chroma: Float)

    private fun luma(c: Int) = ((c shr 16 and 255) * 77 + (c shr 8 and 255) * 150 + (c and 255) * 29) shr 8

    private fun chroma(c: Int): Int {
        val l = luma(c)
        return abs((c shr 16 and 255) - l) + abs((c shr 8 and 255) - l) + abs((c and 255) - l)
    }

    private fun stats(b: Bitmap): Stats {
        val step = (b.width / 320).coerceAtLeast(1)
        val row = IntArray(b.width)
        val hist = IntArray(256)
        var n = 0
        var sum = 0L
        for (y in 0 until b.height step step) {
            b.getPixels(row, 0, b.width, 0, y, b.width, 1)
            for (x in 0 until b.width step step) {
                hist[luma(row[x])]++
                sum += chroma(row[x])
                n++
            }
        }
        var acc = 0
        val cdf = FloatArray(256) { acc += hist[it]; acc.toFloat() / n }
        return Stats(cdf, sum.toFloat() / n)
    }

    fun apply(src: Bitmap, ref: Bitmap): Bitmap {
        val s = stats(src)
        val t = stats(ref)
        // pemetaan histogram terang: nilai foto -> nilai pratinjau pada persentil yang sama
        var j = 0
        val raw = FloatArray(256) { v ->
            while (j < 255 && t.cdf[j] < s.cdf[v]) j++
            j.toFloat()
        }
        // dihaluskan dan dibatasi supaya gradasi tidak pecah dan noise tidak membesar
        val lut = IntArray(256) { v ->
            var a = 0f
            for (k in -6..6) a += raw[(v + k).coerceIn(0, 255)]
            (a / 13f).coerceIn(v * 0.6f - 8f, v * 1.35f + 6f).toInt().coerceIn(0, 255)
        }
        val out = if (src.isMutable) src else src.copy(Bitmap.Config.ARGB_8888, true) ?: return src
        // saturasi: bandingkan setelah koreksi terang (perkiraan dari nilai tengah)
        val mid = (0..255).firstOrNull { s.cdf[it] >= 0.5f } ?: 128
        val expected = s.chroma * lut[mid] / mid.coerceAtLeast(1)
        val sat = (t.chroma / expected.coerceAtLeast(1f)).coerceIn(0.9f, 1.15f)
        val satQ = (sat * 256).toInt()

        val w = out.width
        val row = IntArray(w)
        for (y in 0 until out.height) {
            out.getPixels(row, 0, w, 0, y, w, 1)
            for (x in 0 until w) {
                val c = row[x]
                val l = luma(c)
                val nl = lut[l]
                // skala terang menjaga rona warna
                val scale = (nl shl 8) / l.coerceAtLeast(1)
                fun map(v: Int) = (nl + ((((v - l) * scale.coerceAtMost(410)) shr 8) * satQ shr 8)).coerceIn(0, 255)
                row[x] = (c and 0xFF000000.toInt()) or (map(c shr 16 and 255) shl 16) or
                    (map(c shr 8 and 255) shl 8) or map(c and 255)
            }
            out.setPixels(row, 0, w, 0, y, w, 1)
        }
        if (out !== src) src.recycle()
        return out
    }
}
