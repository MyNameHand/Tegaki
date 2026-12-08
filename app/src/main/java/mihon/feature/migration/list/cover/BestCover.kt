package mihon.feature.migration.list.cover

import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.manga.model.hasCustomCover
import eu.kanade.tachiyomi.data.coil.CoverUrls
import eu.kanade.tachiyomi.source.getNameForMangaInfo
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import mihon.feature.migration.list.search.AlternativeTitles
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.SetCustomMangaInfo
import tachiyomi.domain.manga.model.CustomMangaInfo
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.time.Instant

/**
 * Tegaki: the best cover for an entry, from MangaDex and Comick only. Their images load with a
 * plain request from anywhere and outlive any reading source, unlike source covers (hotlink rules,
 * Cloudflare, dead domains). Used while migrating (list and dialog) and by "Find best cover" on one
 * entry or a library selection.
 *
 * [find] measures the candidates and picks with [CoverPicker.pickOver]: the cover the entry would
 * show anyway stays unless MangaDex or Comick has one about as sharp. [apply] (migration) and [set]
 * (in place) store the pick as the entry's cover link.
 */
class BestCover(
    private val getManga: GetManga = Injekt.get(),
    private val sourceManager: SourceManager = Injekt.get(),
    private val getCustomMangaInfo: GetCustomMangaInfo = Injekt.get(),
    private val setCustomMangaInfo: SetCustomMangaInfo = Injekt.get(),
    private val updateManga: UpdateManga = Injekt.get(),
) {
    val finder by lazy { CoverFinder() }

    /**
     * False when [current] has a cover the user chose: a cover file, or a link picked in the cover
     * chooser (see [CoverUrls.Link.chosen]). That cover stays with the entry, see [apply].
     * Any other cover link is an earlier pick: it is measured again with the rest and may be replaced
     * (the user has never set links by hand, so links from before the mark existed count as picks).
     */
    fun appliesTo(current: Manga) =
        !current.hasCustomCover() && customLink(current)?.let { CoverUrls.parse(it).chosen } != true

    /** The cover link set on [manga] over its source's, if any. */
    private fun customLink(manga: Manga) = manga.thumbnailUrl?.takeIf { it != manga.ogThumbnailUrl }

    /**
     * Measures MangaDex's and Comick's covers for [current] and the covers already in play: the one
     * [current] shows (labelled [currentLabel]) and, when migrating, [target]'s own. The pick is
     * MangaDex or Comick when about as sharp as the cover the entry would otherwise show — [target]'s
     * own when migrating, else [current]'s — and that cover otherwise.
     */
    suspend fun find(
        current: Manga,
        currentLabel: String,
        target: Manga? = null,
        /** False for the library-wide job, which shows no candidates. */
        withPreviews: Boolean = true,
    ): CoverChoice = coroutineScope {
        // The target's details (and cover) may have been fetched just before; read them back
        val targetNow = target?.let { getManga.await(it.id) ?: it }
        val names = listOf(current.ogTitle) + AlternativeTitles.fromDescription(current.ogDescription)
        val requests = buildList {
            current.thumbnailUrl?.let { add(Request(it, current.source, CoverOrigin.CURRENT, currentLabel)) }
            targetNow?.ogThumbnailUrl?.let {
                add(Request(it, targetNow.source, CoverOrigin.MATCH, sourceManager.getOrStub(targetNow.source).getNameForMangaInfo()))
            }
        }
        val online = listOf(
            async { finder.mangaDexCover(names)?.let { finder.measure(it, null, CoverOrigin.MANGADEX, MANGADEX, withPreviews) } },
            async { finder.comickCover(names)?.let { finder.measure(it, null, CoverOrigin.COMICK, COMICK, withPreviews) } },
        )
        val inPlay = requests.map { r -> async { finder.measure(r.url, r.sourceId, r.origin, r.label, withPreviews) } }
        val found = (inPlay + online).awaitAll().filterNotNull().distinctBy { it.measure.url }

        val inPlaceOrigin = if (targetNow != null) CoverOrigin.MATCH else CoverOrigin.CURRENT
        val inPlace = found.firstOrNull { it.measure.origin == inPlaceOrigin }
        // Tegaki: when migrating, the cover from the source being left stands in for the new
        // source's own when clearly sharper
        val baseline = if (targetNow != null) {
            CoverPicker.sharperOf(inPlace?.measure, found.firstOrNull { it.measure.origin == CoverOrigin.CURRENT }?.measure)
        } else {
            inPlace?.measure
        }
        val pick = CoverPicker.pickOver(
            found = found.map { it.measure }.filter { it.origin == CoverOrigin.MANGADEX || it.origin == CoverOrigin.COMICK },
            inPlace = baseline,
        )
        CoverChoice(candidates = found, picked = found.firstOrNull { it.measure == pick })
    }

    private class Request(val url: String, val sourceId: Long?, val origin: CoverOrigin, val label: String)

    /**
     * After migrating [current] to [target]: gives [target] the [choice]'s pick as its cover link,
     * which backups and sync carry. A cover the user chose for [current] moves with it instead.
     * Nothing is set when the pick is [target]'s own cover or nothing was found.
     */
    fun apply(current: Manga, target: Manga, choice: CoverChoice?) {
        if (current.hasCustomCover()) return
        if (!appliesTo(current)) {
            customLink(current)?.let { setLink(target.id, it) }
            return
        }
        val picked = choice?.picked?.measure ?: return
        if (isOwnCover(picked.url, target)) return
        setLink(target.id, linkFor(picked, target, choice.byUser))
    }

    /**
     * "Find best cover": gives [manga] the [choice]'s pick as its cover link. Returns whether its
     * cover changed. A pick made by hand is marked so later picks keep it, even the cover it had.
     */
    suspend fun set(manga: Manga, choice: CoverChoice): Boolean {
        val picked = choice.picked?.measure ?: return false
        val link = if (isOwnCover(picked.url, manga) && !choice.byUser) null else linkFor(picked, manga, choice.byUser)
        if (link == customLink(manga)) return false
        setLink(manga.id, link)
        // The cover link is not in the database: touch the cover's date so the library and cover
        // keys notice the change
        updateManga.await(MangaUpdate(id = manga.id, coverLastModified = Instant.now().toEpochMilli()))
        return true
    }

    private fun isOwnCover(url: String, manga: Manga): Boolean {
        val own = manga.ogThumbnailUrl ?: return false
        val address = CoverUrls.parse(url).address
        return address == own || address in CoverUrls.fullSize(own)
    }

    /** The link notes the source that fetched the cover when another site's (see [CoverUrls.Link]). */
    private fun linkFor(picked: CoverMeasure, manga: Manga, chosen: Boolean) = CoverUrls.Link(
        address = CoverUrls.parse(picked.url).address,
        sourceId = picked.sourceId?.takeIf { it != manga.source },
        chosen = chosen,
    ).toString()

    private fun setLink(mangaId: Long, link: String?) {
        val existing = getCustomMangaInfo.get(mangaId)
        setCustomMangaInfo.set(
            CustomMangaInfo(
                id = mangaId,
                title = existing?.title,
                author = existing?.author,
                artist = existing?.artist,
                thumbnailUrl = link,
                description = existing?.description,
                genre = existing?.genre,
                status = existing?.status,
            ),
        )
    }

    companion object {
        const val MANGADEX = "MangaDex"
        const val COMICK = "Comick"
    }
}
