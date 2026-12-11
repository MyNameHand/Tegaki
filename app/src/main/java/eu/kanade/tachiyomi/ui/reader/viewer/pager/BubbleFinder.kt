/*
 * Tegaki: finding speech bubbles, adapted from BubbleZoom, InkMap and PanelZoom in Foldchiyomi
 * (https://github.com/GarrettKK/Foldchiyomi, Apache-2.0), part of its copy of webgpuviewer
 * (https://github.com/mpreg-ca/webgpuviewer). Changed to read a picture of the page as it is on
 * screen rather than WebGPU images, and to be stricter about what counts as a bubble: its paper
 * has to be evenly white, and lettering is asked for even where one was tapped.
 *
 * MIT License
 *
 * Copyright (c) 2026 w
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */
package eu.kanade.tachiyomi.ui.reader.viewer.pager

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * A small greyscale copy of a page: one byte of brightness per pixel. Built with the darkest of
 * each cell's samples rather than their average, so a bubble's thin outline survives the shrink.
 */
internal class InkMap(val luma: ByteArray, val width: Int, val height: Int) {

    operator fun get(i: Int): Int = luma[i].toInt() and 0xFF

    companion object {
        /** Longest side of the map, about what a bubble needs to keep its outline and text. */
        private const val MAX_SIDE = 1280

        /** From the [width] x [height] area at ([left], [top]) of ARGB [pixels], [stride] wide. */
        fun from(pixels: IntArray, stride: Int, left: Int, top: Int, width: Int, height: Int): InkMap {
            val scale = min(1f, MAX_SIDE.toFloat() / max(width, height))
            val w = max(1, (width * scale).roundToInt())
            val h = max(1, (height * scale).roundToInt())
            val stepX = width.toFloat() / w
            val stepY = height.toFloat() / h
            val luma = ByteArray(w * h)
            for (y in 0 until h) {
                val row0 = (top + min(height - 1, (y * stepY).toInt())) * stride + left
                val row1 = (top + min(height - 1, ((y + 0.5f) * stepY).toInt())) * stride + left
                for (x in 0 until w) {
                    val x0 = min(width - 1, (x * stepX).toInt())
                    val x1 = min(width - 1, ((x + 0.5f) * stepX).toInt())
                    val darkest = min(
                        min(luma(pixels[row0 + x0]), luma(pixels[row0 + x1])),
                        min(luma(pixels[row1 + x0]), luma(pixels[row1 + x1])),
                    )
                    luma[y * w + x] = darkest.toByte()
                }
            }
            return InkMap(luma, w, h)
        }

        private fun luma(argb: Int): Int =
            ((argb shr 16 and 0xFF) + 2 * (argb shr 8 and 0xFF) + (argb and 0xFF)) shr 2
    }
}

/** Finds the speech bubbles on a page. */
internal object BubbleFinder {

    /** A bubble found on an [InkMap]: its bounds there, and its shape within them (255 inside). */
    class Found(val x0: Int, val y0: Int, val width: Int, val height: Int, val mask: ByteArray) {
        val centerX get() = x0 + width / 2
        val bottom get() = y0 + height

        /** Whether these are the same bubble, found from two places. */
        fun isSame(other: Found): Boolean {
            val across = min(x0 + width, other.x0 + other.width) - max(x0, other.x0)
            val down = min(bottom, other.bottom) - max(y0, other.y0)
            if (across <= 0 || down <= 0) return false
            return across * down > 0.5f * min(width * height, other.width * other.height)
        }
    }

    /** Which side of the map, if any, a bubble may run off: the seam side of a spread's page. */
    enum class OpenEdge { NONE, LEFT, RIGHT }

    /** A bubble is at least this bright where it was tapped, out of 255. */
    private const val MIN_SEED_LUMA = 165

    /** What counts as the bubble's own paper, relative to the brightness where it was tapped. */
    private const val PAPER_FRACTION = 0.82f

    /** What counts as a letter's ink, relative to the paper's brightness. */
    private const val INK_FRACTION = 0.6f

    /** How far a tap on the lettering looks for the paper around it, in map pixels. */
    private const val SEED_RADIUS = 10

