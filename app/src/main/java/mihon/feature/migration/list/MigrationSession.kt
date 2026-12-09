package mihon.feature.migration.list

import android.content.Context
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import logcat.LogPriority
import mihon.feature.migration.list.models.MigratingManga
import mihon.feature.migration.list.models.MigratingManga.SearchResult
import tachiyomi.core.common.util.system.logcat
import java.io.File

/**
 * Tegaki: a bulk migration's matches, saved as they are found, so a migration list that Android
 * closed while the app sat in the background (the keep-alive ends once matching does) opens again
 * where it was instead of matching everything from the start.
 *
 * One session is kept, for one set of entries. It is used again only by a migration list for the
 * same entries within [MAX_AGE_MS], and ends when the migration is done or the user leaves the list.
 */
class MigrationSession(private val file: File, private val json: Json) {

    constructor(context: Context, json: Json) : this(File(context.filesDir, "migration_session.json"), json)

    private val mutex = Mutex()

    @Serializable
    data class Saved(
        val mangaIds: Set<Long>,
        val savedAt: Long,
        val results: Map<Long, Result>,
    )

    /** What became of one entry; entries still matching are left out and matched again. */
    @Serializable
    data class Result(
        val kind: Kind,
        val target: Long? = null,
        val missingExtra: Double? = null,
        val currentLatest: Double? = null,
        /** A cover the user chose in the cover chooser, chosen again once covers are found. */
        val coverUrl: String? = null,
    )

    enum class Kind { Matched, Behind, NotFound, Gone }

    /** The saved matches for exactly these entries, or null. */
    suspend fun load(mangaIds: Collection<Long>): Map<Long, Result>? = mutex.withLock {
        val saved = try {
            if (!file.exists()) return null
            json.decodeFromString<Saved>(file.readText())
        } catch (e: Exception) {
            logcat(LogPriority.WARN, e)
            return null
        }
        saved.results.takeIf {
            saved.mangaIds == mangaIds.toSet() && System.currentTimeMillis() - saved.savedAt < MAX_AGE_MS
        }
    }

    /**
     * Saves where every one of [mangaIds] stands: the [items] still in the list, and as gone those
     * that were skipped, hidden or already migrated.
     */
    suspend fun save(mangaIds: Collection<Long>, items: List<MigratingManga>, migrated: Set<Long>) {
        val inList = items.associateBy { it.manga.id }
        val results = mangaIds.mapNotNull { id ->
            val item = inList[id]
            val result = when {
                item == null || id in migrated -> Result(Kind.Gone)
                else -> item.toResult() ?: return@mapNotNull null
            }
            id to result
        }.toMap()
        val text = json.encodeToString(Saved(mangaIds.toSet(), System.currentTimeMillis(), results))
        mutex.withLock {
            try {
                val tmp = File(file.path + ".tmp")
                tmp.writeText(text)
                tmp.renameTo(file)
            } catch (e: Exception) {
                logcat(LogPriority.WARN, e)
            }
        }
    }

    suspend fun clear() = mutex.withLock { file.delete() }

    private fun MigratingManga.toResult(): Result? = when (val r = searchResult.value) {
        SearchResult.Searching -> null
        SearchResult.NotFound -> Result(Kind.NotFound)
        is SearchResult.Success -> Result(
            kind = Kind.Matched,
            target = r.manga.id,
            missingExtra = r.missingExtra,
            coverUrl = cover.value?.takeIf { it.byUser }?.picked?.measure?.url,
        )
        is SearchResult.Behind -> Result(Kind.Behind, target = r.manga.id, currentLatest = r.currentLatest)
    }

    companion object {
        private const val MAX_AGE_MS = 24L * 60 * 60 * 1000
    }
}
