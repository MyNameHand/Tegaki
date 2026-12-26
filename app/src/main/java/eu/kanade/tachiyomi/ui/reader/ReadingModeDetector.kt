package eu.kanade.tachiyomi.ui.reader

import android.graphics.BitmapFactory
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import tachiyomi.decoder.ImageDecoder
import java.io.InputStream
import kotlin.time.Duration.Companion.seconds

/**
 * Tegaki: tells long-strip entries apart by the shape of their pages, for sources that don't say
 * whether an entry is a manhwa/webtoon and for entries whose details were never refreshed.
 *
 * Long-strip pages are tall and narrow (usually 3:1 or taller); manga pages are about 1.4:1 and
 * spreads are wider than tall. Strips a source slices into page-shaped pieces look like manga and
 * are not detected, so those entries keep the global default as before.
 */
object ReadingModeDetector {

    /** How many pages around the reading position are measured. */
    const val SAMPLE_SIZE = 4

    /** A page counts as tall when its height is at least this many times its width. */
    private const val TALL_RATIO = 2.0

    /** How long to wait for online pages to load before deciding with what is there. */
    private val LOAD_TIMEOUT = 30.seconds

    /**
     * Whether pages of these sizes (width to height) read as a long strip: at least half of them
     * are tall. A single measured page only decides it when that is all there was to measure, so
     * one odd image (a long credits page, say) can't flip an entry.
     */
    fun isLongStrip(sizes: List<Pair<Int, Int>>, sampled: Int = sizes.size): Boolean {
        val measured = sizes.filter { (width, height) -> width > 0 && height > 0 }
        if (measured.isEmpty() || measured.size < minOf(2, sampled)) return false
        val tall = measured.count { (width, height) -> height >= width * TALL_RATIO }
        return tall > 0 && tall * 2 >= measured.size
    }

    /** Up to [SAMPLE_SIZE] pages starting at [fromIndex], shifted back if the chapter ends first. */
    fun <T> samplePages(pages: List<T>, fromIndex: Int): List<T> {
        if (pages.isEmpty()) return emptyList()
        val start = fromIndex.coerceIn(0, maxOf(pages.size - SAMPLE_SIZE, 0))
        return pages.subList(start, minOf(start + SAMPLE_SIZE, pages.size))
    }

    /** Waits for [pages] to load (up to [LOAD_TIMEOUT]) and reads the size of each one that did. */
    suspend fun measure(pages: List<ReaderPage>): List<Pair<Int, Int>> {
        withTimeoutOrNull(LOAD_TIMEOUT) {
            pages.forEach { page ->
                page.statusFlow.first { it == Page.State.Ready || it is Page.State.Error }
            }
        }
        return pages
            .filter { it.status == Page.State.Ready }
            .mapNotNull { page -> page.stream?.let(::readSize) }
    }

    /** Reads only the image header; falls back to the native decoder for AVIF, JXL and the like. */
    private fun readSize(stream: () -> InputStream): Pair<Int, Int>? {
        return try {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            stream().use { BitmapFactory.decodeStream(it, null, options) }
            if (options.outWidth > 0 && options.outHeight > 0) {
                options.outWidth to options.outHeight
            } else {
                stream().use { input ->
                    ImageDecoder.newInstance(input)?.let { decoder ->
                        (decoder.width to decoder.height).also { decoder.recycle() }
                    }
                }
            }
        } catch (_: Exception) {
            null
        }
    }
}