    /** Largest share of the page a bubble may take; past this it's a white panel. */
    private const val MAX_AREA = 0.12f

    /** Share of a bubble's area its lettering takes, at least and at most. */
    private const val MIN_INK = 0.015f
    private const val MAX_INK = 0.45f

    /** Largest single mark inside a bubble, as a share of it: a letter or a line of them. */
    private const val MAX_MARK = 0.2f

    /**
     * How round a bubble is at least, once [CLOSE] has smoothed it: 1 for a circle, about 0.65
     * with a long tail, under 0.4 for a spiky one or two joined by a neck. Lettering laid over
     * artwork, flooded through its white halo, stays near 0.2.
     */
    private const val MIN_COMPACTNESS = 0.33f

    /** Share of its bounds a bubble fills at least; two joined by a neck fill about a third. */
    private const val MIN_FILL = 0.3f

    /**
     * Map pixels the shape is closed over before it is measured or cut out: lettering that runs
     * into the outline would otherwise bite a notch out of the bubble.
     */
    private const val CLOSE = 3

    /** Map pixels added around the bubble, so its own outline comes with it. */
    private const val OUTLINE = 2

    /**
     * Share of a bubble's paper that is about as bright as its brightest: a bubble is evenly
     * white, where artwork is shaded.
     */
    private const val MIN_EVEN_PAPER = 0.8f
    private const val EVEN_FRACTION = 0.94f

    /** A smaller mark is a speck, and lettering any shorter couldn't be read: it's shading. */
    private const val MIN_LETTER_SIZE = 3
    private const val MIN_LETTER_HEIGHT = 6

    /** How many dots a tapped bubble may have besides its letters. */
    private const val MAX_DOTS = 3

    /** Share of the letters of about one height, when there are only a few and when there are many. */
    private const val FEW_LETTERS = 8
    private const val FEW_ALIKE = 0.7f
    private const val MANY_ALIKE = 0.55f

    /** How bright the paper is that [findAll] looks for, brightest first. */
    private val PAPER_LEVELS = intArrayOf(209, 170)

    /** Room around the bubble's bounds for [CLOSE] and [OUTLINE] to grow into. */
    private const val PAD = 4

    private const val MIN_PAPER = 200
    private const val MIN_WIDTH = 0.03f
    private const val MIN_HEIGHT = 0.02f

