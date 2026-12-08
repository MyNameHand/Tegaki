package mihon.feature.migration.list.cover

/** Where a cover candidate came from. */
enum class CoverOrigin {
    /** The entry being migrated (its cover at full size where the source has one). */
    CURRENT,

    /** A match on another source. */
    MATCH,

    /** MangaDex's main cover, usually the latest volume, looked up whether or not MangaDex is a target. */
    MANGADEX,

    /** Comick's main cover. */
    COMICK,
}

/** One measured cover. Widths are capped at [CoverQuality.ANALYSIS_WIDTH]. */
data class CoverMeasure(
    val url: String,
    val origin: CoverOrigin,
    /** Shown in the chooser: the source's name, or "MangaDex". */
    val label: String,
    val width: Int,
    val height: Int,
    /** Width of real detail, after discounting enlargement. */
    val detailWidth: Int,
    /** Null for formats other than JPEG. */
    val jpegQuality: Int?,
    val colourfulness: Double,
    val bytes: Long,
    val hash: BooleanArray,
    /** The source whose client fetched it; null for MangaDex and links without one. */
    val sourceId: Long? = null,
) {
    val flags: Set<CoverFlag> = buildSet {
        if (colourfulness < BLACK_AND_WHITE) add(CoverFlag.BLACK_AND_WHITE)
        if (height.toDouble() / width !in COVER_RATIO) add(CoverFlag.NOT_COVER_SHAPED)
        if (detailWidth < ENLARGED * minOf(width, CoverQuality.ANALYSIS_WIDTH)) add(CoverFlag.ENLARGED)
        if (jpegQuality != null && jpegQuality < COMPRESSED) add(CoverFlag.COMPRESSED)
    }

    /** Fails a check that rules it out as a cover at all (a page, a banner), not just a weak copy. */
    val notACover get() = CoverFlag.BLACK_AND_WHITE in flags || CoverFlag.NOT_COVER_SHAPED in flags

    override fun equals(other: Any?) = other is CoverMeasure && other.url == url
    override fun hashCode() = url.hashCode()

    companion object {
        const val BLACK_AND_WHITE = 12.0
        val COVER_RATIO = 1.2..1.8
        const val ENLARGED = 0.8
        const val COMPRESSED = 75
    }
}

enum class CoverFlag { BLACK_AND_WHITE, NOT_COVER_SHAPED, ENLARGED, COMPRESSED }

/**
 * Tegaki: chooses the best cover among those found for an entry while migrating.
 *
 * 1. Covers that are not covers (greyscale pages, banners) are dropped, unless nothing else is left.
 * 2. MangaDex's main cover wins when it has at least [MANGADEX_DETAIL] of the detail of the best
 *    other one; the user prefers it, as it is usually the latest volume's cover.
 * 3. Otherwise the picture most sources agree on wins (an ad or a page appears on one source only),
 *    and among copies of it the one with the most real detail, then the least compression. Only
 *    covers with at least [AGREEMENT_DETAIL] of the sharpest one's detail take part: agreement
 *    settles which picture is the real cover, it must not pick a small copy over a sharp original
 *    of other art (Seirei Gensouki: two 361 px copies of the old art against a 3024 px poster).
 */
object CoverPicker {

    const val MANGADEX_DETAIL = 0.75
    const val AGREEMENT_DETAIL = 0.5

    /** A cover found online replaces the one in place only with at least this share of its detail. */
    const val REPLACE_DETAIL = 0.75

    /**
     * Tegaki: covers come from MangaDex and Comick only, whose images load anywhere and outlive any
     * reading source. Picks among [found] (dropping non-covers); the pick replaces [inPlace], the
     * cover the entry would otherwise show, only when about as sharp. Returns [inPlace] to keep it,
     * or null when there is nothing to show at all.
     */
    fun pickOver(found: List<CoverMeasure>, inPlace: CoverMeasure?): CoverMeasure? {
        val best = found.filterNot { it.notACover }.takeIf { it.isNotEmpty() }?.let(::pick) ?: return inPlace
        if (inPlace == null || inPlace.notACover) return best
        return if (effectiveDetail(best) >= REPLACE_DETAIL * effectiveDetail(inPlace)) best else inPlace
    }

    /**
     * Tegaki: what a migrated entry shows if MangaDex and Comick have nothing better: [own], the new
     * source's cover, unless [old] (the cover it had on the source it leaves) is clearly sharper,
     * i.e. [own] has under [REPLACE_DETAIL] of its detail. Ties go to [own], which lives as long as the
     * entry does; a link to [old] falls back to [own] when it stops loading (MangaCoverFetcher).
     */
    fun sharperOf(own: CoverMeasure?, old: CoverMeasure?): CoverMeasure? {
        if (old == null || old.notACover) return own
        if (own == null || own.notACover) return old
        return if (effectiveDetail(own) < REPLACE_DETAIL * effectiveDetail(old)) old else own
    }

    fun pick(candidates: List<CoverMeasure>): CoverMeasure? {
        if (candidates.isEmpty()) return null
        val usable = candidates.filterNot { it.notACover }.ifEmpty { candidates }
        val mangaDex = usable.firstOrNull { it.origin == CoverOrigin.MANGADEX }
        val bestOther = usable.filter { it !== mangaDex }.maxWithOrNull(byDetail)
        if (mangaDex != null && (bestOther == null || mangaDex.detailWidth >= MANGADEX_DETAIL * bestOther.detailWidth)) {
            return mangaDex
        }
        val sharpest = usable.maxOf(::effectiveDetail)
        val contenders = usable.filter { effectiveDetail(it) >= AGREEMENT_DETAIL * sharpest }
        val agreement = contenders.associateWith { c ->
            candidates.count { o ->
                o !== c && CoverQuality.hashDistance(c.hash, o.hash) <= CoverQuality.SAME_PICTURE
            }
        }
        val most = agreement.values.max()
        return contenders.filter { agreement[it] == most }.maxWith(byDetail)
    }

    /** Real detail, with heavy compression costing 15 %. */
    private fun effectiveDetail(m: CoverMeasure) = m.detailWidth * if (CoverFlag.COMPRESSED in m.flags) 0.85 else 1.0

    /** [effectiveDetail], then quality, then file size. */
    val byDetail: Comparator<CoverMeasure> = compareBy<CoverMeasure>(
        ::effectiveDetail,
        { it.jpegQuality ?: 90 },
        { it.bytes },
    )
}
