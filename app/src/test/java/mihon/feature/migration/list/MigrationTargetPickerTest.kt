package mihon.feature.migration.list

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

class MigrationTargetPickerTest {

    private data class Src(val id: Long)
    private data class Match(val source: Long, val latest: Double)

    private val a = Src(1)
    private val b = Src(2)
    private val c = Src(3)

    private fun behind(currentLatest: Double?, currentCount: Int, targetLatest: Double?, targetCount: Int) =
        MigrationTargetPicker.isBehind(currentLatest, currentCount, targetLatest, targetCount)

    // --- the hard rule: never move an entry to a source with fewer chapters ---

    @Test
    fun `fewer chapters is behind, equal or more is not`() {
        behind(100.0, 100, 99.0, 99) shouldBe true
        behind(100.0, 100, 100.0, 100) shouldBe false
        behind(100.0, 100, 120.0, 120) shouldBe false
        behind(100.5, 101, 100.0, 100) shouldBe true // a half chapter counts
    }

    @Test
    fun `a match with no chapters is always behind`() {
        behind(12.0, 12, null, 0) shouldBe true
        behind(-1.0, 3, null, 0) shouldBe true // was accepted before: "none" compared as chapter 0
    }

    @Test
    fun `unnumbered chapters do not decide the comparison`() {
        behind(50.0, 52, -1.0, 4) shouldBe true // numbered here, only unnumbered there
        behind(-1.0, 3, -1.0, 2) shouldBe true // only unnumbered on both: compare counts
        behind(-1.0, 3, -1.0, 3) shouldBe false
        behind(-1.0, 3, 10.0, 10) shouldBe false
    }

    @Test
    fun `an entry with no chapters can go anywhere`() {
        behind(null, 0, null, 0) shouldBe false
    }

    // --- spreading ---

    private data class Found(val source: Long, val latest: Double?, val count: Int)

    private fun spread(matches: List<Found>, load: Map<Long, Int>) = MigrationTargetPicker.pickSpread(
        matches,
        latest = { it.latest },
        count = { it.count },
        load = { load[it.source] ?: 0 },
    )

    @Test
    fun `spreading picks the least used source among those close to the furthest`() {
        // The example given to the user: MangaDex 124 (300 entries), Kagane 125 (50), Mangago 120 (10).
        val mangaDex = Found(1, 124.0, 124)
        val kagane = Found(2, 125.0, 125)
        val mangago = Found(3, 120.0, 120)
        spread(listOf(mangaDex, kagane, mangago), mapOf(1L to 300, 2L to 50, 3L to 10)) shouldBe kagane
        // If Kagane were the busiest, MangaDex is still within 2 chapters and gets it.
        spread(listOf(mangaDex, kagane, mangago), mapOf(1L to 300, 2L to 900, 3L to 10)) shouldBe mangaDex
    }

    @Test
    fun `exactly the tolerance still counts as close`() {
        val far = Found(1, 100.0, 100)
        val edge = Found(2, 98.0, 98)
        val past = Found(3, 97.5, 98)
        spread(listOf(far, edge, past), mapOf(1L to 9, 2L to 5, 3L to 0)) shouldBe edge
    }

    @Test
    fun `spreading ties keep priority order`() {
        val x = Found(1, 10.0, 10)
        val y = Found(2, 10.0, 10)
        spread(listOf(x, y), emptyMap()) shouldBe x
        spread(listOf(y, x), emptyMap()) shouldBe y
    }

    @Test
    fun `spreading compares counts when nothing is numbered`() {
        val many = Found(1, -1.0, 20)
        val close = Found(2, null, 18)
        val few = Found(3, -1.0, 5)
        spread(listOf(many, close, few), mapOf(1L to 9, 2L to 3, 3L to 0)) shouldBe close
    }

    @Test
    fun `numbered matches win over unnumbered ones when spreading`() {
        val numbered = Found(1, 30.0, 30)
        val unnumbered = Found(2, -1.0, 40)
        spread(listOf(numbered, unnumbered), mapOf(1L to 9, 2L to 0)) shouldBe numbered
    }

