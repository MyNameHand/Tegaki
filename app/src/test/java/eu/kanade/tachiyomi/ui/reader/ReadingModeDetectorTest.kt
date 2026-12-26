package eu.kanade.tachiyomi.ui.reader

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class ReadingModeDetectorTest {

    private val manga = 1000 to 1420
    private val spread = 2000 to 1420
    private val strip = 800 to 4000

    @Test
    fun `manga pages and spreads are not a long strip`() {
        ReadingModeDetector.isLongStrip(listOf(manga, manga, spread, manga)) shouldBe false
    }

    @Test
    fun `tall pages are a long strip, even after a normal-shaped cover`() {
        ReadingModeDetector.isLongStrip(listOf(strip, strip, strip, strip)) shouldBe true
        ReadingModeDetector.isLongStrip(listOf(manga, strip, strip, strip)) shouldBe true
    }

    @Test
    fun `one tall page among manga pages does not flip the entry`() {
        ReadingModeDetector.isLongStrip(listOf(manga, manga, manga, strip)) shouldBe false
    }

    @Test
    fun `sliced strips look like manga and stay undetected`() {
        ReadingModeDetector.isLongStrip(listOf(720 to 1100, 720 to 1100, 720 to 1100)) shouldBe false
    }

    @Test
    fun `a single measured page only decides a one-page chapter`() {
        ReadingModeDetector.isLongStrip(listOf(strip), sampled = 4) shouldBe false
        ReadingModeDetector.isLongStrip(listOf(strip), sampled = 1) shouldBe true
    }

    @Test
    fun `unreadable sizes are ignored`() {
        ReadingModeDetector.isLongStrip(listOf(-1 to -1, 0 to 0)) shouldBe false
        ReadingModeDetector.isLongStrip(listOf(-1 to -1, strip, strip)) shouldBe true
    }

    @Test
    fun `sample shifts back near the end of a chapter`() {
        val pages = (0 until 10).toList()
        ReadingModeDetector.samplePages(pages, 0) shouldBe listOf(0, 1, 2, 3)
        ReadingModeDetector.samplePages(pages, 5) shouldBe listOf(5, 6, 7, 8)
        ReadingModeDetector.samplePages(pages, 9) shouldBe listOf(6, 7, 8, 9)
        ReadingModeDetector.samplePages(listOf(0, 1), 1) shouldBe listOf(0, 1)
        ReadingModeDetector.samplePages(emptyList<Int>(), 0) shouldBe emptyList()
    }
}
