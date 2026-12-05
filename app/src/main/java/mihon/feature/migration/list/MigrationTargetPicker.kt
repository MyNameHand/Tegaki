package mihon.feature.migration.list

/**
 * How batch migration picks the source an entry moves to. Kept apart from
 * [MigrationListScreenModel] so the choice can be tested without extensions.
 *
 * The one hard rule: an automatic pick is never behind the entry being migrated. Moving an entry
 * to a source with fewer chapters loses reading material, so such a match is skipped, and if no
 * source is up to date the entry stays where it is.
 */
internal object MigrationTargetPicker {

    /**
     * Whether a match with [targetLatest] / [targetCount] would lose chapters compared to the
     * current entry's [currentLatest] / [currentCount]. Latest values are chapter numbers, where a
     * negative number means the chapter could not be numbered.
     */
    fun isBehind(currentLatest: Double?, currentCount: Int, targetLatest: Double?, targetCount: Int): Boolean {
        if (currentCount == 0) return false // nothing to lose
        if (targetCount == 0) return true // an empty match is never up to date
        val current = currentLatest?.takeIf { it >= 0 }
        val target = targetLatest?.takeIf { it >= 0 }
        return when {
            current == null -> targetCount < currentCount // only unnumbered chapters: compare counts
            target == null -> true // numbered chapters here, none there
            else -> target < current
        }
    }

    /** How far behind the furthest match a source may be and still take part in spreading. */
    const val SPREAD_TOLERANCE = 2.0

    /**
     * "Spread across sources". [matches] are in the user's priority order and none of them is
     * behind. Keeps those within [SPREAD_TOLERANCE] chapters of the furthest one, so spreading
     * never settles for a source that lags the best available, then takes the one whose source
     * holds the fewest library entries ([load]). Ties keep priority order.
     *
     * When no match has numbered chapters, chapter counts are compared instead.
     */
    fun <R> pickSpread(
        matches: List<R>,
        latest: (R) -> Double?,
        count: (R) -> Int,
        load: (R) -> Int,
    ): R? {
        if (matches.isEmpty()) return null
        val numbered = { m: R -> latest(m)?.takeIf { it >= 0 } }
        val best = matches.mapNotNull(numbered).maxOrNull()
        val close = if (best != null) {
            matches.filter { m -> numbered(m)?.let { it >= best - SPREAD_TOLERANCE } == true }
        } else {
            val most = matches.maxOf(count)
            matches.filter { count(it) >= most - SPREAD_TOLERANCE }
        }
        return close.minByOrNull(load) // first of the least loaded, so ties keep priority order
    }

    /**
     * Searches [sources] in order and returns the first match that is not behind, or null.
     * Stops at the first acceptable match, so it sends no more requests than it needs to.
     */
    suspend fun <S, R> firstUpToDate(
        sources: List<S>,
        isBehind: (R) -> Boolean,
        search: suspend (S) -> R?,
    ): R? {
        for (source in sources) {
            val result = search(source) ?: continue
            if (!isBehind(result)) return result
        }
        return null
    }
}