    /**
     * The bubble around map pixel ([x], [y]): the bright paper there, flooded up to the dark
     * outline that closes it, its lettering filled in and its outline added back. Null for
     * anything that doesn't look like one: open to the page's edge, too big, too thin, unevenly
     * lit, or with nothing written in it. [strict], for bubbles nobody pointed at, also asks for
     * a few letters side by side.
     */
    fun find(
        map: InkMap,
        x: Int,
        y: Int,
        openEdge: OpenEdge = OpenEdge.NONE,
        strict: Boolean = false,
    ): Found? {
        val w = map.width
        val h = map.height
        if (x !in 0 until w || y !in 0 until h) return null

        // A tap on the lettering starts from the brightest paper next to it
        var seed = y * w + x
        if (map[seed] < MIN_SEED_LUMA) {
            for (py in max(0, y - SEED_RADIUS)..min(h - 1, y + SEED_RADIUS)) {
                for (px in max(0, x - SEED_RADIUS)..min(w - 1, x + SEED_RADIUS)) {
                    val i = py * w + px
                    if (map[i] > map[seed]) seed = i
                }
            }
            if (map[seed] < MIN_SEED_LUMA) return null
        }
        val paper = (map[seed] * PAPER_FRACTION).toInt()

        // Flood the paper, giving up once it's too big to be a bubble
        val maxArea = (MAX_AREA * w * h).toInt()
        if (maxArea < 1) return null
        val inside = BooleanArray(w * h)
        val queue = IntArray(maxArea)
        var head = 0
        var tail = 0
        var x0 = w
        var x1 = -1
        var y0 = h
        var y1 = -1
        inside[seed] = true
        queue[tail++] = seed
        while (head < tail) {
            val i = queue[head++]
            val px = i % w
            val py = i / w
            // Open to the page's edge: a gutter or a borderless panel, not a bubble
            if (py == 0 || py == h - 1) return null
            if (px == 0 && openEdge != OpenEdge.LEFT) return null
            if (px == w - 1 && openEdge != OpenEdge.RIGHT) return null
            if (px < x0) x0 = px
            if (px > x1) x1 = px
            if (py < y0) y0 = py
            if (py > y1) y1 = py
            for (side in 0 until 4) {
                val n = neighbour(i, px, py, w, h, side)
                if (n < 0 || inside[n] || map[n] < paper) continue
                if (tail >= maxArea) return null
                inside[n] = true
                queue[tail++] = n
            }
        }
        val paperArea = tail
        val even = (map[seed] * EVEN_FRACTION).toInt()
        if ((0 until paperArea).count { map[queue[it]] >= even } < MIN_EVEN_PAPER * paperArea) return null
        val bw = x1 - x0 + 1
        val bh = y1 - y0 + 1
        if (bw < MIN_WIDTH * w || bh < MIN_HEIGHT * h || paperArea < MIN_PAPER) return null

        // Fill the lettering in: everything the outside can't reach is bubble
        val outW = bw + 2 * PAD
        val outH = bh + 2 * PAD
        val shape = BooleanArray(outW * outH)
        for (sy in PAD until outH - PAD) {
            for (sx in PAD until outW - PAD) {
                shape[sy * outW + sx] = inside[(y0 - PAD + sy) * w + x0 - PAD + sx]
            }
        }
        val outside = outsideOf(shape, outW, outH)
        val filledArea = outside.count { !it }

        // Round enough, small enough not to be a panel, and with only lettering in it, which is
        // in small pieces: a panel's artwork is dense, or has a large piece
        if (filledArea < MIN_FILL * bw * bh || filledArea > maxArea) return null
        val ink = (filledArea - paperArea).toFloat() / filledArea
        if (ink < MIN_INK || ink > MAX_INK) return null
        val marks = marksIn(BooleanArray(outW * outH) { !shape[it] && !outside[it] }, outW, outH)
        if (marks.any { it.size > MAX_MARK * filledArea }) return null
        // The letters' dark cores: the grey around them runs neighbours together on a poor scan
        val inkLuma = (map[seed] * INK_FRACTION).toInt()
        val letters = BooleanArray(outW * outH) {
            !shape[it] && !outside[it] && map[(y0 - PAD + it / outW) * w + x0 - PAD + it % outW] < inkLuma
        }
        if (!isLettered(marksIn(letters, outW, outH), strict)) return null

        // Closed over the notches lettering bites out of it, then filled again
        val solid = BooleanArray(outW * outH) { !outside[it] }
        val closed = grow(grow(solid, outW, outH, CLOSE, dilate = true), outW, outH, CLOSE, dilate = false)
        val closedOutside = outsideOf(closed, outW, outH)

        // Compact, as a bubble or caption box is. Counted edges overshoot a smooth outline's
        // length by about 4/pi, hence the correction; a circle comes out near 1.
        var closedArea = 0
        var edges = 0
        for (sy in 0 until outH) {
            for (sx in 0 until outW) {
                val i = sy * outW + sx
                if (!closedOutside[i]) closedArea++
                if (sx > 0 && closedOutside[i] != closedOutside[i - 1]) edges++
                if (sy > 0 && closedOutside[i] != closedOutside[i - outW]) edges++
            }
        }
        if (64f * closedArea / (PI.toFloat() * edges * edges) < MIN_COMPACTNESS) return null

        val body = BooleanArray(outW * outH) { !closedOutside[it] }
        val grown = grow(body, outW, outH, OUTLINE, dilate = true)
        val mask = ByteArray(outW * outH) { if (grown[it]) 0xFF.toByte() else 0 }
        return Found(x0 - PAD, y0 - PAD, outW, outH, soften(mask, outW, outH))
    }

