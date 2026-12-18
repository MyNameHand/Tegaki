package eu.kanade.tachiyomi.ui.reader.viewer.pager

import eu.kanade.tachiyomi.data.database.models.ChapterImpl
import eu.kanade.tachiyomi.ui.reader.model.ChapterTransition
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderItem
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class SpreadSegmentsTest {

    private fun chapter(id: Long) = ReaderChapter(
        ChapterImpl().apply {
            this.id = id
            url = "/chapter/$id"
            name = "Chapter $id"
        },
    )

    private fun pages(chapter: ReaderChapter, count: Int) = List(count) { i ->
        ReaderPage(i).also { it.chapter = chapter }
    }

    /** The transitions in the order two-page view would show them, with what comes before each. */
    private fun transitionsAfter(items: List<ReaderItem>) = segmentForSpreads(items).mapNotNull { (pages, transition) ->
        transition?.let { pages.filterNotNull().map { it.chapter.chapter.id } to it }
    }

    @Test
    fun `end of the last chapter shows no previous-chapter transition after the end`() {
        val prev = chapter(1)
        val curr = chapter(2)
        val prevTransition = ChapterTransition.Prev(curr, prev)
        val end = ChapterTransition.Next(curr, null)
        val items = listOf(prevTransition) + pages(curr, 4) + end

        val segments = segmentForSpreads(items)

        segments.mapNotNull { it.second }.shouldContainExactly(prevTransition, end)
        // The end is the last thing there is: nothing, and no other transition, after it
        segments.last().first.isEmpty() shouldBe true
        segments.last().second shouldBe null
    }

    @Test
    fun `a transition follows the pages it ends, also after a change of chapter`() {
        // Previous chapter loaded and joined straight onto this one, no transition between them
        val prev = chapter(1)
        val curr = chapter(2)
        val end = ChapterTransition.Next(curr, null)
        val items = pages(prev, 3) + pages(curr, 3) + end

        val after = transitionsAfter(items)

        after.size shouldBe 1
        after[0].first.toSet() shouldBe setOf(2L)
        after[0].second shouldBe end
    }

    @Test
    fun `a chapter between two others keeps both transitions in place`() {
        val prev = chapter(1)
        val curr = chapter(2)
        val next = chapter(3)
        val prevTransition = ChapterTransition.Prev(curr, prev)
        val nextTransition = ChapterTransition.Next(curr, next)
        val items = listOf(prevTransition) + pages(curr, 5) + nextTransition + pages(next, 2)

        val segments = segmentForSpreads(items)

        segments.mapNotNull { it.second }.shouldContainExactly(prevTransition, nextTransition)
        segments.flatMap { it.first }.size shouldBe 7
        // Pages of the next chapter come after its transition, in a run of their own
        segments.last().first.map { it?.chapter?.chapter?.id }.toSet() shouldBe setOf(3L)
    }
}
