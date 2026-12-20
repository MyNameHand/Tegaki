package tachiyomi.domain.chapter.service

import tachiyomi.domain.chapter.model.Chapter
import kotlin.math.floor

fun List<Double>.missingChaptersCount(): Int {
    if (this.isEmpty()) {
        return 0
    }

    val chapters = this
        // Ignore unknown chapter numbers
        .filterNot { it == -1.0 }
        // Convert to integers, as we cannot check if 16.5 is missing
        .map(Double::toInt)
        // Only keep unique chapters so that -1 or 16 are not counted multiple times
        .distinct()
        .sorted()

    if (chapters.isEmpty()) {
        return 0
    }

    var missingChaptersCount = 0
    var previousChapter = 0 // The actual chapter number, not the array index

    // We go from 0 to lastChapter - Make sure to use the current index instead of the value
    for (i in chapters.indices) {
        val currentChapter = chapters[i]
        if (currentChapter > previousChapter + 1) {
            // Add the amount of missing chapters
            missingChaptersCount += currentChapter - previousChapter - 1
        }
        previousChapter = currentChapter
    }

    return missingChaptersCount
}

fun calculateChapterGap(higherChapter: Chapter?, lowerChapter: Chapter?): Int {
    if (higherChapter == null || lowerChapter == null) return 0
    if (!higherChapter.isRecognizedNumber || !lowerChapter.isRecognizedNumber) return 0
    return calculateChapterGap(higherChapter.chapterNumber, lowerChapter.chapterNumber)
}

fun calculateChapterGap(higherChapterNumber: Double, lowerChapterNumber: Double): Int {
    if (higherChapterNumber < 0.0 || lowerChapterNumber < 0.0) return 0
    return floor(higherChapterNumber).toInt() - floor(lowerChapterNumber).toInt() - 1
}

// Tegaki -->
/** Whole chapter numbers that appear in the list, distinct and sorted, for [countMissingBetween]. */
fun List<Double>.presentChapterNumbers(): List<Int> {
    return filter { it >= 0.0 }.map { floor(it).toInt() }.distinct().sorted()
}

/**
 * How many whole chapter numbers strictly between [lowerChapterNumber] and [higherChapterNumber] appear nowhere in
 * [present]. Only those are really missing: an extra numbered from its title ("Extra 3" → 3) next to chapter 35
 * isn't a 31-chapter gap when chapters 4–34 are all in the list.
 */
fun countMissingBetween(higherChapterNumber: Int, lowerChapterNumber: Int, present: List<Int>): Int {
    if (higherChapterNumber - lowerChapterNumber <= 1) return 0
    fun insertionPoint(n: Int) = present.binarySearch(n).let { if (it < 0) -it - 1 else it }
    val presentBetween = insertionPoint(higherChapterNumber) - insertionPoint(lowerChapterNumber + 1)
    return higherChapterNumber - lowerChapterNumber - 1 - presentBetween
}

/** [calculateChapterGap], counting only chapters that appear nowhere in [present] (see [countMissingBetween]). */
fun calculateChapterGap(higherChapter: Chapter?, lowerChapter: Chapter?, present: List<Int>): Int {
    if (higherChapter == null || lowerChapter == null) return 0
    if (!higherChapter.isRecognizedNumber || !lowerChapter.isRecognizedNumber) return 0
    return countMissingBetween(
        floor(higherChapter.chapterNumber).toInt(),
        floor(lowerChapter.chapterNumber).toInt(),
        present,
    )
}
// Tegaki <--
