package mihon.feature.migration.list.cover

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** A greyscale image, row-major, values 0..255. */
class GrayImage(val width: Int, val height: Int, val px: FloatArray) {
    init {
        require(px.size == width * height)
    }
}

/**
 * Tegaki: measurements for telling a good cover from a poor copy of it. Pure Kotlin so the same
 * numbers come out on every device and in tests; calibrated on 194 real covers from Comick,
 * Atsumaru and MangaDex (see CLAUDE.md, cover picks).
 */
object CoverQuality {

    /** Covers are analysed at most this wide; more detail than this does not show on a phone. */
    const val ANALYSIS_WIDTH = 1200

    /** At or above: real detail at this size. Untouched covers measure 0.48+, enlarged ones 0.29 or less. */
    private const val NATIVE = 0.4
    private val SCALES = doubleArrayOf(1.0, 0.85, 0.7, 0.6, 0.5, 0.42, 0.35, 0.3, 0.25, 0.2)
    private const val MIN_SIDE = 160
    private const val EDGE = 8

    // ---------------------------------------------------------------- resampling

    /** Separable Lanczos-3, widened by the scale factor when shrinking (as Pillow does). */
    fun resize(src: GrayImage, width: Int, height: Int): GrayImage {
        val horizontal = weights(width, src.width)
        val tmp = FloatArray(width * src.height)
        for (y in 0 until src.height) {
            val row = y * src.width
            for (x in 0 until width) {
                val w = horizontal[x]
                var acc = 0f
                for (k in w.values.indices) acc += src.px[row + w.start + k] * w.values[k]
                tmp[y * width + x] = acc
            }
        }
        val vertical = weights(height, src.height)
        val out = FloatArray(width * height)
        for (y in 0 until height) {
            val w = vertical[y]
            for (k in w.values.indices) {
                val v = w.values[k]
                val row = (w.start + k) * width
                val outRow = y * width
                for (x in 0 until width) out[outRow + x] += tmp[row + x] * v
            }
        }
        return GrayImage(width, height, out)
    }

    private class Weights(val start: Int, val values: FloatArray)

    private fun weights(outSize: Int, inSize: Int): Array<Weights> {
        val scale = inSize.toDouble() / outSize
        val filterScale = max(scale, 1.0)
        val support = 3.0 * filterScale
        return Array(outSize) { i ->
            val center = (i + 0.5) * scale
            val lo = max(0, floor(center - support).toInt())
            val hi = min(inSize, ceil(center + support).toInt())
            val values = FloatArray(hi - lo) { k -> lanczos3((lo + k + 0.5 - center) / filterScale).toFloat() }
            val sum = values.sum()
            for (k in values.indices) values[k] /= sum
            Weights(lo, values)
        }
    }

    private fun lanczos3(x: Double): Double {
        val ax = abs(x)
        if (ax < 1e-9) return 1.0
        if (ax >= 3.0) return 0.0
        return 3.0 * sin(PI * ax) * sin(PI * ax / 3.0) / (PI * PI * ax * ax)
    }

    // ---------------------------------------------------------------- real detail

    /** RMS change when the image is shrunk to [scale] and enlarged back; the outer border is ignored. */
    fun roundTripError(g: GrayImage, scale: Double): Double {
        if (scale >= 1.0) return 0.0
        val small = resize(g, max(8, (g.width * scale).roundToInt()), max(8, (g.height * scale).roundToInt()))
        val back = resize(small, g.width, g.height)
        var sum = 0.0
        var n = 0
        for (y in EDGE until g.height - EDGE) {
            for (x in EDGE until g.width - EDGE) {
                val d = g.px[y * g.width + x] - back.px[y * g.width + x]
                sum += d * d
                n++
            }
        }
        return if (n == 0) 0.0 else sqrt(sum / n)
    }

    /**
     * Whether the image holds detail at its own size. Image statistics barely change with scale, so
     * a real image loses about as much in a 0.7 round trip as its half-size copy does (ratio ~0.5
     * to 0.9); an enlarged one loses almost nothing, because the detail a round trip removes was
     * never there (ratio under 0.3).
     */
    fun nativeness(g: GrayImage): Double {
        val half = resize(g, g.width / 2, g.height / 2)
        return roundTripError(g, 0.7) / max(roundTripError(half, 0.7), 1e-6)
    }

    /**
     * The fraction of [g]'s width that is real detail: 1.0 for an untouched image, about 0.5 for
     * one enlarged 2×. Compression does not lower it; [jpegQuality] covers that.
     */
    fun detailScale(g: GrayImage): Double {
        for (scale in SCALES) {
            val x = if (scale == 1.0) {
                g
            } else {
                resize(g, (g.width * scale).roundToInt(), (g.height * scale).roundToInt())
            }
            if (min(x.width, x.height) < MIN_SIDE) return scale
            if (nativeness(x) >= NATIVE) return scale
        }
        return SCALES.last()
    }

