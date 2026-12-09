package mihon.feature.migration.list

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import mihon.feature.migration.list.MigrationSession.Kind
import mihon.feature.migration.list.models.MigratingManga
import mihon.feature.migration.list.models.MigratingManga.SearchResult
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.domain.manga.model.Manga
import java.io.File
import kotlin.coroutines.EmptyCoroutineContext

class MigrationSessionTest {

    @TempDir
    lateinit var dir: File

    private val json = Json { ignoreUnknownKeys = true }

    private fun session() = MigrationSession(File(dir, "session.json"), json)

    private fun item(id: Long, result: SearchResult) = MigratingManga(
        manga = Manga.create().copy(id = id),
        chapterCount = 10,
        latestChapter = 10.0,
        loneExtra = null,
        source = "Old",
        parentContext = EmptyCoroutineContext,
    ).apply { searchResult.value = result }

    private fun success(targetId: Long) = SearchResult.Success(Manga.create().copy(id = targetId), 12, 12.0, "New")

    @Test
    fun `keeps every entry's result for the same entries`() = runBlocking<Unit> {
        val ids = listOf(1L, 2L, 3L, 4L, 5L, 6L)
        val items = listOf(
            item(1, success(101)),
            item(2, SearchResult.NotFound),
            item(3, SearchResult.Behind(Manga.create().copy(id = 103), 8, 8.0, "New", 10.0)),
            item(4, SearchResult.Searching),
            item(6, success(106)),
        )
        session().save(ids, items, migrated = setOf(6L))

        val loaded = session().load(ids.reversed())!!
        loaded[1] shouldBe MigrationSession.Result(Kind.Matched, target = 101)
        loaded[2] shouldBe MigrationSession.Result(Kind.NotFound)
        loaded[3] shouldBe MigrationSession.Result(Kind.Behind, target = 103, currentLatest = 10.0)
        // Still matching: matched again
        loaded[4] shouldBe null
        // Skipped, and migrated
        loaded[5] shouldBe MigrationSession.Result(Kind.Gone)
        loaded[6] shouldBe MigrationSession.Result(Kind.Gone)
    }

    @Test
    fun `other entries start fresh`() = runBlocking<Unit> {
        session().save(listOf(1L, 2L), listOf(item(1, SearchResult.NotFound)), emptySet())
        session().load(listOf(1L, 2L, 3L)) shouldBe null
        session().load(listOf(1L)) shouldBe null
    }

    @Test
    fun `cleared or never saved means nothing to restore`() = runBlocking<Unit> {
        session().load(listOf(1L, 2L)) shouldBe null
        session().save(listOf(1L, 2L), listOf(item(1, SearchResult.NotFound)), emptySet())
        session().clear()
        session().load(listOf(1L, 2L)) shouldBe null
    }
}
