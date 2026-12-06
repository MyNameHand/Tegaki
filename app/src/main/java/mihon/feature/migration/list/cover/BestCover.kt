package mihon.feature.migration.list.cover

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
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * Tegaki: the best-cover step of a migration, shared by the migration list and the single
 * "Migrate / Copy" dialog (duplicate entries, history, browse, manual search without a list).
 * [find] gathers and measures the candidates and lets [CoverPicker] choose; [apply] gives the
 * migrated entry the pick.
 */
class BestCover(
    private val getManga: GetManga = Injekt.get(),
    private val sourceManager: SourceManager = Injekt.get(),
    private val getCustomMangaInfo: GetCustomMangaInfo = Injekt.get(),
    private val setCustomMangaInfo: SetCustomMangaInfo = Injekt.get(),
) {
    val finder by lazy { CoverFinder() }

    /**
     * False when [current] has a cover the user chose: a cover file, or a link picked in the cover
     * chooser (see [CoverUrls.Link.chosen]). That cover moves with the entry instead, see [apply].
     * Any other cover link is an earlier pick: it is measured again with the rest and may be replaced
     * (the user has never set links by hand, so links from before the mark existed count as picks).
     */
    fun appliesTo(current: Manga) =
        !current.hasCustomCover() && customLink(current)?.let { CoverUrls.parse(it).chosen } != true

    /** The cover link set on [manga] over its source's, if any. */
    private fun customLink(manga: Manga) = manga.thumbnailUrl?.takeIf { it != manga.ogThumbnailUrl }

    /**
     * Measures [current]'s cover (labelled [currentLabel]), the covers of [target] and [matches]
     * and MangaDex's, and picks one.
     */
    suspend fun find(current: Manga, currentLabel: String, target: Manga, matches: List<Manga>): CoverChoice =
        coroutineScope {
            // The target's details (and cover) may have been fetched just before; read them back
            val others = (listOf(target) + matches).distinctBy { it.id }.map { getManga.await(it.id) ?: it }
            val requests = buildList {
                // "Current cover" is what the entry shows now: an earlier pick if it has one
                val link = customLink(current)
                link?.let { add(Request(it, null, CoverOrigin.CURRENT, currentLabel)) }
                current.ogThumbnailUrl?.let {
                    add(Request(it, current.source, if (link == null) CoverOrigin.CURRENT else CoverOrigin.MATCH, currentLabel))
                }
                others.forEach { m ->
                    m.ogThumbnailUrl?.let {
                        add(Request(it, m.source, CoverOrigin.MATCH, sourceManager.getOrStub(m.source).getNameForMangaInfo()))
                    }
                }
            }
            val names = listOf(current.ogTitle) + AlternativeTitles.fromDescription(current.ogDescription)
            val mangaDex = async {
                finder.mangaDexCover(names)?.let { finder.measure(it, null, CoverOrigin.MANGADEX, MANGADEX) }
            }
            val found = (requests.map { r -> async { finder.measure(r.url, r.sourceId, r.origin, r.label) } } + mangaDex)
                .awaitAll()
                .filterNotNull()
                .distinctBy { it.measure.url }
            val best = CoverPicker.pick(found.map { it.measure })
            CoverChoice(candidates = found, picked = found.firstOrNull { it.measure == best })
        }

    private class Request(val url: String, val sourceId: Long?, val origin: CoverOrigin, val label: String)

    /**
     * After migrating [current] to [target]: gives [target] the [choice]'s pick as its cover link,
     * which backups and sync carry. The link notes the source that fetched the pick, and whether it
     * was chosen by hand (see [CoverUrls.Link]). A cover the user
     * chose for [current] moves with it instead, and so does an earlier pick when nothing was found.
     * Nothing is set when the pick is [target]'s own cover; the cover loader already fetches it at
     * full size.
     */
    fun apply(current: Manga, target: Manga, choice: CoverChoice?) {
        if (current.hasCustomCover()) return
        val picked = choice?.picked?.measure
        val url = if (!appliesTo(current) || picked == null) {
            customLink(current)
        } else {
            picked.takeUnless { m ->
                val own = target.ogThumbnailUrl ?: return@takeUnless false
                m.url == own || m.url in CoverUrls.fullSize(own)
            }?.let { m ->
                // The target's own client needs no note, nor MangaDex (see CoverUrls.needsAppUserAgent)
                val source = m.sourceId?.takeIf { it != target.source }
                CoverUrls.Link(CoverUrls.parse(m.url).address, source, chosen = choice.byUser).toString()
            }
        } ?: return
        val existing = getCustomMangaInfo.get(target.id)
        setCustomMangaInfo.set(
            CustomMangaInfo(
                id = target.id,
                title = existing?.title,
                author = existing?.author,
                artist = existing?.artist,
                thumbnailUrl = url,
                description = existing?.description,
                genre = existing?.genre,
                status = existing?.status,
            ),
        )
    }

    companion object {
        const val MANGADEX = "MangaDex"
    }
}
