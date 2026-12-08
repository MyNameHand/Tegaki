package mihon.feature.migration.list.cover

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import eu.kanade.tachiyomi.data.coil.CoverUrls
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.await
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import logcat.LogPriority
import mihon.feature.migration.list.search.AlternativeTitles
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.decoder.ImageDecoder
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.security.MessageDigest

/**
 * Tegaki: downloads and measures cover candidates for the migration list, and looks up MangaDex's
 * cover for an entry. A small preview of each candidate is kept in the cache for the list and the
 * cover chooser; the full image is not kept.
 */
class CoverFinder(
    context: Application = Injekt.get(),
    private val network: NetworkHelper = Injekt.get(),
    private val sourceManager: SourceManager = Injekt.get(),
    private val json: Json = Injekt.get(),
) {
    val previewDir = File(context.cacheDir, "migration_covers")

    /** A measured candidate and its preview, at most [PREVIEW_WIDTH] wide (none when not asked for). */
    data class Found(val measure: CoverMeasure, val preview: File?)

    /**
     * Downloads [url] (its full-size original first, see [CoverUrls]) and measures it. Null when it
     * cannot be downloaded or decoded.
     */
    suspend fun measure(
        url: String,
        sourceId: Long?,
        origin: CoverOrigin,
        label: String,
        withPreview: Boolean = true,
    ): Found? = withIOContext {
        try {
            // A link set by an earlier pick notes the source that fetched it
            val link = CoverUrls.parse(url)
            val fetchSource = link.sourceId ?: sourceId
            val (usedUrl, bytes) = download(link.address, fetchSource) ?: return@withIOContext null
            val decoded = decode(bytes) ?: return@withIOContext null
            try {
                analyse(usedUrl, origin, label, bytes, decoded, withPreview).let {
                    it.copy(measure = it.measure.copy(sourceId = fetchSource))
                }
            } finally {
                decoded.bitmap.recycle()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // OutOfMemoryError included: a cover that does not fit is simply not a candidate
            logcat(LogPriority.WARN, e) { "Cover candidate $url" }
            null
        }
    }

    private suspend fun download(url: String, sourceId: Long?): Pair<String, ByteArray>? {
        for (target in CoverUrls.fullSize(url) + url) {
            val bytes = try {
                newCall(target, sourceId).await().use { response ->
                    if (!response.isSuccessful) return@use null
                    if (response.body.contentType()?.type?.let { it != "image" } == true) return@use null
                    response.body.bytes()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (bytes == null || bytes.isEmpty()) continue
            // Tegaki: an "original" narrower than the reduced copy it stands in for is no original
            if (target != url && CoverUrls.smallerThanReduced(url, bytes.inputStream().use(CoverUrls::widthOf))) continue
            return target to bytes
        }
        return null
    }

    private fun newCall(url: String, sourceId: Long?) = if (CoverUrls.needsAppUserAgent(url)) {
        network.client.newCall(
            Request.Builder().url(url).header("User-Agent", CoverUrls.APP_USER_AGENT).build(),
        )
    } else {
        val source = sourceId?.let { sourceManager.get(it) } as? HttpSource
        val request = Request.Builder().url(url).apply { source?.headers?.let(::headers) }.build()
        (source?.client ?: network.client).newCall(request)
    }

    /** [bitmap] may be sampled down; [width] and [height] are the image's own. */
    private class Decoded(val bitmap: Bitmap, val width: Int, val height: Int)

    /** Decoded at least [CoverQuality.ANALYSIS_WIDTH] wide where the image is, to save memory. */
    private fun decode(bytes: ByteArray): Decoded? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth > 0 && bounds.outHeight > 0) {
            val options = BitmapFactory.Options().apply {
                inSampleSize = sampleSize(bounds.outWidth)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                ?.let { return Decoded(it, bounds.outWidth, bounds.outHeight) }
        }
        // AVIF / JXL / HEIF on devices that cannot decode them natively
        val decoder = ImageDecoder.newInstance(bytes.inputStream(), false, null) ?: return null
        return try {
            if (decoder.width <= 0 || decoder.height <= 0) return null
            decoder.decode(sampleSize = sampleSize(decoder.width))?.let { Decoded(it, decoder.width, decoder.height) }
        } finally {
            decoder.recycle()
        }
    }

    private fun sampleSize(width: Int): Int {
        var sample = 1
        while (width / (sample * 2) >= CoverQuality.ANALYSIS_WIDTH) sample *= 2
        return sample
    }

    private fun analyse(
        url: String,
        origin: CoverOrigin,
        label: String,
        bytes: ByteArray,
        decoded: Decoded,
        withPreview: Boolean,
    ): Found {
        val bitmap = decoded.bitmap

        val argb = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(argb, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        var gray = CoverQuality.gray(argb, bitmap.width, bitmap.height)
        if (gray.width > CoverQuality.ANALYSIS_WIDTH) {
            gray = CoverQuality.resize(
                gray,
                CoverQuality.ANALYSIS_WIDTH,
                (gray.height.toLong() * CoverQuality.ANALYSIS_WIDTH / gray.width).toInt(),
            )
        }
        val detailWidth = (CoverQuality.detailScale(gray) * gray.width).toInt()

        val small = Bitmap.createScaledBitmap(bitmap, COLOUR_WIDTH, maxOf(1, bitmap.height * COLOUR_WIDTH / bitmap.width), true)
        val smallArgb = IntArray(small.width * small.height)
        small.getPixels(smallArgb, 0, small.width, 0, 0, small.width, small.height)
        if (small !== bitmap) small.recycle()

        val measure = CoverMeasure(
            url = url,
            origin = origin,
            label = label,
            width = decoded.width,
            height = decoded.height,
            detailWidth = detailWidth,
            jpegQuality = CoverQuality.jpegQuality(bytes),
            colourfulness = CoverQuality.colourfulness(smallArgb),
            bytes = bytes.size.toLong(),
            hash = CoverQuality.differenceHash(gray),
        )
        return Found(measure, if (withPreview) writePreview(url, bitmap) else null)
    }

    private fun writePreview(url: String, bitmap: Bitmap): File {
        previewDir.mkdirs()
        val file = File(previewDir, md5(url) + ".jpg")
        val preview = if (bitmap.width > PREVIEW_WIDTH) {
            Bitmap.createScaledBitmap(bitmap, PREVIEW_WIDTH, bitmap.height * PREVIEW_WIDTH / bitmap.width, true)
        } else {
            bitmap
        }
        file.outputStream().use { preview.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        if (preview !== bitmap) preview.recycle()
        return file
    }

    private fun md5(text: String) = MessageDigest.getInstance("MD5").digest(text.toByteArray())
        .joinToString("") { "%02x".format(it) }

    /**
     * MangaDex's main cover (normally the latest volume) for the series named [names], or null.
     * A result only counts when it lists one of [names] exactly, as in migration matching.
     */
    suspend fun mangaDexCover(names: List<String>): String? = withIOContext {
        val queries = (listOf(names.first()) + AlternativeTitles.retryQueries(names.first(), names.drop(1), max = 2))
        for (query in queries) {
            val url = "https://api.mangadex.org/manga".toHttpUrl().newBuilder()
                .addQueryParameter("title", query)
                .addQueryParameter("limit", "10")
                .addQueryParameter("includes[]", "cover_art")
                .apply { CONTENT_RATINGS.forEach { addQueryParameter("contentRating[]", it) } }
                .build()
            val body = try {
                network.client.newCall(Request.Builder().url(url).header("User-Agent", CoverUrls.APP_USER_AGENT).build())
                    .await().use { if (it.isSuccessful) it.body.string() else null }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            } ?: continue
            val data = try {
                json.parseToJsonElement(body).jsonObject["data"]?.jsonArray
            } catch (_: Exception) {
                null
            } ?: continue
            val matches = mutableListOf<Pair<String, String>>()
            for (entry in data) {
                val manga = entry as? JsonObject ?: continue
                val attributes = manga["attributes"]?.jsonObject ?: continue
                val titles = attributes["title"]?.jsonObject?.values.orEmpty().map { it.jsonPrimitive.content } +
                    (attributes["altTitles"] as? JsonArray).orEmpty()
                        .flatMap { (it as? JsonObject)?.values.orEmpty() }
                        .map { it.jsonPrimitive.content }
                if (!AlternativeTitles.sharesName(names, titles)) continue
                val id = manga["id"]?.jsonPrimitive?.content ?: continue
                val fileName = (manga["relationships"] as? JsonArray).orEmpty()
                    .mapNotNull { it as? JsonObject }
                    .firstOrNull { it["type"]?.jsonPrimitive?.content == "cover_art" }
                    ?.get("attributes")?.jsonObject?.get("fileName")?.jsonPrimitive?.content
                    ?: continue
                matches += id to "https://uploads.mangadex.org/covers/$id/$fileName"
            }
            // Spin-offs share the series' names (Seirei Gensouki: "Another Perspective" lists the
            // main title); the series itself is the most followed
            if (matches.isNotEmpty()) return@withIOContext mostFollowed(matches)
        }
        null
    }

    private suspend fun mostFollowed(matches: List<Pair<String, String>>): String {
        if (matches.size == 1) return matches.single().second
        val url = "https://api.mangadex.org/statistics/manga".toHttpUrl().newBuilder()
            .apply { matches.forEach { addQueryParameter("manga[]", it.first) } }
            .build()
        val follows = try {
            network.client.newCall(Request.Builder().url(url).header("User-Agent", CoverUrls.APP_USER_AGENT).build())
                .await().use { if (it.isSuccessful) it.body.string() else null }
                ?.let { json.parseToJsonElement(it).jsonObject["statistics"]?.jsonObject }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        // Ties and a failed lookup keep MangaDex's own order
        return matches.maxBy { (id, _) ->
            follows?.get(id)?.jsonObject?.get("follows")?.jsonPrimitive?.content?.toLongOrNull() ?: -1L
        }.second
    }

    /**
     * Comick's main cover for the series named [names], or null. Comick (now a tracker, its CDN
     * kept) lists MangaDex's entries and more; spin-offs and abandoned uploads share names, so the
     * most followed entry listing one of [names] is taken.
     */
    suspend fun comickCover(names: List<String>): String? = withIOContext {
        val queries = (listOf(names.first()) + AlternativeTitles.retryQueries(names.first(), names.drop(1), max = 2))
        for (query in queries) {
            val url = "https://api.comick.dev/v1.0/search".toHttpUrl().newBuilder()
                .addQueryParameter("q", query)
                .addQueryParameter("limit", "15")
                .build()
            val results = try {
                network.client.newCall(Request.Builder().url(url).header("User-Agent", CoverUrls.APP_USER_AGENT).build())
                    .await().use { if (it.isSuccessful) it.body.string() else null }
                    ?.let { json.parseToJsonElement(it) as? JsonArray }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            } ?: continue
            val best = results.mapNotNull { it as? JsonObject }
                .filter { comic ->
                    val titles = listOfNotNull(comic["title"]?.jsonPrimitive?.contentOrNull) +
                        (comic["md_titles"] as? JsonArray).orEmpty()
                            .mapNotNull { (it as? JsonObject)?.get("title")?.jsonPrimitive?.contentOrNull }
                    AlternativeTitles.sharesName(names, titles)
                }
                .mapNotNull { comic ->
                    val key = (comic["md_covers"] as? JsonArray).orEmpty().firstOrNull()
                        ?.let { (it as? JsonObject)?.get("b2key")?.jsonPrimitive?.contentOrNull }
                        ?: return@mapNotNull null
                    val follows = comic["user_follow_count"]?.jsonPrimitive?.longOrNull ?: 0L
                    follows to "https://meo.comick.pictures/$key"
                }
                .maxByOrNull { it.first }
            if (best != null) return@withIOContext best.second
        }
        null
    }

    fun clearPreviews() {
        previewDir.deleteRecursively()
    }

    companion object {
        private const val PREVIEW_WIDTH = 480
        private const val COLOUR_WIDTH = 128
        private val CONTENT_RATINGS = listOf("safe", "suggestive", "erotica", "pornographic")
    }
}
