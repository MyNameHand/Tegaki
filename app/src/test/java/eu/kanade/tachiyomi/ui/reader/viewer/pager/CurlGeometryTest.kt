package eu.kanade.tachiyomi.ui.reader.viewer.pager

import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.floats.shouldBeGreaterThan
import io.kotest.matchers.floats.shouldBeLessThan
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class CurlGeometryTest {

    private val aspect = 1.6f

    @Test
    fun `an unturned page lies flat`() {
        val sheet = CurlGeometry.sheet(dual = false)
        val fold = CurlGeometry.fold(sheet, aspect, t = 0f, grabY = null, dy = 0f)

        fold.lift shouldBe 0f
        // The fold lies past the outer edge, so no pixel of the sheet is on the roll
        fold.axisX shouldBeGreaterThan sheet.x2
    }

    @Test
    fun `halfway through, the fold crosses the page and shades it`() {
        val sheet = CurlGeometry.sheet(dual = false)
        val fold = CurlGeometry.fold(sheet, aspect, t = 0.5f, grabY = null, dy = 0f)

        fold.lift shouldBe (1f plusOrMinus 1e-4f)
        fold.axisX shouldBeGreaterThan sheet.hinge
        fold.axisX shouldBeLessThan sheet.x2
        // The fold's normal points away from the hinge, into the lifted part
        fold.nx shouldBeGreaterThan 0f
    }

    @Test
    fun `a spread turns only its outer leaf`() {
        val sheet = CurlGeometry.sheet(dual = true)
        val fold = CurlGeometry.fold(sheet, aspect, t = 0.3f, grabY = 0.5f, dy = 0f)

        sheet.hinge shouldBe 0.5f
        fold.axisX shouldBeGreaterThan sheet.hinge
    }

    @Test
    fun `a tap turn lifts the corner and lands it flat`() {
        val sheet = CurlGeometry.sheet(dual = false)
        fun dy(t: Float) = CurlGeometry.cornerDy(sheet, aspect, t, grabbed = false, held = false, 0f, null)

        dy(0.5f) shouldBeLessThan 0f
        dy(0f) shouldBe (0f plusOrMinus 1e-6f)
        dy(1f) shouldBe (0f plusOrMinus 1e-5f)
    }

    @Test
    fun `a released drag eases the finger's lift out as the page settles`() {
        val sheet = CurlGeometry.sheet(dual = false)
        fun dy(t: Float) = CurlGeometry.cornerDy(sheet, aspect, t, grabbed = true, held = false, -0.2f, 0.4f)

        dy(0.4f) shouldBe (-0.2f plusOrMinus 1e-4f)
        dy(1f) shouldBe (0f plusOrMinus 1e-6f)
        dy(0f) shouldBe (0f plusOrMinus 1e-6f)
    }
}
