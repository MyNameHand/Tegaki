package mihon.feature.migration.list.search

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

class AlternativeTitlesTest {

    // Formats as they appear in a real library backup.

    @Test
    fun `Comick bulleted block`() {
        AlternativeTitles.fromDescription(
            "A battle between lessers and the strongest!\n\nAlternative Titles:\n• Inferior Psychic Underworld Returnee\n" +
                "• 魔界帰りの劣等能力者\n• Makai Kaeri no Rettou Nouryokusha",
        ) shouldBe listOf("Inferior Psychic Underworld Returnee", "魔界帰りの劣等能力者", "Makai Kaeri no Rettou Nouryokusha")
    }

    @Test
    fun `Comix plain block stops at the blank line before the metadata`() {
        AlternativeTitles.fromDescription(
            "is the mission given to Chul Ho Kang!\n\nAlternative Names:\n이차원 용병\nOther World Warrior\n" +
                "Two-Dimensional Mercenary\n\nYear: 2017\nLanguage: KO\nContent rating: Safe",
        ) shouldBe listOf("이차원 용병", "Other World Warrior", "Two-Dimensional Mercenary")
    }

    @Test
    fun `Bato block is read the same way`() {
        AlternativeTitles.fromDescription("tags\n\nAlternative Names:\n• First Title\n• 第二") shouldBe
            listOf("First Title", "第二")
    }

    @Test
    fun `no block, blank or missing description gives nothing`() {
        AlternativeTitles.fromDescription("Just a synopsis.") shouldBe emptyList()
        AlternativeTitles.fromDescription("") shouldBe emptyList()
        AlternativeTitles.fromDescription(null) shouldBe emptyList()
    }

    @Test
    fun `header must be its own line, not a phrase in the synopsis`() {
        AlternativeTitles.fromDescription("He has alternative titles: many.\nNot a list") shouldBe emptyList()
    }

    @Test
    fun `duplicates and single characters are dropped, and the list is capped`() {
        val many = (1..80).joinToString("\n") { "Title $it" }
        AlternativeTitles.fromDescription("Alternative Titles:\n• A\n• Same\n• Same\n$many").let {
            it.first() shouldBe "Same"
            it.size shouldBe 50
        }
    }

    // Matching, through the real search engine.

    private class Engine : BaseSmartSearchEngine<String>() {
        override fun getTitle(result: String) = result
        suspend fun regular(results: List<String>, title: String, alternatives: List<String> = emptyList()) =
            regularSearch({ results }, title, alternatives)
        suspend fun deep(results: List<String>, title: String, alternatives: List<String> = emptyList()) =
            deepSearch({ results }, title, alternatives)
    }

    private val romaji = "Naze Boku no Sekai o Daremo Oboeteinai no ka?"
    private val english = "Why Does Nobody Remember Me in This World?"
    private val results = listOf(english, "Why Does Everyone Hate Me?")

    @Test
    fun `a source listing the English title was missed when the entry is stored under romaji`() = runBlocking<Unit> {
        Engine().regular(results, romaji) shouldBe null
    }

    @Test
    fun `with the alternative titles it is found`() = runBlocking<Unit> {
        Engine().regular(results, romaji, listOf("なぜ僕の世界を誰も覚えていないのか？", english)) shouldBe english
        Engine().deep(results, romaji, listOf(english)) shouldBe english
    }

    @Test
    fun `alternative titles do not make an unrelated result acceptable`() = runBlocking<Unit> {
        Engine().regular(listOf("Solo Leveling", "Omniscient Reader"), romaji, listOf(english)) shouldBe null
    }

    // --- Markdown descriptions (keiyoushi MarkdownDescription, e.g. Atsumaru) ---

    @Test
    fun `Markdown block with escaped characters`() {
        AlternativeTitles.fromDescription(
            "**Year:** 2010\n\n**Alternative Names:**\n- Maidens' Empire\n- \\*Two\\* \\_Three\\_\n- 乙女帝国\n\n**Links:**\n- [AniList](x)",
        ) shouldBe listOf("Maidens' Empire", "*Two* _Three_", "乙女帝国")
    }

    // --- names ---

    @Test
    fun `shared names ignore case, width and punctuation`() {
        AlternativeTitles.sharesName(listOf("Sensei Can't Teach Me Love"), listOf("SENSEI CANT teach me love")) shouldBe true
        AlternativeTitles.sharesName(listOf("Sensei Can't Teach Me Love"), listOf("Sensei Can't Teach Me")) shouldBe false
        AlternativeTitles.sharesName(listOf("乙女のはらわた星の色"), listOf("乙女のはらわた 星の色")) shouldBe true
        AlternativeTitles.sharesName(listOf("ＯＮＥ ＰＩＥＣＥ"), listOf("One Piece")) shouldBe true
    }

    @Test
    fun `names too short to identify a series do not count`() {
        AlternativeTitles.sharesName(listOf("Oni", "Full Title Here"), listOf("ONI")) shouldBe false
    }

    @Test
    fun `retry queries skip the main title and prefer Latin script`() {
        AlternativeTitles.retryQueries(
            "Sensei wa Koi o Oshierarenai",
            listOf("先生は恋を教えられない", "SENSEI WA KOI O OSHIERARENAI", "Sensei Can't Teach Me Love", "這個老師不教戀愛", "The teacher can not tell me love"),
        ) shouldBe listOf("Sensei Can't Teach Me Love", "The teacher can not tell me love", "先生は恋を教えられない")
    }

    // --- migration search: the user's 2026-12-05 test run against Atsumaru ---

