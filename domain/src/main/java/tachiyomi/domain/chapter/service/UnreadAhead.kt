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
 */
fun hasUnreadAhead(chapters: List<Chapter>): Boolean {
    val read = chapters.filter { it.read }
    if (read.isEmpty()) return chapters.any { !it.read }

    val furthestRead = read.filter { it.isRecognizedNumber }.maxOfOrNull { it.chapterNumber }
    val newestReadOrder = read.minOf { it.sourceOrder }
    return chapters.any { chapter ->
        when {
            chapter.read -> false
            furthestRead != null && chapter.isRecognizedNumber -> chapter.chapterNumber > furthestRead
            else -> chapter.sourceOrder < newestReadOrder
        }
    }
}