    /**
     * Every bubble on [map]: each patch of paper that doesn't reach the page's edge is tried as
     * [find]'s seed, from its brightest pixel, so the same tests decide what is a bubble.
     */
    fun findAll(map: InkMap, openEdge: OpenEdge = OpenEdge.NONE): List<Found> {
        val w = map.width
        val h = map.height
        val maxArea = (MAX_AREA * w * h).toInt()
        val queue = IntArray(w * h)
        val out = ArrayList<Found>()
        for (paper in PAPER_LEVELS) {
            val seen = BooleanArray(w * h)
            for (start in 0 until w * h) {
                if (seen[start] || map[start] < paper) continue
                var head = 0
                var tail = 0
                seen[start] = true
                queue[tail++] = start
                var brightest = start
                var atEdge = false
                var x0 = w
                var x1 = -1
                var y0 = h
                var y1 = -1
                while (head < tail) {
                    val i = queue[head++]
                    val px = i % w
                    val py = i / w
                    if (px < x0) x0 = px
                    if (px > x1) x1 = px
                    if (py < y0) y0 = py
                    if (py > y1) y1 = py
                    if (py == 0 || py == h - 1 ||
                        (px == 0 && openEdge != OpenEdge.LEFT) ||
                        (px == w - 1 && openEdge != OpenEdge.RIGHT)
                    ) {
                        atEdge = true
                    }
                    if (map[i] > map[brightest]) brightest = i
                    for (side in 0 until 4) {
                        val n = neighbour(i, px, py, w, h, side)
                        if (n < 0 || seen[n] || map[n] < paper) continue
                        seen[n] = true
                        queue[tail++] = n
                    }
                }
                if (atEdge || tail > maxArea || tail < MIN_PAPER) continue
                if (x1 - x0 + 1 < MIN_WIDTH * w || y1 - y0 + 1 < MIN_HEIGHT * h) continue
                val found = find(map, brightest % w, brightest / w, openEdge, strict = true) ?: continue
                if (out.none { it.isSame(found) }) out += found
            }
        }
        return out
    }

    /**
     * [bubbles] in the order they are read: panel by panel, and within a panel in rows from top to
     * bottom, each in the reading direction.
     */
    fun inReadingOrder(map: InkMap, bubbles: List<Found>, rightToLeft: Boolean): List<Found> {
        val panels = PanelFinder.inReadingOrder(map, rightToLeft)
        // Two bubbles share a row when they overlap by most of the shorter one's height
        val rows = ArrayList<MutableList<Found>>()
        for (bubble in bubbles.sortedBy { it.y0 }) {
            val last = rows.lastOrNull()?.last()
            if (last != null && bubble.y0 < last.bottom - 0.4f * min(last.height, bubble.height)) {
                rows.last() += bubble
            } else {
                rows += mutableListOf(bubble)
            }
        }
        for (row in rows) {
            if (rightToLeft) row.sortByDescending { it.centerX } else row.sortBy { it.centerX }
        }
        // A stable sort, so the rows stay in order within each panel
        return rows.flatten().sortedBy { bubble ->
            val cy = bubble.y0 + bubble.height / 2
            panels.indexOfFirst { bubble.centerX >= it[0] && cy >= it[1] && bubble.centerX < it[2] && cy < it[3] }
                .let { if (it < 0) panels.size else it }
        }
    }

    /** The index of one of pixel [i]'s four neighbours, or -1 off the map. */
    private fun neighbour(i: Int, x: Int, y: Int, w: Int, h: Int, side: Int): Int = when (side) {
        0 -> if (x > 0) i - 1 else -1
        1 -> if (x < w - 1) i + 1 else -1
        2 -> if (y > 0) i - w else -1
        else -> if (y < h - 1) i + w else -1
    }

    /** What of a [w] x [h] frame can be reached from its border without crossing [shape]. */
    private fun outsideOf(shape: BooleanArray, w: Int, h: Int): BooleanArray {
        val outside = BooleanArray(w * h)
        val queue = IntArray(w * h)
        var tail = 0
        for (i in 0 until w * h) {
            val x = i % w
            val y = i / w
            if ((x == 0 || y == 0 || x == w - 1 || y == h - 1) && !shape[i]) {
                outside[i] = true
                queue[tail++] = i
            }
        }
        var head = 0
        while (head < tail) {
            val i = queue[head++]
            for (side in 0 until 4) {
                val n = neighbour(i, i % w, i / w, w, h, side)
                if (n < 0 || shape[n] || outside[n]) continue
                outside[n] = true
                queue[tail++] = n
            }
        }
        return outside
    }

