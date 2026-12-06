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

    /**
     * A cover link set while migrating, read back: [address] is what is requested; [sourceId] the
     * source whose client and headers fetched it when it was measured (another site's hotlink rules
     * can refuse the entry's own source, e.g. Atsumaru's CDN refuses cross-site image requests);
     * [chosen] marks a pick made by hand in the cover chooser.
     */
    data class Link(val address: String, val sourceId: Long? = null, val chosen: Boolean = false) {
        /** Stored form: the notes ride in the URL fragment, which is never sent to the server. */
        override fun toString(): String {
            val notes = listOfNotNull(sourceId?.let { "src=$it" }, "chosen".takeIf { chosen })
            return if (notes.isEmpty()) address else "$address#$TAG:${notes.joinToString(",")}"
        }
    }

    private const val TAG = "tegaki"

    fun parse(url: String): Link {
        val fragment = url.substringAfter('#', "")
        val address = url.substringBefore('#')
        return when {
            fragment == "$TAG-chosen" -> Link(address, chosen = true) // r10838
            fragment.startsWith("$TAG:") -> {
                val notes = fragment.removePrefix("$TAG:").split(',')
                Link(
                    address = address,
                    sourceId = notes.firstOrNull { it.startsWith("src=") }?.removePrefix("src=")?.toLongOrNull(),
                    chosen = "chosen" in notes,
                )
            }
            else -> Link(url)
        }
    }

    fun needsAppUserAgent(url: String): Boolean {
        val host = url.substringAfter("://").substringBefore('/').substringBefore(':').lowercase()
        return host == "mangadex.org" || host.endsWith(".mangadex.org") || host.endsWith(".mangadex.network")
    }
}
