package eu.kanade.domain.manga.interactor

import tachiyomi.data.DatabaseHandler

/**
 * Tegaki: the reading mode guessed for an entry from its page shapes. Separate from the entry's own
 * reading mode, which stays "Default"; see detected_reading_mode.sq.
 */
class DetectedReadingMode(private val handler: DatabaseHandler) {

    suspend fun get(mangaId: Long): Int? {
        return handler.awaitOneOrNull { detected_reading_modeQueries.getByMangaId(mangaId) }?.toInt()
    }

    suspend fun set(mangaId: Long, readingMode: Int) {
        handler.await { detected_reading_modeQueries.upsert(mangaId, readingMode.toLong()) }
    }
}
