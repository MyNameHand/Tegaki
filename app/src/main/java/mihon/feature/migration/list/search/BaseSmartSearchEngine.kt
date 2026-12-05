package mihon.feature.migration.list.search

import com.aallam.similarity.NormalizedLevenshtein
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope
import tachiyomi.core.common.util.QuerySanitizer.sanitize
import java.util.Locale

typealias SearchAction<T> = suspend (String) -> List<T>

/** The names a candidate is listed under on its own details page (title and alternative names). */
typealias NamesAction<T> = suspend (T) -> List<String>

abstract class BaseSmartSearchEngine<T>(
    private val extraSearchParams: String? = null,
    private val eligibleThreshold: Double = MIN_ELIGIBLE_THRESHOLD,
) {
    private val normalizedLevenshtein = NormalizedLevenshtein()

    protected abstract fun getTitle(result: T): String

    /** Identifies a result, so the same entry returned by several queries is considered once. */
    protected open fun getKey(result: T): Any = result as Any

    /**
     * [alternativeTitles] are other names the series goes by. A result is scored against the best
     * of all of them, so a source listing the English title still matches an entry stored under
     * its romaji one, and the other way round. Empty keeps the original single-title behaviour.
     */
    protected suspend fun regularSearch(
        searchAction: SearchAction<T>,
        title: String,
        alternativeTitles: List<String> = emptyList(),
    ): T? {
        return baseSearch(searchAction, listOf(title)) {
            if (alternativeTitles.isEmpty()) {
                normalizedLevenshtein.similarity(title, getTitle(it))
            } else {
                bestSimilarity(listOf(title) + alternativeTitles, getTitle(it))
            }
        }
    }

    protected suspend fun deepSearch(
        searchAction: SearchAction<T>,
        title: String,
        alternativeTitles: List<String> = emptyList(),
    ): T? {
        val cleanedTitle = cleanDeepSearchTitle(title)
        val cleanedTitles = listOf(cleanedTitle) + alternativeTitles.map(::cleanDeepSearchTitle)

        val queries = getDeepSearchQueries(cleanedTitle)

        return baseSearch(searchAction, queries) {
            val cleanedMangaTitle = cleanDeepSearchTitle(getTitle(it))
            cleanedTitles.maxOf { known -> normalizedLevenshtein.similarity(known, cleanedMangaTitle) }
        }
    }

    /**
     * Migration's search. Unlike [regularSearch] / [deepSearch] it never accepts a result on title
     * similarity alone unless it is strong, and has no "a lone result is always right" shortcut —
     * measured on a real library against Atsumaru, those two let ~6% of entries migrate to a
     * different series. A candidate is accepted when:
     * - its title scores at least [STRONG_MATCH] against one of the entry's titles **and** has the
     *   same distinctive words ([AlternativeTitles.sameWords]), or
     * - its title is exactly one of the entry's names, or
     * - it lists a name the entry also lists ([AlternativeTitles.sharesName]), checked on the
     *   candidate's details page via [namesAction] for the best [MAX_NAME_CHECKS] candidates.
     *
     * If the main title finds nothing acceptable, the entry's alternative titles are searched too
     * ([AlternativeTitles.retryQueries]).
     */
    protected suspend fun verifiedSearch(
        searchAction: SearchAction<T>,
        namesAction: NamesAction<T>,
        title: String,
        alternativeTitles: List<String>,
        deep: Boolean,
    ): T? {
        val known = listOf(title) + alternativeTitles
        val checked = mutableSetOf<Any>()

        // Strong: close in spelling to one of the entry's titles AND made of the same distinctive words.
        val (first, strong) = if (deep) {
            val cleanedKnown = known.map(::cleanDeepSearchTitle)
            val strong = { result: T ->
                val cleaned = cleanDeepSearchTitle(getTitle(result))
                cleanedKnown.any { k ->
                    normalizedLevenshtein.similarity(k, cleaned) >= STRONG_MATCH && AlternativeTitles.sameWords(k, cleaned)
                }
            }
            candidates(searchAction, getDeepSearchQueries(cleanDeepSearchTitle(title))) {
                val cleaned = cleanDeepSearchTitle(getTitle(it))
                cleanedKnown.maxOf { k -> normalizedLevenshtein.similarity(k, cleaned) }
            } to strong
        } else {
            candidates(searchAction, listOf(title)) { bestSimilarity(known, getTitle(it)) } to strongMatch(known)
        }
        verify(first, known, checked, namesAction, strong)?.let { return it }

        val retries = AlternativeTitles.retryQueries(title, alternativeTitles)
        if (retries.isEmpty()) return null
        val more = candidates(searchAction, retries) { bestSimilarity(known, getTitle(it)) }
        return verify(more, known, checked, namesAction, strongMatch(known))
    }

    private fun strongMatch(known: List<String>): (T) -> Boolean = { result ->
        val candidate = getTitle(result).lowercase(Locale.ROOT)
        known.any { k ->
            val lower = k.lowercase(Locale.ROOT)
            normalizedLevenshtein.similarity(lower, candidate) >= STRONG_MATCH && AlternativeTitles.sameWords(lower, candidate)
        }
    }

    /** Every result of [queries], best score first, each once. Failed queries count as no results. */
    private suspend fun candidates(
        searchAction: SearchAction<T>,
        queries: List<String>,
        score: (T) -> Double,
    ): List<SearchEntry<T>> = supervisorScope {
        queries.map { query ->
            async(Dispatchers.Default) {
                val builtQuery = if (!extraSearchParams.isNullOrBlank()) "$query ${extraSearchParams.trim()}" else query
                try {
                    searchAction(builtQuery.sanitize())
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    emptyList()
                }
            }
        }
            .flatMap { it.await() }
            .distinctBy(::getKey)
            .map { SearchEntry(it, score(it)) }
            .sortedByDescending { it.distance }
    }

    private suspend fun verify(
        candidates: List<SearchEntry<T>>,
        known: List<String>,
        checked: MutableSet<Any>,
        namesAction: NamesAction<T>,
        strong: (T) -> Boolean,
    ): T? {
        // Best first: a strong title match, or a candidate titled exactly as one of the entry's names.
        candidates.firstOrNull { strong(it.entry) || AlternativeTitles.sharesName(known, listOf(getTitle(it.entry))) }
            ?.let { return it.entry }
        // A candidate already looked up for an earlier query is not fetched again.
        for (candidate in candidates.filter { getKey(it.entry) !in checked }.take(MAX_NAME_CHECKS)) {
            checked += getKey(candidate.entry)
            val theirs = try {
                namesAction(candidate.entry)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
            if (AlternativeTitles.sharesName(known, listOf(getTitle(candidate.entry)) + theirs)) return candidate.entry
        }
        return null
    }

    private fun bestSimilarity(knownTitles: List<String>, candidate: String): Double {
        val lowerCandidate = candidate.lowercase(Locale.ROOT)
        return knownTitles.maxOf { normalizedLevenshtein.similarity(it.lowercase(Locale.ROOT), lowerCandidate) }
    }

    private suspend fun baseSearch(
        searchAction: SearchAction<T>,
        queries: List<String>,
        calculateDistance: (T) -> Double,
    ): T? {
        val eligibleManga = supervisorScope {
            queries.map { query ->
                async(Dispatchers.Default) {
                    val builtQuery = if (!extraSearchParams.isNullOrBlank()) {
                        "$query ${extraSearchParams.trim()}"
                    } else {
                        query
                    }

                    val candidates = searchAction(
                        builtQuery
                            // KMK -->
                            .sanitize(),
                        // KMK <--
                    )
                    candidates
                        .map {
                            val distance = if (queries.size > 1 || candidates.size > 1) {
                                calculateDistance(it)
                            } else {
                                1.0
                            }
                            SearchEntry(it, distance)
                        }
                        .filter { it.distance >= eligibleThreshold }
                }
            }
                .flatMap { it.await() }
        }

        return eligibleManga.maxByOrNull { it.distance }?.entry
    }

    private fun cleanDeepSearchTitle(title: String): String {
        val preTitle = title.lowercase(Locale.getDefault())

        // Remove text in brackets
        var cleanedTitle = removeTextInBrackets(preTitle, true)
        if (cleanedTitle.length <= 5) { // Title is suspiciously short, try parsing it backwards
            cleanedTitle = removeTextInBrackets(preTitle, false)
        }

        // Strip chapter reference RU
        cleanedTitle = cleanedTitle.replace(chapterRefCyrillicRegexp, " ").trim()

        // Strip non-special characters
        val cleanedTitleEng = cleanedTitle.replace(titleRegex, " ")

        // Do not strip foreign language letters if cleanedTitle is too short
        cleanedTitle = if (cleanedTitleEng.length <= 5) {
            cleanedTitle.replace(titleCyrillicRegex, " ")
        } else {
            cleanedTitleEng
        }

        // Strip splitters and consecutive spaces
        cleanedTitle = cleanedTitle.trim().replace(" - ", " ").replace(consecutiveSpacesRegex, " ").trim()

        return cleanedTitle
    }

    private fun removeTextInBrackets(text: String, readForward: Boolean): String {
        val openingChars = if (readForward) "([<{" else ")]}>"
        val closingChars = if (readForward) ")]}>" else "([<{"
        var depth = 0

        // KMK -->
        val result = buildString {
            for (char in (if (readForward) text else text.reversed())) {
                when {
                    char in openingChars -> depth++
                    char in closingChars && depth > 0 -> {
                        depth-- // Avoid depth going negative on mismatched closing
                        // Unmatched closing bracket (depth = 0) -> treat as normal text
                    }
                    else -> if (depth == 0) {
                        append(char)
                    }
                }
            }
        }
        // If reading backward, the result is reversed
        return if (readForward) result else result.reversed()
        // KMK <--
    }

    private fun getDeepSearchQueries(cleanedTitle: String): List<String> {
        val splitCleanedTitle = cleanedTitle.split(" ")
        val splitSortedByLargest = splitCleanedTitle.sortedByDescending { it.length }

        if (splitCleanedTitle.isEmpty()) {
            return emptyList()
        }

        // Search cleaned title
        // Search two largest words
        // Search largest word
        // Search first two words
        // Search first word
        val searchQueries = listOf(
            listOf(cleanedTitle),
            splitSortedByLargest.take(2),
            splitSortedByLargest.take(1),
            splitCleanedTitle.take(2),
            splitCleanedTitle.take(1),
        )

        return searchQueries
            .map { it.joinToString(" ").trim() }
            .distinct()
    }

    companion object {
        const val MIN_ELIGIBLE_THRESHOLD = 0.4

        /** Title similarity that is accepted without checking names (see [verifiedSearch]). */
        const val STRONG_MATCH = 0.7

        /** Details pages fetched per search to look for a shared name. */
        const val MAX_NAME_CHECKS = 3

        private val titleRegex = Regex("[^a-zA-Z0-9- ]")
        private val titleCyrillicRegex = Regex("[^\\p{L}0-9- ]")
        private val consecutiveSpacesRegex = Regex(" +")
        private val chapterRefCyrillicRegexp = Regex("""((- часть|- глава) \d*)""")
    }
}

data class SearchEntry<T>(val entry: T, val distance: Double)
