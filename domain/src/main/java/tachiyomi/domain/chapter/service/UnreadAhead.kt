package tachiyomi.domain.chapter.service

import tachiyomi.domain.chapter.model.Chapter

/**
 * Tegaki: whether any unread chapter is ahead of how far the reader has got.
 *
 * Extras a source posts later often land behind the reader's progress, e.g. "Extra 3" parsed as chapter 3
 * after chapter 36 was read. Counting those as unread made the "Skip entries with unread chapter(s)" update
 * restriction skip the entry forever, so new chapters were never fetched.
 *
 * Numbered chapters count only when numbered after the furthest read chapter. Chapters without a number count
 * only when the source lists them above the newest read chapter. Entries with nothing read count any unread chapter.
 * Unread chapters titled as extras ("Extra", "Omake", "Bonus") never count, even when numbered after your progress
 * ("34.7: ASMR Extra 3" posted after chapter 34). A real chapter with one of those words in its title only means the
 * entry is checked for updates anyway; no chapter is hidden.
 */
fun hasUnreadAhead(chapters: List<Chapter>): Boolean {
    val read = chapters.filter { it.read }
    if (read.isEmpty()) return chapters.any { !it.read && !it.isTitledExtra() }

    val furthestRead = read.filter { it.isRecognizedNumber }.maxOfOrNull { it.chapterNumber }
    val newestReadOrder = read.minOf { it.sourceOrder }
    return chapters.any { chapter ->
        when {
            chapter.read -> false
            chapter.isTitledExtra() -> false
            furthestRead != null && chapter.isRecognizedNumber -> chapter.chapterNumber > furthestRead
            else -> chapter.sourceOrder < newestReadOrder
        }
    }
}

private val extraTitle = Regex("""\b(extras?|omake|bonus)\b""", RegexOption.IGNORE_CASE)

private fun Chapter.isTitledExtra(): Boolean = extraTitle.containsMatchIn(name)