    /** A connected mark inside a bubble: how many pixels, how tall, and where its middle is. */
    private class Mark(val size: Int, val height: Int, val centerY: Float)

    /** The connected marks of [ink]. */
    private fun marksIn(ink: BooleanArray, w: Int, h: Int): List<Mark> {
        val seen = BooleanArray(w * h)
        val queue = IntArray(w * h)
        val marks = ArrayList<Mark>()
        for (start in ink.indices) {
            if (!ink[start] || seen[start]) continue
            var head = 0
            var tail = 0
            seen[start] = true
            queue[tail++] = start
            var y0 = h
            var y1 = -1
            while (head < tail) {
                val i = queue[head++]
                val y = i / w
                if (y < y0) y0 = y
                if (y > y1) y1 = y
                for (side in 0 until 4) {
                    val n = neighbour(i, i % w, y, w, h, side)
                    if (n < 0 || !ink[n] || seen[n]) continue
                    seen[n] = true
                    queue[tail++] = n
                }
            }
            marks += Mark(tail, y1 - y0 + 1, (y0 + y1) * 0.5f)
        }
        return marks
    }

    /**
     * Whether a bubble's marks read as lettering: at least two, most about one height. [strict]
     * asks for three side by side too, where a face has an eye or two.
     */
    private fun isLettered(marks: List<Mark>, strict: Boolean): Boolean {
        val all = marks.filter { it.size >= MIN_LETTER_SIZE }
        val readable = all.filter { it.height >= MIN_LETTER_HEIGHT }
        // A few small marks are the dots of "No..."; more of them are shading, and count against it
        val letters = if (!strict && all.size - readable.size <= MAX_DOTS) readable else all
        if (letters.size < 2) return false
        val median = letters.map { it.height }.sorted()[letters.size / 2]
        if (median < MIN_LETTER_HEIGHT) return false
        val alike = letters.count { it.height >= 0.5f * median && it.height <= 1.7f * median }
        if (alike < (if (letters.size < FEW_LETTERS) FEW_ALIKE else MANY_ALIKE) * letters.size) return false
        if (!strict) return true
        var sum = 0f
        var count = 0
        for (letter in letters.sortedBy { it.centerY }) {
            if (count > 0 && abs(letter.centerY - sum / count) > 0.6f * median) {
                sum = 0f
                count = 0
            }
            sum += letter.centerY
            count++
            if (count >= 3) return true
        }
        return false
    }

    /** [shape] dilated or eroded by a square of radius [r]. Past the frame counts as empty. */
    private fun grow(shape: BooleanArray, w: Int, h: Int, r: Int, dilate: Boolean): BooleanArray {
        fun pass(src: BooleanArray, horizontal: Boolean) = BooleanArray(w * h) { i ->
            val x = i % w
            val y = i / w
            var any = false
            var all = true
            for (d in -r..r) {
                val set = if (horizontal) {
                    x + d in 0 until w && src[i + d]
                } else {
                    y + d in 0 until h && src[i + d * w]
                }
                if (set) any = true else all = false
            }
            if (dilate) any else all
        }
        return pass(pass(shape, horizontal = true), horizontal = false)
    }

    /**
     * Blurs the shape's hard steps into a smooth field, so the edge drawn at its midpoint is a
     * curve rather than a staircase once enlarged.
     */
    private fun soften(mask: ByteArray, w: Int, h: Int): ByteArray {
        val r = 2
        var src = FloatArray(mask.size) { (mask[it].toInt() and 0xFF).toFloat() }
        repeat(2) {
            val across = FloatArray(src.size) { i ->
                val x = i % w
                var sum = 0f
                for (d in -r..r) sum += src[i - x + (x + d).coerceIn(0, w - 1)]
                sum / (2 * r + 1)
            }
            src = FloatArray(src.size) { i ->
                val x = i % w
                val y = i / w
                var sum = 0f
                for (d in -r..r) sum += across[(y + d).coerceIn(0, h - 1) * w + x]
                sum / (2 * r + 1)
            }
        }
        return ByteArray(src.size) { src[it].roundToInt().coerceIn(0, 255).toByte() }
    }
}

