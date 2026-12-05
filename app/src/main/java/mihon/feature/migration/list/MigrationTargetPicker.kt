package mihon.feature.migration.list

import kotlin.math.floor

/**
 * How batch migration picks the source an entry moves to. Kept apart from
 * [MigrationListScreenModel] so the choice can be tested without extensions.
 *
 * The one hard rule: an automatic pick is never behind the entry being migrated. Moving an entry
 * to a source with fewer chapters loses reading material, so such a match is skipped, and if no
 * source is up to date the entry stays where it is.
 */
object MigrationTargetPicker {

    /**
     * Whether a match with [targetLatest] / [targetCount] would lose chapters compared to the
     * current entry's [currentLatest] / [currentCount]. Latest values are chapter numbers, where a
     * negative number means the chapter could not be numbered.
     */
    fun isBehind(currentLatest: Double?, currentCount: Int, targetLatest: Double?, targetCount: Int): Boolean {
        if (currentCount == 0) return false // nothing to lose
        if (targetCount == 0) return true // an empty match is never up to date
        val current = currentLatest?.takeIf { it >= 0 }?.let(::round2)
        val target = targetLatest?.takeIf { it >= 0 }?.let(::round2)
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

    /** What a search settled on: the match to use, and otherwise the closest one that was behind. */
    data class Pick<R>(val match: R?, val closestBehind: R?)

    /**
     * Searches [sources] in order and picks the first match that is not behind. Stops there, so
     * it sends no more requests than it needs to. Matches that were behind are remembered so the
     * closest of them ([closer] ranks two) can be offered if nothing is up to date.
     */
    suspend fun <S, R> firstUpToDate(
        sources: List<S>,
        isBehind: (R) -> Boolean,
        closer: Comparator<R>,
        search: suspend (S) -> R?,
    ): Pick<R> {
        val behind = mutableListOf<R>()
        for (source in sources) {
            val result = search(source) ?: continue
            if (!isBehind(result)) return Pick(result, null)
            behind += result
        }
        return Pick(null, behind.maxWithOrNull(closer))
    }

    /**
     * The chapter number of a trailing **lone extra** in [numbers], or null. A lone extra is a
     * fractional last chapter whose whole chapter exists and that is the only fraction under it:
     * `26, 26.5`. Those are usually omake/side stories a source may not carry, so a source ending
     * at 26 is not treated as behind (see [effectiveLatest]).
     *
     * Split chapters stay strict: `47.1, 47.2, 47.3`, or a fraction without its whole chapter, are
     * parts of the story (common in Japanese web serialisation), and missing one is behind.
     */
    fun loneExtra(numbers: Collection<Double>): Double? {
        val numbered = numbers.filter { it >= 0 }.map(::round2).distinct()
        val last = numbered.maxOrNull() ?: return null
        val whole = floor(last)
        if (last == whole || whole !in numbered) return null
        val fractionsUnderWhole = numbered.count { floor(it) == whole && it != whole }
        return last.takeIf { fractionsUnderWhole == 1 }
    }

    /** The latest chapter a target has to reach: the whole chapter before a [loneExtra]. */
    fun effectiveLatest(latest: Double?, loneExtra: Double?): Double? =
        if (loneExtra != null) floor(loneExtra) else latest

    /** A lone extra the target does not have, to point out on the match; null if nothing is missing. */
    fun missingExtra(loneExtra: Double?, targetLatest: Double?): Double? =
        loneExtra?.takeIf { (targetLatest?.let(::round2) ?: -1.0) < it }

    // Chapter numbers arrive as floats widened to Double (15.100000381469727).
    private fun round2(value: Double) = Math.round(value * 100) / 100.0
}
