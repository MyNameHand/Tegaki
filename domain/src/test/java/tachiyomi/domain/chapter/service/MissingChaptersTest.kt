package tachiyomi.domain.chapter.service

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode
import tachiyomi.domain.chapter.model.Chapter

@Execution(ExecutionMode.CONCURRENT)
class MissingChaptersTest {

    @Test
    fun `missingChaptersCount returns 0 when empty list`() {
        emptyList<Double>().missingChaptersCount() shouldBe 0
    }

    @Test
    fun `missingChaptersCount returns 0 when all unknown chapter numbers`() {
        listOf(-1.0, -1.0, -1.0).missingChaptersCount() shouldBe 0
    }

    @Test
    fun `missingChaptersCount handles repeated base chapter numbers`() {
        listOf(1.0, 1.0, 1.1, 1.5, 1.6, 1.99).missingChaptersCount() shouldBe 0
    }

    @Test
    fun `missingChaptersCount returns number of missing chapters`() {
        listOf(-1.0, 1.0, 2.0, 2.2, 4.0, 6.0, 10.0, 11.0).missingChaptersCount() shouldBe 5
    }

    @Test
    fun `calculateChapterGap returns difference`() {
        calculateChapterGap(chapter(10.0), chapter(9.0)) shouldBe 0f
        calculateChapterGap(chapter(10.0), chapter(8.0)) shouldBe 1f
        calculateChapterGap(chapter(10.0), chapter(8.5)) shouldBe 1f
        calculateChapterGap(chapter(10.0), chapter(1.1)) shouldBe 8f

        calculateChapterGap(10.0, 9.0) shouldBe 0f
        calculateChapterGap(10.0, 8.0) shouldBe 1f
        calculateChapterGap(10.0, 8.5) shouldBe 1f
        calculateChapterGap(10.0, 1.1) shouldBe 8f
    }

    @Test
    fun `calculateChapterGap returns 0 if either are not valid chapter numbers`() {
        calculateChapterGap(chapter(-1.0), chapter(10.0)) shouldBe 0
        calculateChapterGap(chapter(99.0), chapter(-1.0)) shouldBe 0

        calculateChapterGap(-1.0, 10.0) shouldBe 0
        calculateChapterGap(99.0, -1.0) shouldBe 0
    }

    // Tegaki -->
    @Test
    fun `countMissingBetween ignores an extra numbered behind chapters already in the list`() {
        // 37, 36, 35, "ASMR Extra 3" (3.0), 34, 33, ... 1
        val numbers = listOf(37.0, 36.0, 35.0, 3.0) + (34 downTo 1).map { it.toDouble() }
        val present = numbers.presentChapterNumbers()
        countMissingBetween(35, 3, present) shouldBe 0
        countMissingBetween(3, 34, present) shouldBe 0
    }

    @Test
    fun `countMissingBetween still counts chapters that are really absent`() {
        val present = listOf(40.0, 3.0, 30.0, 29.0, 4.0).presentChapterNumbers()
        countMissingBetween(40, 3, present) shouldBe 33 // 36 numbers from 4 to 39, minus 4, 29 and 30
        countMissingBetween(40, 30, present) shouldBe 9
        countMissingBetween(5, 0, present) shouldBe 2 // 1 and 2; 3 and 4 are present
    }

    @Test
    fun `calculateChapterGap with the chapter list skips chapters that are in it`() {
        // Reading "ASMR Extra 3", next chapter 35, chapters 1-37 all in the list
        val present = ((1..37).map { it.toDouble() } + 3.0).presentChapterNumbers()
        calculateChapterGap(chapter(35.0), chapter(3.0), present) shouldBe 0
        calculateChapterGap(chapter(35.0), chapter(3.0), listOf(3, 35)) shouldBe 31
        calculateChapterGap(chapter(-1.0), chapter(3.0), present) shouldBe 0
    }
    // Tegaki <--

    private fun chapter(number: Double) = Chapter.create().copy(
        chapterNumber = number,
    )
}