/** Cuts a page into panels along the white gutters between them, to read its bubbles in order. */
internal object PanelFinder {

    /** Paper at least this bright, out of 255, is gutter. */
    private const val PAPER = 170

    /** How deep the cuts go, enough for any real layout. */
    private const val MAX_DEPTH = 6

    /** A gutter at least this share of the piece's side splits it; a speck doesn't. */
    private const val MIN_GAP = 0.004f

    /** A line is a gutter when at least this share of it is paper: art may touch it. */
    private const val CLEAR_LINE = 0.97f

    /**
     * The page's panels in reading order, as (x0, y0, x1, y1) rectangles that cover it all. It is
     * split along every gutter that crosses it, each piece again the other way, and so on. Bands
     * read top to bottom, pieces across a band in the reading direction.
     */
    fun inReadingOrder(map: InkMap, rightToLeft: Boolean): List<IntArray> {
        val out = ArrayList<IntArray>()
        cut(gutters(map), map.width, intArrayOf(0, 0, map.width, map.height), true, 0, rightToLeft, out)
        return out
    }

    /** Paper reachable from the page's edges: every gutter at once. */
    private fun gutters(map: InkMap): BooleanArray {
        val w = map.width
        val h = map.height
        val gutter = BooleanArray(w * h)
        val queue = IntArray(w * h)
        var tail = 0
        for (i in 0 until w * h) {
            val x = i % w
            val y = i / w
            if ((x == 0 || y == 0 || x == w - 1 || y == h - 1) && map[i] >= PAPER) {
                gutter[i] = true
                queue[tail++] = i
            }
        }
        var head = 0
        fun reach(i: Int) {
            if (gutter[i] || map[i] < PAPER) return
            gutter[i] = true
            queue[tail++] = i
        }
        while (head < tail) {
            val i = queue[head++]
            val x = i % w
            val y = i / w
            if (x > 0) reach(i - 1)
            if (x < w - 1) reach(i + 1)
            if (y > 0) reach(i - w)
            if (y < h - 1) reach(i + w)
        }
        return gutter
    }

    private fun cut(
        gutter: BooleanArray,
        w: Int,
        piece: IntArray,
        horizontal: Boolean,
        depth: Int,
        rightToLeft: Boolean,
        out: MutableList<IntArray>,
    ) {
        if (depth < MAX_DEPTH) {
            var rows = horizontal
            var bands = split(gutter, w, piece, rows)
            if (bands.size <= 1) {
                rows = !horizontal
                bands = split(gutter, w, piece, rows)
            }
            if (bands.size > 1) {
                if (!rows && rightToLeft) bands = bands.reversed()
                for ((a, b) in bands) {
                    val part = if (rows) {
                        intArrayOf(piece[0], a, piece[2], b)
                    } else {
                        intArrayOf(a, piece[1], b, piece[3])
                    }
                    cut(gutter, w, part, !rows, depth + 1, rightToLeft, out)
                }
                return
            }
        }
        out += piece
    }

    /** The spans between the gutters crossing [piece]: rows, or columns. */
    private fun split(gutter: BooleanArray, w: Int, piece: IntArray, rows: Boolean): List<Pair<Int, Int>> {
        val (x0, y0, x1, y1) = piece
        val from = if (rows) y0 else x0
        val to = if (rows) y1 else x1
        val across = if (rows) x1 - x0 else y1 - y0
        val minGap = max(2, ((to - from) * MIN_GAP).toInt())
        fun isClear(at: Int): Boolean {
            val clear = if (rows) {
                (x0 until x1).count { gutter[at * w + it] }
            } else {
                (y0 until y1).count { gutter[it * w + at] }
            }
            return clear >= CLEAR_LINE * across
        }
        val bands = ArrayList<Pair<Int, Int>>()
        var start = from
        var at = from
        while (at < to) {
            if (!isClear(at)) {
                at++
                continue
            }
            val gap = at
            while (at < to && isClear(at)) at++
            // A margin at either end splits nothing
            if (at - gap >= minGap && gap > from && at < to) {
                val middle = (gap + at) / 2
                bands += start to middle
                start = middle
            }
        }
        bands += start to to
        return bands
    }
}
