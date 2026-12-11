package eu.kanade.tachiyomi.ui.reader.viewer.pager

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Tegaki: makes the enlarged picture of a speech bubble, on ARGB pixels. */
internal object BubbleImage {

    /**
     * The area from ([x0], [y0]) to ([x1], [y1]) of a [w] x [h] picture, resized to [outW] x [outH]
     * with a Catmull-Rom filter, which keeps lettering crisper than the usual bilinear one. Past
     * the picture's edges, its edge pixels repeat.
     */
    fun resize(
        src: IntArray,
        w: Int,
        h: Int,
        x0: Float,
        y0: Float,
        x1: Float,
        y1: Float,
        outW: Int,
        outH: Int,
    ): IntArray {
        val xs = Taps(x0, x1, w, outW)
        val ys = Taps(y0, y1, h, outH)
        // Across, only the rows needed
        val rows = ys.last - ys.first + 1
        val mid = FloatArray(outW * rows * 3)
        for (row in 0 until rows) {
            val line = (ys.first + row) * w
            var o = row * outW * 3
            for (x in 0 until outW) {
                var r = 0f
                var g = 0f
                var b = 0f
                for (k in 0 until xs.count) {
                    val c = src[line + xs.index[x * xs.count + k]]
                    val f = xs.weight[x * xs.count + k]
                    r += f * (c shr 16 and 0xFF)
                    g += f * (c shr 8 and 0xFF)
                    b += f * (c and 0xFF)
                }
                mid[o++] = r
                mid[o++] = g
                mid[o++] = b
            }
        }
        val out = IntArray(outW * outH)
        for (y in 0 until outH) {
            for (x in 0 until outW) {
                var r = 0f
                var g = 0f
                var b = 0f
                for (k in 0 until ys.count) {
                    val i = ((ys.index[y * ys.count + k] - ys.first) * outW + x) * 3
                    val f = ys.weight[y * ys.count + k]
                    r += f * mid[i]
                    g += f * mid[i + 1]
                    b += f * mid[i + 2]
                }
                out[y * outW + x] = argb(r, g, b)
            }
        }
        return out
    }

    /** Which source pixels make up each output pixel along one axis, and how much of each. */
    private class Taps(from: Float, to: Float, size: Int, out: Int) {
        private val step = (to - from) / out

        // Widened when shrinking, so nothing is skipped
        private val spread = max(1f, step)
        val count = 2 * ceil(2f * spread).toInt() + 1
        val index = IntArray(out * count)
        val weight = FloatArray(out * count)
        val first: Int
        val last: Int

        init {
            for (o in 0 until out) {
                val at = from + (o + 0.5f) * step - 0.5f
                val base = floor(at).toInt() - count / 2
                var sum = 0f
                for (k in 0 until count) {
                    val f = catmullRom((base + k - at) / spread)
                    weight[o * count + k] = f
                    index[o * count + k] = (base + k).coerceIn(0, size - 1)
                    sum += f
                }
                for (k in 0 until count) weight[o * count + k] /= sum
            }
            first = index.min()
            last = index.max()
        }
    }

    private fun catmullRom(at: Float): Float {
        val d = abs(at)
        return when {
            d < 1f -> 1.5f * d * d * d - 2.5f * d * d + 1f
            d < 2f -> -0.5f * d * d * d + 2.5f * d * d - 4f * d + 2f
            else -> 0f
        }
    }

    /**
     * Cleans lettering up in place: strokes sharpened over [radius] pixels, then paper nudged
     * toward white and ink toward black. Partly, so it keeps its smooth edges, and only where the
     * page is grey, so colour is left alone.
     */
    fun clean(pixels: IntArray, w: Int, h: Int, radius: Int) {
        val src = pixels.copyOf()
        for (y in 0 until h) {
            val up = max(0, y - radius) * w
            val down = min(h - 1, y + radius) * w
            for (x in 0 until w) {
                val i = y * w + x
                val c = src[i]
                val a = src[up + x]
                val b = src[down + x]
                val l = src[y * w + max(0, x - radius)]
                val r = src[y * w + min(w - 1, x + radius)]
                fun channel(shift: Int): Float {
                    val v = (c shr shift and 0xFF).toFloat()
                    val around = ((a shr shift and 0xFF) + (b shr shift and 0xFF) + (l shr shift and 0xFF) + (r shr shift and 0xFF)) / 4f
                    return (v + SHARPEN * (v - around)).coerceIn(0f, 255f)
                }
                val red = channel(16)
                val green = channel(8)
                val blue = channel(0)
                val chroma = (max(max(red, green), blue) - min(min(red, green), blue)) / 255f
                val mix = GRADE * (1f - smoothstep(0.06f, 0.18f, chroma))
                val luma = (0.2126f * red + 0.7152f * green + 0.0722f * blue) / 255f
                val graded = 255f * smoothstep(0.06f, 0.94f, luma)
                pixels[i] = argb(
                    red + (graded - red) * mix,
                    green + (graded - green) * mix,
                    blue + (graded - blue) * mix,
                )
            }
        }
    }

    /** Makes everything outside the bubble's shape, a [maskW] x [maskH] mask over it all, see-through. */
    fun cutOut(pixels: IntArray, w: Int, h: Int, mask: ByteArray, maskW: Int, maskH: Int) {
        for (y in 0 until h) {
            val my = ((y + 0.5f) / h * maskH - 0.5f).coerceIn(0f, maskH - 1f)
            val y0 = my.toInt()
            val y1 = min(maskH - 1, y0 + 1)
            val fy = my - y0
            for (x in 0 until w) {
                val mx = ((x + 0.5f) / w * maskW - 0.5f).coerceIn(0f, maskW - 1f)
                val x0 = mx.toInt()
                val x1 = min(maskW - 1, x0 + 1)
                val fx = mx - x0
                val top = at(mask, y0 * maskW + x0) * (1 - fx) + at(mask, y0 * maskW + x1) * fx
                val bottom = at(mask, y1 * maskW + x0) * (1 - fx) + at(mask, y1 * maskW + x1) * fx
                val cover = smoothstep(0.4f, 0.6f, (top * (1 - fy) + bottom * fy) / 255f)
                val i = y * w + x
                pixels[i] = (pixels[i] and 0xFFFFFF) or ((cover * 255f).roundToInt() shl 24)
            }
        }
    }

    private fun at(mask: ByteArray, i: Int) = (mask[i].toInt() and 0xFF).toFloat()

    private fun argb(r: Float, g: Float, b: Float): Int =
        (0xFF shl 24) or (byte(r) shl 16) or (byte(g) shl 8) or byte(b)

    private fun byte(v: Float) = v.roundToInt().coerceIn(0, 255)

    private fun smoothstep(from: Float, to: Float, v: Float): Float {
        val t = ((v - from) / (to - from)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private const val SHARPEN = 0.4f
    private const val GRADE = 0.6f
}
