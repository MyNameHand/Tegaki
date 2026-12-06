package eu.kanade.tachiyomi.data.coil

import eu.kanade.tachiyomi.BuildConfig

/**
 * Tegaki: covers at full size. Several sources hand out a reduced copy of the cover although the
 * original sits next to it on the same server:
 * - Comick stores `-s.jpg` (500 px, JPEG quality 54) and `-m.jpg` copies of `<id>.jpg`;
 * - the Atsumaru extension loads `-large.avif` (400×600) while the poster itself is a JPEG or PNG
 *   of up to 3000 px;
 * - MangaDex serves `.256.jpg` / `.512.jpg` thumbnails of every cover.
 *
 * [fullSize] lists the original's possible addresses, to try before the stored one; a miss falls
 * back to the stored address, so a wrong guess costs one request and nothing else.
 */
object CoverUrls {

    private val COMICK = Regex("""^(https?://[^/]*comick\.pictures/[^/?#]+?)-[sm](\.[A-Za-z]+)(?:[?#].*)?$""")
    private val ATSUMARU = Regex("""^(https?://cdn\.atsu\.[a-z]+/static/posters/[^/?#]+?)-(?:small|medium|large)\.[A-Za-z]+(?:[?#].*)?$""")
    private val MANGADEX = Regex("""^(https?://uploads\.mangadex\.org/covers/[^/]+/[^/?#]+?\.(?:jpe?g|png|webp|gif))\.(?:256|512)\.jpg(?:[?#].*)?$""")

    fun fullSize(url: String): List<String> {
        COMICK.matchEntire(url)?.let { return listOf(it.groupValues[1] + it.groupValues[2]) }
        ATSUMARU.matchEntire(url)?.let { m -> return listOf("${m.groupValues[1]}.jpg", "${m.groupValues[1]}.png") }
        MANGADEX.matchEntire(url)?.let { return listOf(it.groupValues[1]) }
        return emptyList()
    }

    /**
     * MangaDex sends requests with a browser User-Agent to a bot challenge, so its images are
     * requested with the app's own name instead of a source's browser headers.
     */
    val APP_USER_AGENT = "Tegaki/${BuildConfig.VERSION_NAME}"

    fun needsAppUserAgent(url: String): Boolean {
        val host = url.substringAfter("://").substringBefore('/').substringBefore(':').lowercase()
        return host == "mangadex.org" || host.endsWith(".mangadex.org") || host.endsWith(".mangadex.network")
    }
}