    private class Migration(private val results: (String) -> List<String>, private val names: Map<String, List<String>>) :
        BaseSmartSearchEngine<String>() {
        val lookups = mutableListOf<String>()
        override fun getTitle(result: String) = result
        suspend fun search(title: String, alternatives: List<String>, deep: Boolean = false) =
            verifiedSearch({ results(it) }, {
                lookups += it
                names[it] ?: error("details failed")
            }, title, alternatives, deep)
    }

    @Test
    fun `a lone unrelated result is no longer accepted (Sacred Chevalier)`() = runBlocking<Unit> {
        val lone = listOf("Lift My Curse, Sir Knight")
        // Before: the single result was taken whatever its title.
        Engine().regular(lone, "Sacred Chevalier", listOf("Seikuriddo Shuvarie")) shouldBe "Lift My Curse, Sir Knight"
        Migration({ lone }, mapOf("Lift My Curse, Sir Knight" to listOf("The Monster Lady and the Holy Knight", "괴물 아가씨와 성기사")))
            .search("Sacred Chevalier", listOf("セイクリッド・シュヴァリエ", "Seikuriddo Shuvarie")) shouldBe null
    }

    @Test
    fun `a loose title score is not enough (Oshioki X-Cute vs Punishment for a Villainess, 0_44)`() = runBlocking<Unit> {
        val junk = listOf("Punishment for a Villainess", "My Master Likes to be Spanked")
        Migration({ junk }, mapOf("Punishment for a Villainess" to listOf("Akujo no Oshioki", "悪女のおしおき")))
            .search("Oshioki X-Cute", listOf("Oshioki Execute", "おしおきエクスキュート", "Punishment Execute")) shouldBe null
    }

    @Test
    fun `a shared name accepts the right series even when titles look nothing alike (Otome no Harawata)`() = runBlocking<Unit> {
        val english = "The Color of the Maiden's Intestines and Stars"
        Migration({ listOf(english) }, mapOf(english to listOf("Otome no Harawata Hoshi no Iro", "乙女のはらわた星の色")))
            .search("Otome no Harawata Hoshi no Iro", listOf("乙女のはらわた星の色", "星空色的少女心")) shouldBe english
    }

    @Test
    fun `a strong title match needs no details lookup (Sakurai-san)`() = runBlocking<Unit> {
        val engine = Migration({ listOf("Sakurai-san Wants to Be Noticed", "Yuzukawa-san wants you to understand") }, emptyMap())
        engine.search("Sakurai-san wa Kizuite Hoshii", listOf("Sakurai-san Wants to Be Noticed")) shouldBe
            "Sakurai-san Wants to Be Noticed"
        engine.lookups shouldBe emptyList()
    }

    @Test
    fun `when the main title finds nothing, alternative titles are searched`() = runBlocking<Unit> {
        val engine = Migration({ q -> if (q == "Other World Warrior") listOf("Other World Warrior") else emptyList() }, emptyMap())
        engine.search("Ichajeon Yongbyeong", listOf("이차원 용병", "Other World Warrior")) shouldBe "Other World Warrior"
    }

    @Test
    fun `details lookups are capped, failures tolerated, and never repeated`() = runBlocking<Unit> {
        val results = listOf("Wrong A", "Wrong B", "Wrong C", "Wrong D", "Wrong E")
        Migration({ results }, emptyMap()).let {
            it.search("Some Title Here", emptyList()) shouldBe null
            it.lookups.size shouldBe BaseSmartSearchEngine.MAX_NAME_CHECKS
        }
        // The retry with an alternative title gets the same results: only the unchecked ones are looked up.
        Migration({ results }, mapOf("Wrong A" to listOf("Nope"))).let {
            it.search("Some Title Here", listOf("Another Name Entirely")) shouldBe null
            it.lookups.sorted() shouldBe results
        }
    }

    // --- distinctive words (user's r10833 run: Nishino -> Tales of Destiny on Kagane) ---

    @Test
    fun `a formulaic title with a different key word is not a strong match`() = runBlocking<Unit> {
        AlternativeTitles.sameWords("Tales of Nishino", "Tales of Destiny") shouldBe false
        Migration({ listOf("Tales of Destiny") }, mapOf("Tales of Destiny" to emptyList()))
            .search(
                "Nishino ~ The Boy at the Bottom of the School Caste and Also at the Top of the Underground",
                listOf("Tales of Nishino", "西野 ～学内カースト最下位にして異能世界最強の少年～"),
            ) shouldBe null
    }

    @Test
    fun `a doujinshi of the series is not the series`() {
        AlternativeTitles.sameWords("Sono Bisque Doll wa Koi o suru", "Sono Bisque Doll wa Koi o Suru dj - Love") shouldBe false
    }

    @Test
    fun `small spelling differences and filler words still count as the same words`() {
        AlternativeTitles.sameWords("Shindere Shoujo to Kodoku na Shinigami", "Shindere Shōjo to Kodoku na Shinigami") shouldBe true
        AlternativeTitles.sameWords("The Dungeon Seeker", "Dungeon Seeker") shouldBe true
        AlternativeTitles.sameWords("Reincarnation Colosseum", "Reincarnation Coliseum") shouldBe true
    }

    @Test
    fun `a candidate titled exactly as one of the names wins over higher scoring look-alikes`() = runBlocking<Unit> {
        val results = listOf("Sono Bisque Doll wa Koi o Suru dj - Love", "Sono Bisque Doll wa Koi o Suru dj - Dressing in Love", "My Dress-Up Darling")
        val engine = Migration({ results }, emptyMap())
        engine.search("Sono Bisque Doll wa Koi o suru", listOf("Kisekoi", "My Dress-Up Darling")) shouldBe "My Dress-Up Darling"
        engine.lookups shouldBe emptyList()
    }
}
