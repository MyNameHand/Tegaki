package mihon.feature.migration.list

import android.app.Application
import androidx.annotation.FloatRange
import cafe.adriel.voyager.core.model.StateScreenModel
import cafe.adriel.voyager.core.model.screenModelScope
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.getNameForMangaInfo
import exh.log.xLogE
import exh.source.MERGED_SOURCE_ID
import exh.util.ThrottleManager
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import logcat.LogPriority
import mihon.domain.migration.usecases.MigrateMangaUseCase
import mihon.domain.source.interactor.UpdateMangaFromRemote
import mihon.feature.migration.list.cover.BestCover
import mihon.feature.migration.list.cover.CoverChoice
import mihon.feature.migration.list.models.MigratingManga
import mihon.feature.migration.list.models.MigratingManga.SearchResult
import mihon.feature.migration.list.search.AlternativeTitles
import mihon.feature.migration.list.search.SmartSourceSearchEngine
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.lang.withUIContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.manga.interactor.GetFavorites
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class MigrationListScreenModel(
    mangaIds: Collection<Long>,
    extraSearchQuery: String?,
    // KMK -->
    runManually: Boolean = false,
    // KMK <--
    val preferences: SourcePreferences = Injekt.get(),
    private val sourceManager: SourceManager = Injekt.get(),
    private val getManga: GetManga = Injekt.get(),
    private val networkToLocalManga: NetworkToLocalManga = Injekt.get(),
    private val getChaptersByMangaId: GetChaptersByMangaId = Injekt.get(),
    private val migrateManga: MigrateMangaUseCase = Injekt.get(),
    private val updateMangaFromRemote: UpdateMangaFromRemote = Injekt.get(),
    private val getFavorites: GetFavorites = Injekt.get(),
    // KMK -->
    private val context: Application = Injekt.get(),
    // KMK <--
) : StateScreenModel<MigrationListScreenModel.State>(State()) {

    private val smartSearchEngine = SmartSourceSearchEngine(extraSearchQuery)

    // SY -->
    private val throttleManager = ThrottleManager()
    // SY <--

    val items
        inline get() = state.value.items

    private var hideUnmatched = preferences.migrationHideUnmatched.get()
    private var hideWithoutUpdates = preferences.migrationHideWithoutUpdates.get()
    // KMK -->
    private var prioritizeByChapters = preferences.migrationPrioritizeByChapters.get()
    private var deepSearchMode = preferences.migrationDeepSearchMode.get()
    // KMK <--
    private var spreadAcrossSources = preferences.migrationSpreadAcrossSources.get()

    // KMK -->
    private var pickBestCover = preferences.migrationPickBestCover.get()
    private val bestCover = BestCover()

    /** Entries whose covers are being fetched at once; each fetches up to five images. */
    private val coverSemaphore = Semaphore(3)
    // KMK <--

    private val navigateBackChannel = Channel<Unit>()
    val navigateBackEvent = navigateBackChannel.receiveAsFlow()

    private var migrateJob: Job? = null

    // KMK -->
    /** Tegaki: saves the matches as they come, see [MigrationSession]. Not for single entries. */
    private val session = MigrationSession(context, Injekt.get())
    private val sessionIds = mangaIds.toList()
    private val useSession = !runManually && sessionIds.size > 1
    private val migrated: MutableSet<Long> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    @Volatile
    private var sessionEnded = false

    // Set while the list is put back from the session (declared before init, which starts it)
    private var restored = false
    private var restoredCovers = emptyList<Pair<MigratingManga, String?>>()
    // KMK <--

    init {
        screenModelScope.launchIO {
            // KMK -->
            bestCover.finder.clearPreviews()
            // KMK <--
            val manga = mangaIds
                .map {
                    async {
                        val manga = getManga.await(it) ?: return@async null
                        val chapterInfo = getChapterInfo(it)
                        MigratingManga(
                            manga = manga,
                            chapterCount = chapterInfo.chapterCount,
                            latestChapter = chapterInfo.latestChapter,
                            loneExtra = chapterInfo.loneExtra,
                            source = sourceManager.getOrStub(manga.source).getNameForMangaInfo(
                                // KMK -->
                                if (manga.source == MERGED_SOURCE_ID) {
                                    sourceManager.getMergedSources(manga.id)
                                } else {
                                    null
                                },
                                // KMK <--
                            ),
                            parentContext = screenModelScope.coroutineContext,
                            // KMK -->
                        ).apply {
                            if (runManually) searchResult.value = SearchResult.NotFound
                            // KMK <--
                        }
                    }
                }
                .awaitAll()
                .filterNotNull()
                // KMK -->
                .let { restoreSession(it) }
            // KMK <--
            mutableState.update { it.copy(items = manga.toImmutableList()) }
            // KMK -->
            if (restored) {
                restoredCovers.forEach { (item, coverUrl) ->
                    val target = (item.searchResult.value as? SearchResult.Success)?.manga ?: return@forEach
                    findCover(item, target, coverUrl)
                }
                restoredCovers = emptyList()
                updateMigrationProgress()
            }
            // KMK <--
            // KMK -->
            if (runManually) return@launchIO
            // KMK <--
            runMigrations(manga)
        }
    }

    // KMK -->
    /**
     * Tegaki: puts back the matches saved for these entries (see [MigrationSession]); entries that
     * were skipped or migrated are left out, and those not matched yet are matched as usual.
     */
    private suspend fun restoreSession(items: List<MigratingManga>): List<MigratingManga> {
        val saved = (if (useSession) session.load(sessionIds) else null) ?: return items
        val covers = mutableListOf<Pair<MigratingManga, String?>>()
        val kept = items.filter { item ->
            val result = saved[item.manga.id] ?: return@filter true
            val target = result.target?.let { getManga.await(it) }
            when (result.kind) {
                MigrationSession.Kind.Gone -> return@filter false
                MigrationSession.Kind.NotFound -> item.searchResult.value = SearchResult.NotFound
                MigrationSession.Kind.Matched -> if (target != null) {
                    item.searchResult.value = target.toSuccessSearchResult(missingExtra = result.missingExtra)
                    covers += item to result.coverUrl
                }
                MigrationSession.Kind.Behind -> if (target != null) {
                    item.searchResult.value = target.toBehindSearchResult(currentLatest = result.currentLatest)
                }
            }
            true
        }
        restored = true
        restoredCovers = covers
        return kept
    }

    private suspend fun saveSession() {
        if (useSession && !sessionEnded) session.save(sessionIds, items, migrated)
    }

    /** The user is done with this list: its matches are not kept. */
    fun endSession() {
        sessionEnded = true
        if (useSession) launchIO { session.clear() }
    }
    // KMK <--

    private suspend fun getChapterInfo(id: Long) = getChaptersByMangaId.await(id).let { chapters ->
        ChapterInfo(
            latestChapter = chapters.maxOfOrNull { it.chapterNumber },
            chapterCount = chapters.size,
            loneExtra = MigrationTargetPicker.loneExtra(chapters.map { it.chapterNumber }),
        )
    }

    private suspend fun Manga.toSuccessSearchResult(missingExtra: Double? = null): SearchResult.Success {
        val chapterInfo = getChapterInfo(id)
        val source = sourceManager.getOrStub(source).getNameForMangaInfo()
        return SearchResult.Success(
            manga = this,
            chapterCount = chapterInfo.chapterCount,
            latestChapter = chapterInfo.latestChapter,
            source = source,
            missingExtra = missingExtra,
        )
    }

    private suspend fun runMigrations(mangas: List<MigratingManga>) {
        // SY -->
        throttleManager.resetThrottle()
        // SY <--
        // KMK -->
        // val prioritizeByChapters = preferences.migrationPrioritizeByChapters.get()
        // val deepSearchMode = preferences.migrationDeepSearchMode.get()
        // KMK <--

        val sources = preferences.migrationSources.get()
            .mapNotNull { sourceManager.get(it) }
        // Library entries per source, kept current as this batch assigns targets, so spreading
        // accounts for both the existing library and the entries moved so far.
        val load = if (spreadAcrossSources) {
            getFavorites.await().groupingBy { it.source }.eachCount().toMutableMap()
        } else {
            mutableMapOf()
        }
        // KMK -->
        // Matches put back from a saved session count as already moved
        if (spreadAcrossSources) {
            mangas.forEach { manga ->
                val target = (manga.searchResult.value as? SearchResult.Success)?.manga ?: return@forEach
                load.merge(target.source, 1, Int::plus)
                load.merge(manga.manga.source, -1, Int::plus)
            }
        }
        // KMK <--

        // KMK -->
        // Keeps the app running if the user leaves while matching (see MigrationKeepAliveJob)
        MigrationKeepAlive.update(context, MigrationKeepAlive.Progress(migrating = false, done = 0, total = mangas.size))
        try {
            matchAll(mangas, sources, load)
            problemsFirst()
        } finally {
            if (migrateJob == null) {
                if (currentCoroutineContext().isActive) {
                    MigrationKeepAlive.matchingFinished(
                        found = items.count { it.searchResult.value is SearchResult.Success },
                        total = items.size,
                    )
                }
                MigrationKeepAlive.update(context, null)
            }
        }
    }

    private suspend fun matchAll(
        mangas: List<MigratingManga>,
        sources: List<Source>,
        load: MutableMap<Long, Int>,
    ) {
        // KMK <--
        for (manga in mangas) {
            // A trailing lone extra (26 -> 26.5) does not have to be matched; split parts do.
            val mustReach = MigrationTargetPicker.effectiveLatest(manga.latestChapter, manga.loneExtra)
            val isBehind = { match: Pair<Manga, ChapterInfo> ->
                MigrationTargetPicker.isBehind(
                    currentLatest = mustReach,
                    currentCount = manga.chapterCount,
                    targetLatest = match.second.latestChapter,
                    targetCount = match.second.chapterCount,
                )
            }
            val closer = compareBy<Pair<Manga, ChapterInfo>>({ it.second.latestChapter ?: -1.0 }, { it.second.chapterCount })
            if (!currentCoroutineContext().isActive) break
            if (manga.manga.id !in state.value.mangaIds) continue
            if (manga.searchResult.value != SearchResult.Searching) continue
            if (!manga.migrationScope.isActive) continue

            val pick = try {
                // KMK -->
                manga.searchingJob = manga.migrationScope.async {
                    // KMK <--
                    // Searches every selected source at once, for the modes that compare them all.
                    suspend fun searchAll() = Semaphore(5).let { sourceSemaphore ->
                        sources.map { source ->
                            async innerAsync@{
                                sourceSemaphore.withPermit {
                                    val result = searchSource(manga.manga, source, deepSearchMode)
                                    if (result == null || result.second.chapterCount == 0) return@innerAsync null
                                    result
                                }
                            }
                        }
                            .mapNotNull { it.await() }
                    }
                    // Never pick a match that would lose chapters, even the furthest one; the
                    // closest of those is only offered.
                    fun split(all: List<Pair<Manga, ChapterInfo>>, choose: (List<Pair<Manga, ChapterInfo>>) -> Pair<Manga, ChapterInfo>?) =
                        all.partition { !isBehind(it) }.let { (upToDate, behind) ->
                            MigrationTargetPicker.Pick(choose(upToDate), behind.maxWithOrNull(closer))
                        }
                    when {
                        spreadAcrossSources -> split(searchAll()) { upToDate ->
                            MigrationTargetPicker.pickSpread(
                                upToDate,
                                latest = { it.second.latestChapter },
                                count = { it.second.chapterCount },
                                load = { load[it.first.source] ?: 0 },
                            )
                        }
                        prioritizeByChapters -> split(searchAll()) { upToDate ->
                            upToDate.maxByOrNull { it.second.latestChapter ?: 0.0 }
                        }
                        else -> MigrationTargetPicker.firstUpToDate(sources, isBehind, closer) { source ->
                            searchSource(manga.manga, source, deepSearchMode)
                        }
                    }
                }
                // KMK -->
                manga.searchingJob?.await()
                // KMK <--
            } catch (_: CancellationException) {
                continue
            }
            val result = pick?.match
            val shown = result ?: pick?.closestBehind

            if (shown != null && shown.first.thumbnailUrl == null) {
                try {
                    updateMangaFromRemote(shown.first, fetchDetails = true, manualFetch = true).getOrThrow().manga
                } catch (e: CancellationException) {
                    throw e
                    // KMK -->
                    // Throwable, not Exception: getOrThrow() rethrows an Error from the extension (TODO(), a class
                    // missing from the app), which would crash the app instead of leaving the cover out
                } catch (_: Throwable) {
                    // KMK <--
                }
            }

            manga.searchResult.value = when {
                result != null -> result.first.toSuccessSearchResult(
                    missingExtra = MigrationTargetPicker.missingExtra(manga.loneExtra, result.second.latestChapter),
                )
                shown != null -> shown.first.toBehindSearchResult(currentLatest = mustReach)
                else -> SearchResult.NotFound
            }
            // KMK -->
            if (result != null) findCover(manga, result.first)
            // KMK <--

            if (shown == null && hideUnmatched) {
                removeManga(manga)
            }
            if (result != null &&
                hideWithoutUpdates &&
                (result.second.latestChapter ?: 0.0) <= (manga.latestChapter ?: 0.0)
            ) {
                removeManga(manga)
            }

            // Only count entries that survived the hide options: those are the ones being moved.
            if (spreadAcrossSources && result != null && items.any { it === manga }) {
                load.merge(result.first.source, 1, Int::plus)
                load.merge(manga.manga.source, -1, Int::plus)
            }

            updateMigrationProgress()
            // KMK -->
            if (migrateJob == null) {
                MigrationKeepAlive.update(
                    context,
                    MigrationKeepAlive.Progress(migrating = false, done = state.value.finishedCount, total = items.size),
                )
            }
            // KMK <--
        }
    }

    private suspend fun searchSource(
        manga: Manga,
        source: Source,
        deepSearchMode: Boolean,
    ): Pair<Manga, ChapterInfo>? {
        return try {
            // Sources list different titles for the same series, so match against all of them.
            val alternativeTitles = AlternativeTitles.fromDescription(manga.description)
            val searchResult = smartSearchEngine.migrationSearch(source, manga.title, alternativeTitles, deepSearchMode)

            if (searchResult == null || (searchResult.url == manga.url && source.id == manga.source)) return null

            val localManga = networkToLocalManga(searchResult)
            try {
                updateMangaFromRemote(
                    manga = localManga,
                    fetchChapters = true,
                    // SY -->
                    throttleFunc = throttleManager::throttle,
                    // SY <--
                ).getOrThrow()
                // KMK -->
                // Throwable, not Exception: getOrThrow() rethrows an Error from the extension (TODO(), a class missing
                // from the app), which would crash the app instead of keeping the title without its chapters
            } catch (e: Throwable) {
                // KMK <--
                logcat(LogPriority.ERROR, e)
            }
            localManga to getChapterInfo(localManga.id)
        } catch (e: CancellationException) {
            throw e
            // KMK -->
            // Throwable, not Exception: an Error from the extension's search (TODO(), a class missing from the app)
            // would crash the app. The source only counts as not found, so log the Error's stack trace.
        } catch (e: Throwable) {
            if (e is Error) {
                xLogE("Migration search failed in ${source.name} (${source.lang}, ${source.id})", e)
            }
            // KMK <--
            null
        }
    }

    private suspend fun updateMigrationProgress() {
        mutableState.update { state ->
            state.copy(
                // KMK -->
                finishedCount = state.items.count { it.searchResult.value != SearchResult.Searching },
                migrationComplete = state.migrationComplete(),
                // KMK <--
            )
        }
        if (items.isEmpty()) {
            // KMK -->
            endSession()
            // KMK <--
            navigateBack()
            // KMK -->
            return
            // KMK <--
        }
        // KMK -->
        saveSession()
        // KMK <--
    }

    // KMK -->
    /**
     * Tegaki: once matching is done, bring the entries that need a look to the top: not found, then
     * behind, then the matches, each in its original order. Done once, so nothing moves afterwards
     * while the user works through them.
     */
    private fun problemsFirst() {
        fun rank(item: MigratingManga) = when (item.searchResult.value) {
            SearchResult.NotFound -> 0
            is SearchResult.Behind -> 1
            else -> 2
        }
        mutableState.update { state ->
            val sorted = state.items.sortedBy(::rank)
            if (sorted.indices.all { sorted[it] === state.items[it] }) {
                state
            } else {
                state.copy(items = sorted.toImmutableList(), problemsSorted = state.problemsSorted + 1)
            }
        }
    }
    // KMK <--

    private suspend fun Manga.toBehindSearchResult(currentLatest: Double?): SearchResult.Behind {
        val chapterInfo = getChapterInfo(id)
        return SearchResult.Behind(
            manga = this,
            chapterCount = chapterInfo.chapterCount,
            latestChapter = chapterInfo.latestChapter,
            source = sourceManager.getOrStub(source).getNameForMangaInfo(),
            currentLatest = currentLatest,
        )
    }

    /** "Use anyway": accept a match that is behind, which the user has looked at. */
    fun useBehindMatch(mangaId: Long) {
        screenModelScope.launchIO {
            val item = items.find { it.manga.id == mangaId } ?: return@launchIO
            val behind = item.searchResult.value as? SearchResult.Behind ?: return@launchIO
            item.searchResult.value = SearchResult.Success(
                manga = behind.manga,
                chapterCount = behind.chapterCount,
                latestChapter = behind.latestChapter,
                source = behind.source,
            )
            // KMK -->
            findCover(item, behind.manga)
            // KMK <--
            updateMigrationProgress()
        }
    }

    // KMK -->
    private fun State.migrationComplete() =
        // KMK <--
        items.all { it.searchResult.value != SearchResult.Searching } &&
            items.any { it.searchResult.value is SearchResult.Success }

    /** Set a manga picked from manual search to be used as migration target */
    fun useMangaForMigration(current: Long, target: Long, onMissingChapters: () -> Unit) {
        val migratingManga = items.find { it.manga.id == current } ?: return
        migratingManga.searchResult.value = SearchResult.Searching
        screenModelScope.launchIO {
            val result = migratingManga.migrationScope.async {
                val manga = getManga.await(target) ?: return@async null
                try {
                    val source = sourceManager.get(manga.source)!!
                    updateMangaFromRemote(
                        source = source,
                        manga = manga,
                        fetchChapters = true,
                        // SY -->
                        throttleFunc = throttleManager::throttle,
                        // SY <--
                    ).getOrThrow().manga
                    // KMK -->
                    // Throwable, not Exception: getOrThrow() rethrows an Error from the extension (TODO(), a class
                    // missing from the app), which would crash the app instead of showing the title as not found
                } catch (_: Throwable) {
                    // KMK <--
                    null
                }
            }
                .await()

            if (result == null) {
                migratingManga.searchResult.value = SearchResult.NotFound
                withUIContext { onMissingChapters() }
                return@launchIO
            }

            migratingManga.searchResult.value = result.toSuccessSearchResult()
            // KMK -->
            findCover(migratingManga, result)
            // KMK <--
            updateMigrationProgress()
        }
    }

    fun migrateMangas() {
        migrateMangas(replace = true)
    }

    fun copyMangas() {
        migrateMangas(replace = false)
    }

    private fun migrateMangas(replace: Boolean) {
        migrateJob = screenModelScope.launchIO {
            mutableState.update { it.copy(dialog = Dialog.Progress(0f)) }
            val items = items
            // KMK -->
            MigrationKeepAlive.update(context, MigrationKeepAlive.Progress(migrating = true, done = 0, total = items.size))
            // KMK <--
            try {
                items.forEachIndexed { index, manga ->
                    try {
                        ensureActive()
                        val target = manga.searchResult.value.let {
                            if (it is SearchResult.Success) {
                                it.manga
                            } else {
                                null
                            }
                        }
                        if (target != null) {
                            migrateManga(
                                current = manga.manga,
                                target = target,
                                replace = replace,
                                // SY -->
                                throttleFunc = throttleManager::throttle,
                                // SY <--
                            )
                            // KMK -->
                            // Tegaki: the entry has moved; if cancelled while its cover search
                            // finishes, it still gets whatever cover is ready
                            try {
                                manga.coverJob?.join()
                            } finally {
                                applyCover(manga, target)
                                migrated += manga.manga.id
                            }
                            saveSession()
                            // KMK <--
                        }
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        logcat(LogPriority.WARN, throwable = e)
                    }
                    mutableState.update {
                        it.copy(dialog = Dialog.Progress((index.toFloat() / items.size).coerceAtMost(1f)))
                    }
                    // KMK -->
                    MigrationKeepAlive.update(
                        context,
                        MigrationKeepAlive.Progress(migrating = true, done = index + 1, total = items.size),
                    )
                    // KMK <--
                }

                // KMK -->
                endSession()
                // KMK <--
                navigateBack()
            } finally {
                mutableState.update { it.copy(dialog = null) }
                migrateJob = null
                // KMK -->
                val stillMatching = items.any { it.searchResult.value == SearchResult.Searching }
                MigrationKeepAlive.update(
                    context,
                    if (stillMatching) {
                        MigrationKeepAlive.Progress(migrating = false, done = state.value.finishedCount, total = items.size)
                    } else {
                        null
                    },
                )
                // KMK <--
            }
        }
    }

    fun cancelMigrate() {
        migrateJob?.cancel()
        migrateJob = null
    }

    private suspend fun navigateBack() {
        navigateBackChannel.send(Unit)
    }

    fun migrateNow(mangaId: Long, replace: Boolean) {
        screenModelScope.launchIO {
            val manga = items.find { it.manga.id == mangaId } ?: return@launchIO
            val target = (manga.searchResult.value as? SearchResult.Success)?.manga ?: return@launchIO
            migrateManga(current = manga.manga, target = target, replace = replace)
            // KMK -->
            manga.coverJob?.join()
            applyCover(manga, target)
            // KMK <--

            removeManga(mangaId)
        }
    }

    // KMK -->
    /** Cancel searching without remove it from list so user can perform manual search */
    fun cancelManga(mangaId: Long) {
        screenModelScope.launchIO {
            val item = items.find { it.manga.id == mangaId } ?: return@launchIO
            item.searchingJob?.cancel()
            item.searchingJob = null
            item.searchResult.value = SearchResult.NotFound
            updateMigrationProgress()
        }
    }
    // KMK <--

    fun removeManga(mangaId: Long) {
        screenModelScope.launchIO {
            val item = items.find { it.manga.id == mangaId } ?: return@launchIO
            removeManga(item)
            item.migrationScope.cancel()
            updateMigrationProgress()
        }
    }

    private fun removeManga(item: MigratingManga) {
        // KMK -->
        item.coverJob?.cancel()
        // KMK <--
        mutableState.update { it.copy(items = items.toPersistentList().remove(item)) }
    }

    override fun onDispose() {
        super.onDispose()
        // KMK -->
        MigrationKeepAlive.update(context, null)
        // KMK <--
        items.forEach {
            it.migrationScope.cancel()
        }
        // KMK -->
        launchIO { bestCover.finder.clearPreviews() }
        // KMK <--
    }

    fun showMigrateDialog(copy: Boolean) {
        mutableState.update { state ->
            state.copy(
                dialog = Dialog.Migrate(
                    copy = copy,
                    // KMK -->
                    totalCount = state.items.size,
                    skippedCount = state.items.count { it.searchResult.value !is SearchResult.Success },
                    // KMK <--
                ),
            )
        }
    }

    fun showExitDialog() {
        mutableState.update {
            it.copy(dialog = Dialog.Exit)
        }
    }

    fun dismissDialog() {
        mutableState.update { it.copy(dialog = null) }
    }

    // KMK -->
    fun openOptionsDialog() {
        mutableState.update {
            it.copy(dialog = Dialog.Options)
        }
    }

    fun updateOptions() {
        hideUnmatched = preferences.migrationHideUnmatched.get()
        hideWithoutUpdates = preferences.migrationHideWithoutUpdates.get()
        prioritizeByChapters = preferences.migrationPrioritizeByChapters.get()
        deepSearchMode = preferences.migrationDeepSearchMode.get()
        spreadAcrossSources = preferences.migrationSpreadAcrossSources.get()
        pickBestCover = preferences.migrationPickBestCover.get()
    }

    /**
     * Tegaki: looks for the best cover for [item] moving to [target]: the entry's own cover, those
     * of [target] and the other up-to-date [matches], and MangaDex's (see [CoverPicker]). The entry
     * keeps a cover the user set on it, so none is looked for then.
     */
    private fun findCover(item: MigratingManga, target: Manga, userCoverUrl: String? = null) {
        item.coverJob?.cancel()
        item.cover.value = null
        if (!pickBestCover || !bestCover.appliesTo(item.manga)) return
        item.cover.value = CoverChoice(searching = true)
        item.coverJob = item.migrationScope.launch {
            coverSemaphore.withPermit {
                item.cover.value = bestCover.find(item.manga, item.source, target)
                    // KMK -->
                    ?.let { choice ->
                        // A cover the user chose before the list was closed, when it is still found
                        val chosen = userCoverUrl?.let { url -> choice.candidates.firstOrNull { it.measure.url == url } }
                        if (chosen != null) choice.copy(picked = chosen, byUser = true) else choice
                    }
                // KMK <--
            }
        }
    }

    /** The cover chooser: use [url], one of the candidates found for [mangaId]. */
    fun chooseCover(mangaId: Long, url: String) {
        val item = items.find { it.manga.id == mangaId } ?: return
        val choice = item.cover.value ?: return
        val found = choice.candidates.firstOrNull { it.measure.url == url } ?: return
        item.cover.value = choice.copy(picked = found, byUser = true)
        screenModelScope.launchIO { saveSession() }
    }

    fun openCoverChooser(mangaId: Long) {
        mutableState.update { it.copy(dialog = Dialog.ChooseCover(mangaId)) }
    }

    private fun applyCover(item: MigratingManga, target: Manga) {
        bestCover.apply(item.manga, target, item.cover.value)
    }
    // KMK <--

    data class ChapterInfo(
        val latestChapter: Double?,
        val chapterCount: Int,
        val loneExtra: Double? = null,
    )

    sealed interface Dialog {
        data class Migrate(val copy: Boolean, val totalCount: Int, val skippedCount: Int) : Dialog
        data class Progress(@FloatRange(0.0, 1.0) val progress: Float) : Dialog
        data object Exit : Dialog

        // KMK -->
        data object Options : Dialog
        data class ChooseCover(val mangaId: Long) : Dialog
        // KMK <--
    }

    data class State(
        val items: ImmutableList<MigratingManga> = persistentListOf(),
        val finishedCount: Int = 0,
        val migrationComplete: Boolean = false,
        val dialog: Dialog? = null,
        // KMK -->
        /** Tegaki: bumped when [problemsFirst] reorders the list, so it scrolls to the top. */
        val problemsSorted: Int = 0,
        // KMK <--
    ) {
        val mangaIds: List<Long> = items.map { it.manga.id }
    }
}
