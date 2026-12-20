package tachiyomi.domain.chapter.interactor

import exh.source.MERGED_SOURCE_ID
import tachiyomi.domain.chapter.service.hasUnreadAhead
import tachiyomi.domain.manga.model.Manga

/** Tegaki: see [hasUnreadAhead]. Only worth calling for entries whose unread count isn't 0. */
class GetHasUnreadAhead(
    private val getChaptersByMangaId: GetChaptersByMangaId,
    private val getMergedChaptersByMangaId: GetMergedChaptersByMangaId,
) {

    suspend fun await(manga: Manga): Boolean {
        val chapters = if (manga.source == MERGED_SOURCE_ID) {
            getMergedChaptersByMangaId.await(manga.id)
        } else {
            getChaptersByMangaId.await(manga.id)
        }
        return hasUnreadAhead(chapters)
    }
}
