package eu.kanade.tachiyomi.ui.reader.viewer.pager

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.ints.shouldBeInRange
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class BubbleFinderTest {

    /** A grey page to draw bubbles on. */
    private class Page(val width: Int = 600, val height: Int = 900, grey: Int = 120) {
        val luma = ByteArray(width * height) { grey.toByte() }
        val map get() = InkMap(luma, width, height)

        fun rect(x: Int, y: Int, w: Int, h: Int, shade: Int) {
            for (py in y until y + h) for (px in x until x + w) luma[py * width + px] = shade.toByte()
        }

        fun bubble(x: Int, y: Int, letters: Int = 5, paper: Int = 250) {
            rect(x, y, 120, 80, 0)
            rect(x + 2, y + 2, 116, 76, paper)
            for (i in 0 until letters) rect(x + 20 + i * 16, y + 34, 8, 12, 0)
        }
    }

    @Test
    fun `a tap in a bubble finds it`() {
        val page = Page().apply { bubble(100, 200) }

        val found = BubbleFinder.find(page.map, 110, 210).shouldNotBeNull()
        found.centerX shouldBeInRange 155..165
        (found.y0 + found.height / 2) shouldBeInRange 235..245
        found.width shouldBeInRange 116..130
    }

    @Test
    fun `a tap on the lettering finds it too`() {
        val page = Page().apply { bubble(100, 200) }

        BubbleFinder.find(page.map, 124, 240).shouldNotBeNull()
    }

    @Test
    fun `a tap on the art around it finds nothing`() {
        val page = Page().apply { bubble(100, 200) }

        BubbleFinder.find(page.map, 400, 600).shouldBeNull()
    }

    @Test
    fun `an empty white patch isn't a bubble`() {
        val page = Page().apply { bubble(100, 200, letters = 0) }

        BubbleFinder.find(page.map, 110, 210).shouldBeNull()
    }

    @Test
    fun `a shaded patch isn't a bubble`() {
        val page = Page().apply {
            bubble(100, 200)
            rect(102, 202, 116, 30, 215)
        }

        BubbleFinder.find(page.map, 160, 270).shouldBeNull()
    }

    @Test
    fun `white open to the page's edge isn't a bubble`() {
        val page = Page().apply {
            bubble(100, 200)
            rect(0, 230, 104, 10, 250)
        }

        BubbleFinder.find(page.map, 110, 210).shouldBeNull()
    }

    @Test
    fun `a bubble may run off the seam side of a spread's page`() {
        val page = Page().apply {
            bubble(480, 200)
            rect(590, 202, 10, 76, 250)
        }

        BubbleFinder.find(page.map, 490, 210).shouldBeNull()
        BubbleFinder.find(page.map, 490, 210, BubbleFinder.OpenEdge.RIGHT).shouldNotBeNull()
    }

    @Test
    fun `a page with no bubbles has none`() {
        BubbleFinder.findAll(Page().map).shouldBeEmpty()
        BubbleFinder.findAll(Page(grey = 255).map).shouldBeEmpty()
    }

    @Test
    fun `a page's bubbles are read across, then down`() {
        val page = Page().apply {
            bubble(60, 100)
            bubble(400, 110)
            bubble(200, 500)
        }
        val all = BubbleFinder.findAll(page.map)
        all shouldHaveSize 3

        val rightToLeft = BubbleFinder.inReadingOrder(page.map, all, rightToLeft = true)
        rightToLeft.map { it.centerX / 100 } shouldBe listOf(4, 1, 2)
        val leftToRight = BubbleFinder.inReadingOrder(page.map, all, rightToLeft = false)
        leftToRight.map { it.centerX / 100 } shouldBe listOf(1, 4, 2)
    }

    @Test
    fun `panels are read one at a time`() {
        // Two panels side by side on white paper: the left one's high bubble still comes second
        val page = Page(grey = 255).apply {
            rect(20, 20, 270, 860, 120)
            rect(310, 20, 270, 860, 120)
            bubble(60, 60)
            bubble(380, 600)
        }
        val all = BubbleFinder.findAll(page.map)
        all shouldHaveSize 2

        val ordered = BubbleFinder.inReadingOrder(page.map, all, rightToLeft = true)
        ordered.map { it.centerX / 100 } shouldBe listOf(4, 1)
    }

    @Test
    fun `enlarging a flat picture leaves it flat`() {
        val grey = 0xFF808080.toInt()
        val out = BubbleImage.resize(IntArray(100) { grey }, 10, 10, -2f, -2f, 12f, 12f, 37, 37)

        out.toSet() shouldBe setOf(grey)
    }

    @Test
    fun `outside the bubble's shape is see-through`() {
        val mask = ByteArray(100) { if (it % 10 < 5) 0xFF.toByte() else 0 }
        val out = IntArray(40 * 40) { 0xFFFFFFFF.toInt() }
        BubbleImage.cutOut(out, 40, 40, mask, 10, 10)

        (out[20 * 40 + 2] ushr 24) shouldBe 255
        (out[20 * 40 + 37] ushr 24) shouldBe 0
    }
}