    @Test
    fun `spreading with no matches picks nothing`() {
        spread(emptyList(), emptyMap()) shouldBe null
    }

    @Test
    fun `assignments spread a batch evenly`() {
        val load = mutableMapOf<Long, Int>()
        repeat(9) {
            val picked = spread(listOf(Found(1, 10.0, 10), Found(2, 9.0, 9), Found(3, 11.0, 11)), load)!!
            load.merge(picked.source, 1, Int::plus)
        }
        load shouldBe mapOf(1L to 3, 2L to 3, 3L to 3)
    }

    // --- picking ---

    private val byLatest = compareBy<Match> { it.latest }

    @Test
    fun `a match that is behind falls through to the next source`() = runBlocking<Unit> {
        val searched = mutableListOf<Long>()
        MigrationTargetPicker.firstUpToDate(listOf(a, b, c), isBehind = { m: Match -> m.latest < 50.0 }, byLatest) {
            searched += it.id
            Match(it.id, if (it == a) 40.0 else 60.0)
        }.match shouldBe Match(2, 60.0)
        searched shouldBe listOf(1L, 2L) // stops at the first good match: no extra requests
    }

    @Test
    fun `if every match is behind nothing is picked, but the closest is offered`() = runBlocking<Unit> {
        MigrationTargetPicker.firstUpToDate(listOf(a, b, c), isBehind = { _: Match -> true }, byLatest) {
            Match(it.id, it.id * 10.0)
        } shouldBe MigrationTargetPicker.Pick(null, Match(3, 30.0))
    }

    @Test
    fun `sources without the title are skipped`() = runBlocking<Unit> {
        MigrationTargetPicker.firstUpToDate(listOf(a, b), isBehind = { _: Match -> false }, byLatest) {
            if (it == a) null else Match(it.id, 5.0)
        } shouldBe MigrationTargetPicker.Pick(Match(2, 5.0), null)
    }

    // --- lone extras (user's examples: Sakurai-san 26 -> 26.5, Sensei wa Koi 47 -> 47.5) ---

    private fun extra(vararg n: Double) = MigrationTargetPicker.loneExtra(n.toList())

    @Test
    fun `a trailing half chapter after its whole chapter is a lone extra`() {
        extra(24.0, 25.0, 26.0, 26.5) shouldBe 26.5
        extra(46.0, 47.0, 47.5) shouldBe 47.5
    }

    @Test
    fun `split chapters are never extras`() {
        extra(46.0, 47.1, 47.2, 47.3) shouldBe null // no whole 47
        extra(47.0, 47.1, 47.2) shouldBe null // more than one part under 47
        extra(1.1, 1.2, 1.3, 2.1) shouldBe null
    }

    @Test
    fun `whole, unnumbered or empty endings have no extra`() {
        extra(1.0, 2.0, 3.0) shouldBe null
        extra(-1.0, -1.0) shouldBe null
        extra() shouldBe null
    }

    @Test
    fun `float noise from the database does not matter`() {
        extra(15.0, 15.100000381469727) shouldBe 15.1
    }

    @Test
    fun `a source ending at the whole chapter is up to date, and the missing extra is reported`() {
        val mustReach = MigrationTargetPicker.effectiveLatest(26.5, 26.5)
        behind(mustReach, 59, 26.0, 28) shouldBe false
        behind(mustReach, 59, 25.0, 27) shouldBe true // still behind when a whole chapter is missing
        MigrationTargetPicker.missingExtra(26.5, 26.0) shouldBe 26.5
        MigrationTargetPicker.missingExtra(26.5, 26.5) shouldBe null
        MigrationTargetPicker.missingExtra(null, 26.0) shouldBe null
    }

    @Test
    fun `split parts stay strict`() {
        val loneExtra = extra(47.0, 47.1, 47.2, 47.3)
        val mustReach = MigrationTargetPicker.effectiveLatest(47.3, loneExtra)
        behind(mustReach, 50, 47.1, 48) shouldBe true
        behind(mustReach, 50, 47.3, 50) shouldBe false
    }
}
