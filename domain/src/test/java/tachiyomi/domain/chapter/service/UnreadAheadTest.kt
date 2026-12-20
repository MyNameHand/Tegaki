package tachiyomi.domain.chapter.service

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode
import tachiyomi.domain.chapter.model.Chapter

@Execution(ExecutionMode.CONCURRENT)
class UnreadAheadTest {

    @Test
    fun `extras behind the furthest read chapter don't count`() {
        // Source order top to bottom: 36, 35, "ASMR Extra 3" (3), 34, "Volume 7 Extras" (8), 33
        val chapters = listOf(
            chapter(0, 36.0, read = true),
            chapter(1, 35.0, read = true),
            chapter(2, 3.0, read = false),
            chapter(3, 34.0, read = true),
            chapter(4, 8.0, read = false),
            chapter(5, 33.0, read = true),
        )
        hasUnreadAhead(chapters) shouldBe false
    }

    @Test
    fun `a new chapter after the furthest read one counts`() {
        val chapters = listOf(
            chapter(0, 37.0, read = false),
            chapter(1, 36.0, read = true),
            chapter(2, 3.0, read = false),
        )
        hasUnreadAhead(chapters) shouldBe true
    }

    @Test
    fun `unnumbered chapters count only when listed above the newest read one`() {
        val above = listOf(chapter(0, -1.0, read = false), chapter(1, 10.0, read = true))
        val below = listOf(chapter(0, 10.0, read = true), chapter(1, -1.0, read = false))
        hasUnreadAhead(above) shouldBe true
        hasUnreadAhead(below) shouldBe false
    }

    @Test
    fun `nothing read counts any unread chapter`() {
        hasUnreadAhead(listOf(chapter(0, 1.0, read = false))) shouldBe true
        hasUnreadAhead(emptyList()) shouldBe false
    }

    @Test
    fun `extras by title don't count even when numbered after your progress`() {
        // Read up to 34, then the source posts "34.7: ASMR Extra 3"
        val chapters = listOf(
            chapter(0, 34.7, read = false, name = "Chapter 34.7: ASMR Extra 3"),
            chapter(1, 34.0, read = true),
        )
        hasUnreadAhead(chapters) shouldBe false
        hasUnreadAhead(listOf(chapter(0, 12.5, read = false, name = "Omake"), chapter(1, 12.0, read = true))) shouldBe
            false
        hasUnreadAhead(listOf(chapter(0, 12.5, read = false, name = "BONUS chapter"), chapter(1, 12.0, read = true))) shouldBe
            false
    }

    @Test
    fun `words that only contain extra still count`() {
        val chapters = listOf(
            chapter(0, 35.0, read = false, name = "Chapter 35: Extraordinary"),
            chapter(1, 34.0, read = true),
        )
        hasUnreadAhead(chapters) shouldBe true
    }

    private fun chapter(order: Long, number: Double, read: Boolean, name: String = "Chapter $number") =
        Chapter.create().copy(
            sourceOrder = order,
            chapterNumber = number,
            read = read,
            name = name,
        )
}
