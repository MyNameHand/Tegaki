package mihon.feature.migration.list.search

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

    /** Upper bound so a malformed description cannot turn into hundreds of comparisons. */
    private const val MAX_TITLES = 30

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
