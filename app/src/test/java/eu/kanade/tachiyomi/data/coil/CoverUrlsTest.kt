package eu.kanade.tachiyomi.data.coil

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class CoverUrlsTest {

    @Test
    fun `Comick small and medium copies point at the original`() {
        // As stored in the library, with the extension's fragment
        CoverUrls.fullSize("https://meo.comick.pictures/mXb8W-s.jpg#1") shouldBe listOf("https://meo.comick.pictures/mXb8W.jpg")
        CoverUrls.fullSize("https://meo.comick.pictures/mXb8W-m.jpg") shouldBe listOf("https://meo.comick.pictures/mXb8W.jpg")
        CoverUrls.fullSize("https://meo.comick.pictures/mXb8W.jpg").shouldBeEmpty()
    }

    @Test
    fun `Atsumaru previews point at the poster, JPEG first then PNG`() {
        CoverUrls.fullSize("https://cdn.atsu.moe/static/posters/0nClLLkA5Qbq5q2Q-large.avif") shouldBe listOf(
            "https://cdn.atsu.moe/static/posters/0nClLLkA5Qbq5q2Q.jpg",
            "https://cdn.atsu.moe/static/posters/0nClLLkA5Qbq5q2Q.png",
        )
        CoverUrls.fullSize("https://cdn.atsu.moe/static/posters/0nClLLkA5Qbq5q2Q-medium.avif").size shouldBe 2
        CoverUrls.fullSize("https://cdn.atsu.moe/static/posters/0nClLLkA5Qbq5q2Q.jpg").shouldBeEmpty()
    }

    @Test
    fun `MangaDex thumbnails point at the original cover`() {
        val cover = "https://uploads.mangadex.org/covers/006f47a1-dc13-469c-b54d-5444a263b516/b5c60b14-1cc4-4a72-bef5-23afaad7a9c0.jpg"
        CoverUrls.fullSize("$cover.512.jpg") shouldBe listOf(cover)
        CoverUrls.fullSize("$cover.256.jpg") shouldBe listOf(cover)
        CoverUrls.fullSize(cover).shouldBeEmpty()
    }

    @Test
    fun `other covers are left alone`() {
        CoverUrls.fullSize("https://example.com/covers/abc-s.jpg").shouldBeEmpty()
        CoverUrls.fullSize("file:///storage/emulated/0/cover.jpg").shouldBeEmpty()
    }

    @Test
    fun `only MangaDex needs the app's own user agent`() {
        CoverUrls.needsAppUserAgent("https://uploads.mangadex.org/covers/x/y.jpg") shouldBe true
        CoverUrls.needsAppUserAgent("https://api.mangadex.org/manga") shouldBe true
        CoverUrls.needsAppUserAgent("https://cdn.atsu.moe/static/posters/a.jpg") shouldBe false
        CoverUrls.needsAppUserAgent("https://notmangadex.org/a.jpg") shouldBe false
    }

    @Test
    fun `a cover link keeps its source and chosen mark in the fragment`() {
        val link = CoverUrls.Link("https://cdn.atsu.moe/static/posters/YsrFZggyejYbdEKZ.jpg", 123L, chosen = true)
        link.toString() shouldBe "https://cdn.atsu.moe/static/posters/YsrFZggyejYbdEKZ.jpg#tegaki:src=123,chosen"
        CoverUrls.parse(link.toString()) shouldBe link
        CoverUrls.Link("https://x/a.jpg").toString() shouldBe "https://x/a.jpg"
        CoverUrls.parse("https://x/a.jpg#tegaki:src=-5") shouldBe CoverUrls.Link("https://x/a.jpg", -5L)
    }

    @Test
    fun `links without notes are read as they are`() {
        CoverUrls.parse("https://x/a.jpg") shouldBe CoverUrls.Link("https://x/a.jpg")
        CoverUrls.parse("https://x/a.jpg#page") shouldBe CoverUrls.Link("https://x/a.jpg#page")
        CoverUrls.parse("https://x/a.jpg#tegaki-chosen") shouldBe CoverUrls.Link("https://x/a.jpg", chosen = true)
    }

    @Test
    fun `an original narrower than the reduced copy is not used`() {
        val large = "https://cdn.atsu.moe/static/posters/0nClLLkA5Qbq5q2Q-large.avif"
        // The 160×209 poster behind a 400×600 -large
        CoverUrls.smallerThanReduced(large, 160) shouldBe true
        CoverUrls.smallerThanReduced(large, 400) shouldBe false
        CoverUrls.smallerThanReduced(large, 2000) shouldBe false
        // Size unknown: use the original as before
        CoverUrls.smallerThanReduced(large, -1) shouldBe false
        CoverUrls.smallerThanReduced("https://cdn.atsu.moe/static/posters/0nClLLkA5Qbq5q2Q-medium.avif", 160) shouldBe false

        val cover = "https://uploads.mangadex.org/covers/006f47a1-dc13-469c-b54d-5444a263b516/b5c60b14-1cc4-4a72-bef5-23afaad7a9c0.jpg"
        CoverUrls.smallerThanReduced("$cover.512.jpg", 300) shouldBe true
        CoverUrls.smallerThanReduced("$cover.256.jpg", 300) shouldBe false

        CoverUrls.smallerThanReduced("https://meo.comick.pictures/mXb8W-s.jpg#1", 450) shouldBe true
        CoverUrls.smallerThanReduced("https://meo.comick.pictures/mXb8W-m.jpg", 450) shouldBe false
        CoverUrls.smallerThanReduced("https://example.org/cover.jpg", 10) shouldBe false
    }
}
