package mihon.feature.migration.list.search

import com.aallam.similarity.NormalizedLevenshtein
import java.text.Normalizer
import java.util.Locale

/**
 * Other titles a series is known by, read from its description. Sources disagree on which title
 * they list (romaji, English, native), so matching only the title stored in the library misses
 * the same series on a source that uses another one.
 *
 * Two formats are read, both one title per line and ended by a blank line:
 * - plain, as Comick, Comix and Bato write it: an `Alternative Titles:` / `Alternative Names:`
 *   line, then optionally bulleted titles;
 * - Markdown, as keiyoushi's `MarkdownDescription` writes it (Atsumaru and others):
 *   `**Alternative Names:**`, then `- ` items with Markdown characters backslash-escaped.
 */
internal object AlternativeTitles {

    private val HEADER = Regex(
        """^[ \t]*(?:\*\*|__)?Alternative (?:Titles|Names)[ \t]*:[ \t]*(?:\*\*|__)?[ \t]*$""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE),
    )

    private val MARKDOWN_ESCAPE = Regex("""\\([\\`*_{}\[\]()#+\-.!|~<>])""")
    private val NOT_LETTER_OR_DIGIT = Regex("""[^\p{L}\p{N}]+""")

    /**
     * Upper bound so a malformed description cannot turn into hundreds of comparisons. The
     * largest real block in the user's library has 37 names, and the official English title can
     * be the last one ("My Dress-Up Darling" is 37th for Sono Bisque Doll), so keep headroom.
     */
    private const val MAX_TITLES = 50

    private val COMBINING_MARK = Regex("""\p{Mn}+""")
    private val normalizedLevenshtein = NormalizedLevenshtein()

    /** Words that say nothing about which series a title is. */
    private val FILLER_WORDS = setOf(
        "the", "and", "for", "with", "from", "into", "that", "this", "are", "was", "its", "who", "but", "not",
        "you", "your", "her", "his", "she", "him", "they", "their", "our", "all", "one", "out", "off",
    )

    /** Two words count as the same when at least this similar (Shoujo/Shōjo, Colosseum/Coliseum). */
    private const val SAME_WORD = 0.6

    /** Shorter names ("Oni", "Mob") are too generic to identify a series on their own. */
    private const val MIN_NAME_LENGTH = 4

    fun fromDescription(description: String?): List<String> {
        if (description.isNullOrBlank()) return emptyList()
        val header = HEADER.find(description) ?: return emptyList()
        return description.substring(header.range.last + 1)
            .lineSequence()
            .dropWhile { it.isBlank() }
            .takeWhile { it.isNotBlank() }
            .map { it.trim().trimStart('•', '·', '*', '-').trim() }
            .map { it.replace(MARKDOWN_ESCAPE, "$1") }
            .filter { it.length >= 2 }
            .distinct()
            .take(MAX_TITLES)
            .toList()
    }

    /**
     * Case, width, spacing and punctuation folded away, so equal names compare equal:
     * "Sensei Can't Teach Me Love" = "sensei cant teach me love", "乙女のはらわた 星の色" = "乙女のはらわた星の色".
     */
    fun normalize(name: String): String =
        Normalizer.normalize(name, Normalizer.Form.NFKC)
            .lowercase(Locale.ROOT)
            .replace(NOT_LETTER_OR_DIGIT, "")

    /**
     * Whether two entries list the same name, ignoring case and punctuation. This identifies the
     * same series far more reliably than title similarity: unrelated series rarely share an exact
     * name, while the same series often has no similar-looking title in common (romaji on one
     * source, English on the other).
     */
    fun sharesName(ours: Collection<String>, theirs: Collection<String>): Boolean {
        val known = ours.map(::normalize).filter { it.length >= MIN_NAME_LENGTH }.toSet()
        return theirs.any { normalize(it) in known }
    }

    /**
     * Whether every distinctive word of [a] has a counterpart in [b] and the other way round.
     * Title similarity alone is fooled by short formulaic names: "Tales of Nishino" vs "Tales of
     * Destiny" scores 0.75 although the one word that matters differs, and a doujinshi title
     * ("Sono Bisque Doll wa Koi o Suru dj - Love") contains the whole original title plus a few
     * words. Filler words and words under 3 letters are ignored; accents are folded.
     */
    fun sameWords(a: String, b: String): Boolean {
        val wordsA = words(a)
        val wordsB = words(b)
        if (wordsA.isEmpty() || wordsB.isEmpty()) return true
        return covers(wordsA, wordsB) && covers(wordsB, wordsA)
    }

    private fun words(title: String): List<String> =
        Normalizer.normalize(Normalizer.normalize(title, Normalizer.Form.NFKC), Normalizer.Form.NFD)
            .replace(COMBINING_MARK, "")
            .lowercase(Locale.ROOT)
            .split(NOT_LETTER_OR_DIGIT)
            .filter { it.length >= 3 && it !in FILLER_WORDS }

    private fun covers(words: List<String>, others: List<String>) =
        words.all { word -> others.any { normalizedLevenshtein.similarity(word, it) >= SAME_WORD } }

    /**
     * Alternative titles worth searching for when the main title finds nothing: ones that differ
     * from it, Latin-script ones first since most sources index those, at most [max].
     */
    fun retryQueries(title: String, alternatives: List<String>, max: Int = 3): List<String> {
        val main = normalize(title)
        return alternatives
            .filter { normalize(it).let { n -> n.length >= MIN_NAME_LENGTH && n != main } }
            .distinctBy(::normalize)
            .sortedByDescending { name -> name.count { it in 'a'..'z' || it in 'A'..'Z' } * 2 > name.length }
            .take(max)
    }
}
