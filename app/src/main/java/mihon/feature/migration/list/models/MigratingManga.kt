package mihon.feature.migration.list.models

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import mihon.feature.migration.list.MigrationListScreenModel.ChapterInfo
import mihon.feature.migration.list.MigrationTargetPicker.Pick
import mihon.feature.migration.list.cover.CoverChoice
import tachiyomi.domain.manga.model.Manga
import kotlin.coroutines.CoroutineContext

class MigratingManga(
    val manga: Manga,
    val chapterCount: Int,
    val latestChapter: Double?,
    /** A trailing lone extra in this entry's chapters (see MigrationTargetPicker.loneExtra). */
    val loneExtra: Double?,
    val source: String,
    parentContext: CoroutineContext,
) {
    val migrationScope = CoroutineScope(parentContext + SupervisorJob() + Dispatchers.Default)

    // KMK -->
    var searchingJob: Deferred<Pick<Pair<Manga, ChapterInfo>>?>? = null
    // KMK <--

    val searchResult = MutableStateFlow<SearchResult>(SearchResult.Searching)

    // KMK -->
    /** Tegaki: the best cover found for the match, null while not looked for (or turned off). */
    val cover = MutableStateFlow<CoverChoice?>(null)
    var coverJob: Job? = null
    // KMK <--

    sealed interface SearchResult {
        data object Searching : SearchResult
        data object NotFound : SearchResult
        data class Success(
            val manga: Manga,
            val chapterCount: Int,
            val latestChapter: Double?,
            val source: String,
            /** The entry's lone extra this match does not have, shown on the match. */
            val missingExtra: Double? = null,
        ) : SearchResult

        /**
         * The closest match found, which is behind the entry, so it is not used unless the user
         * says so ("Use anyway"). [currentLatest] is the chapter it would have had to reach.
         */
        data class Behind(
            val manga: Manga,
            val chapterCount: Int,
            val latestChapter: Double?,
            val source: String,
            val currentLatest: Double?,
        ) : SearchResult
    }
}
