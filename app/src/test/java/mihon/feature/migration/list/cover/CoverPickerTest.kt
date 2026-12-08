package mihon.feature.migration.list.cover

import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import kotlin.random.Random

/** Numbers measured on the real covers of the user's library (cover test, 2026-12-05). */
class CoverPickerTest {

    private val volume1 = BooleanArray(256) { it % 3 == 0 }
    private val latestVolume = BooleanArray(256) { it % 2 == 0 }
    private fun otherPicture(seed: Int) = Random(seed).let { r -> BooleanArray(256) { r.nextBoolean() } }

    private fun cover(
        label: String,
        origin: CoverOrigin = CoverOrigin.MATCH,
        width: Int = 1200,
        height: Int = 1707,
        detail: Int = width.coerceAtMost(1200),
        quality: Int? = 90,
        colour: Double = 50.0,
        hash: BooleanArray = volume1,
    ) = CoverMeasure("https://$label", origin, label, width, height, detail, quality, colour, 400_000, hash)

    @Test
    fun `MangaDex wins when it is about as sharp as the rest`() {
        // Ore ni wa Kono Kuragari: three 1350 px covers, MangaDex's a later volume
        val pick = CoverPicker.pick(
            listOf(
                cover("comick", CoverOrigin.CURRENT),
                cover("atsumaru", quality = 80),
                cover("mangadex", CoverOrigin.MANGADEX, quality = 80, hash = latestVolume),
            ),
        )
        pick?.label shouldBe "mangadex"
    }

    @Test
    fun `a square MangaDex image is not a cover`() {
        // Seirei Gensouki: MangaDex's main "cover" is 980x980
        val pick = CoverPicker.pick(
            listOf(
                cover("comick", CoverOrigin.CURRENT, width = 361, height = 600, quality = 85, hash = otherPicture(1)),
                cover("atsumaru", width = 3024, height = 4299, quality = 86, colour = 79.9),
                cover("mangadex", CoverOrigin.MANGADEX, width = 980, height = 980, quality = null, hash = otherPicture(2)),
            ),
        )
        pick?.label shouldBe "atsumaru"
        cover("mangadex", width = 980, height = 980).flags shouldContainExactlyInAnyOrder setOf(CoverFlag.NOT_COVER_SHAPED)
    }

    @Test
    fun `an enlarged MangaDex cover loses to a sharper copy`() {
        // Saotome Shimai: MangaDex 844 px holding about 506 px of detail, Atsumaru 840 px of detail
        val pick = CoverPicker.pick(
            listOf(
                cover("atsumaru", width = 1500, height = 2141, detail = 840, quality = 95),
                cover("mangadex", CoverOrigin.MANGADEX, width = 844, height = 1200, detail = 506, quality = 75),
            ),
        )
        pick?.label shouldBe "atsumaru"
    }

    @Test
    fun `a black and white page and an ad lose to the cover the other sources agree on`() {
        val pick = CoverPicker.pick(
            listOf(
                // Sakurai-san on Mangago: a page from inside the manga
                cover("mangago page", width = 1400, height = 2000, colour = 4.0, hash = otherPicture(3)),
                // Sekai Saikyou on another source: a light novel ad, colourful and cover-shaped, sharpest of all
                cover("ad", width = 1200, height = 1700, quality = 95, hash = otherPicture(4)),
                cover("comick", CoverOrigin.CURRENT, width = 900, height = 1280),
                cover("atsumaru", width = 1000, height = 1422),
            ),
        )
        pick?.label shouldBe "atsumaru"
    }

    @Test
    fun `agreement does not pick a small copy over a sharp original of other art`() {
        // Seirei Gensouki on r10835: Comick's old art at 361 px, also on another source, lost the
        // 3024 px Atsumaru poster to agreement
        val pick = CoverPicker.pick(
            listOf(
                cover("comick", CoverOrigin.CURRENT, width = 361, height = 600, quality = 85),
                cover("other source", width = 300, height = 498, quality = 80),
                cover("atsumaru", width = 3024, height = 4299, quality = 86, hash = latestVolume),
                cover("mangadex", CoverOrigin.MANGADEX, width = 980, height = 980, hash = otherPicture(5)),
            ),
        )
        pick?.label shouldBe "atsumaru"
    }