    // ---------------------------------------------------------------- compression

    private val STANDARD_LUMA_SUM = intArrayOf(
        16, 11, 10, 16, 24, 40, 51, 61, 12, 12, 14, 19, 26, 58, 60, 55,
        14, 13, 16, 24, 40, 57, 69, 56, 14, 17, 22, 29, 51, 87, 80, 62,
        18, 22, 37, 56, 68, 109, 103, 77, 24, 35, 55, 64, 81, 104, 113, 92,
        49, 64, 78, 87, 103, 121, 120, 101, 72, 92, 95, 98, 112, 100, 103, 99,
    ).sum()

    /**
     * The quality setting a JPEG was saved with (1..100), estimated from its luminance quantisation
     * table against the standard IJG table, as ImageMagick does. Null when [bytes] is not a JPEG.
     */
    fun jpegQuality(bytes: ByteArray): Int? {
        if (bytes.size < 4 || bytes[0] != 0xFF.toByte() || bytes[1] != 0xD8.toByte()) return null
        var i = 2
        while (i + 4 <= bytes.size) {
            if (bytes[i] != 0xFF.toByte()) return null
            val marker = bytes[i + 1].toInt() and 0xFF
            if (marker == 0xD8 || marker in 0xD0..0xD7 || marker == 0x01) {
                i += 2
                continue
            }
            if (marker == 0xDA || marker == 0xD9) return null
            val length = ((bytes[i + 2].toInt() and 0xFF) shl 8) or (bytes[i + 3].toInt() and 0xFF)
            if (marker == 0xDB) {
                var p = i + 4
                val end = min(bytes.size, i + 2 + length)
                while (p < end) {
                    val precision = (bytes[p].toInt() and 0xFF) shr 4
                    val id = bytes[p].toInt() and 0x0F
                    val size = if (precision == 0) 1 else 2
                    if (p + 1 + 64 * size > end) return null
                    if (id == 0) {
                        var sum = 0
                        for (k in 0 until 64) {
                            val at = p + 1 + k * size
                            sum += if (size == 1) {
                                bytes[at].toInt() and 0xFF
                            } else {
                                ((bytes[at].toInt() and 0xFF) shl 8) or (bytes[at + 1].toInt() and 0xFF)
                            }
                        }
                        val s = sum * 100.0 / STANDARD_LUMA_SUM
                        val q = if (s <= 100) (200 - s) / 2 else 5000 / s
                        return q.roundToInt().coerceIn(1, 100)
                    }
                    p += 1 + 64 * size
                }
            }
            i += 2 + length
        }
        return null
    }

    // ---------------------------------------------------------------- colour and identity

    /**
     * Hasler and Süsstrunk's colourfulness of ARGB pixels: about 0 to 10 for greyscale (a manga
     * page), 25 and up for a printed cover.
     */
    fun colourfulness(argb: IntArray): Double {
        if (argb.isEmpty()) return 0.0
        var sRg = 0.0
        var sYb = 0.0
        var qRg = 0.0
        var qYb = 0.0
        for (p in argb) {
            val r = (p shr 16 and 0xFF).toDouble()
            val g = (p shr 8 and 0xFF).toDouble()
            val b = (p and 0xFF).toDouble()
            val rg = r - g
            val yb = 0.5 * (r + g) - b
            sRg += rg
            sYb += yb
            qRg += rg * rg
            qYb += yb * yb
        }
        val n = argb.size
        val mRg = sRg / n
        val mYb = sYb / n
        val sdRg = sqrt(max(0.0, qRg / n - mRg * mRg))
        val sdYb = sqrt(max(0.0, qYb / n - mYb * mYb))
        return hypot(sdRg, sdYb) + 0.3 * hypot(mRg, mYb)
    }

    /** ITU-R 601 luma, as Pillow's "L" mode. */
    fun gray(argb: IntArray, width: Int, height: Int): GrayImage {
        val px = FloatArray(argb.size) { i ->
            val p = argb[i]
            ((p shr 16 and 0xFF) * 299 + (p shr 8 and 0xFF) * 587 + (p and 0xFF) * 114) / 1000f
        }
        return GrayImage(width, height, px)
    }

    /** 256-bit difference hash: the same picture at any size or compression hashes alike. */
    fun differenceHash(g: GrayImage): BooleanArray {
        val small = resize(g, 17, 16)
        return BooleanArray(256) { i ->
            val y = i / 16
            val x = i % 16
            small.px[y * 17 + x + 1] > small.px[y * 17 + x]
        }
    }

    /** Fraction of differing bits; at most [SAME_PICTURE] means the same picture. */
    fun hashDistance(a: BooleanArray, b: BooleanArray): Double =
        a.indices.count { a[it] != b[it] }.toDouble() / a.size

    const val SAME_PICTURE = 0.25
}