    @Test
    fun `among copies of one picture the least compressed wins at equal detail`() {
        val pick = CoverPicker.pick(
            listOf(
                cover("q54", width = 1200, quality = 54),
                cover("q93", width = 1200, quality = 93),
                cover("q80", width = 1200, quality = 80),
            ),
        )
        pick?.label shouldBe "q93"
    }

    @Test
    fun `heavy compression costs detail`() {
        // 1200 px at q54 counts as 1020; a clean 1100 px copy is better
        CoverPicker.pick(listOf(cover("big", width = 1200, quality = 54), cover("clean", width = 1100, height = 1565)))
            ?.label shouldBe "clean"
    }

    @Test
    fun `when nothing passes, the best of what there is is still picked`() {
        CoverPicker.pick(listOf(cover("page", colour = 3.0), cover("banner", width = 1200, height = 600)))?.label shouldBe "page"
        CoverPicker.pick(emptyList()) shouldBe null
    }

    @Test
    fun `MangaDex or Comick replaces the cover in place when about as sharp`() {
        val inPlace = cover("weeb central", width = 400, height = 600, hash = otherPicture(6))
        val pick = CoverPicker.pickOver(
            listOf(
                cover("mangadex", CoverOrigin.MANGADEX, width = 1899, height = 2700, hash = latestVolume),
                cover("comick", CoverOrigin.COMICK, width = 1899, height = 2700, hash = latestVolume),
            ),
            inPlace,
        )
        pick?.label shouldBe "mangadex"
    }

    @Test
    fun `a much smaller online cover does not replace a sharp one`() {
        // Someone Stop Her!: MangaDex 270x400 against a 460 px source cover
        val inPlace = cover("source", width = 460, height = 651)
        val pick = CoverPicker.pickOver(
            listOf(cover("mangadex", CoverOrigin.MANGADEX, width = 270, height = 400)),
            inPlace,
        )
        pick?.label shouldBe "source"
    }

    @Test
    fun `with nothing online the cover in place stays, and non-covers never win`() {
        val inPlace = cover("source", width = 800, height = 1200)
        CoverPicker.pickOver(emptyList(), inPlace)?.label shouldBe "source"
        CoverPicker.pickOver(
            listOf(cover("mangadex", CoverOrigin.MANGADEX, width = 980, height = 980)),
            inPlace,
        )?.label shouldBe "source"
        CoverPicker.pickOver(emptyList(), null) shouldBe null
    }

    @Test
    fun `the old source's cover stands in for the new one's only when clearly sharper`() {
        // Comix 400×600 against Atsumaru's 160 px poster stretched to 400×600
        val old = cover("comix", CoverOrigin.CURRENT, width = 400, height = 600, detail = 400, quality = 85)
        val stretched = cover("atsumaru", width = 400, height = 600, detail = 168, quality = null)
        CoverPicker.sharperOf(stretched, old) shouldBe old

        // About as sharp: the new source's own stays, as it lives as long as the entry
        val close = cover("atsumaru", width = 400, height = 600, detail = 380, quality = null)
        CoverPicker.sharperOf(close, old) shouldBe close

        // Missing or not a cover on either side
        CoverPicker.sharperOf(null, old) shouldBe old
        CoverPicker.sharperOf(stretched, null) shouldBe stretched
        CoverPicker.sharperOf(stretched, cover("banner", CoverOrigin.CURRENT, width = 1200, height = 400)) shouldBe stretched
    }

    @Test
    fun `MangaDex and Comick are measured against the sharper stand-in`() {
        val old = cover("comix", CoverOrigin.CURRENT, width = 400, height = 600, detail = 400, quality = 85)
        val stretched = cover("atsumaru", width = 400, height = 600, detail = 168, quality = null)
        val baseline = CoverPicker.sharperOf(stretched, old)
        // A 250 px MangaDex cover would have beaten Atsumaru's, but not the Comix one
        val mangaDex = cover("mangadex", CoverOrigin.MANGADEX, width = 250, height = 375, detail = 250)
        CoverPicker.pickOver(listOf(mangaDex), baseline) shouldBe old
    }
}
