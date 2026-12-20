package id.nearyou.app.user

import id.nearyou.app.core.domain.moderation.KeywordMatcher
import java.text.Normalizer

/**
 * Display names that read as the brand, our staff or the deleted-account label (`profile-edit`, #622).
 * This is the one place to change the policy: add, remove or move a word in the three lists below.
 * Words are lowercase a-z; a space in a word is optional in the name.
 *
 * Handles have their own list, the `reserved_usernames` table.
 */
internal object ReservedDisplayNames {
    /** Reserved anywhere in the name, also glued to other letters ("TeamNearYou"). */
    private val BRAND = listOf("nearyou", "nearyouid")

    /** Reserved as a whole word of the name: "Admin Toko" is, "Administrasi" is not. */
    private val STAFF_AND_PLACEHOLDER =
        listOf(
            "admin",
            "admins",
            "superadmin",
            "administrator",
            "moderator",
            "moderators",
            "tim moderasi",
            // Also covers "staff": a letter may repeat.
            "staf",
            "customer service",
            "customer care",
            "customer support",
            // The name of a deleted account (`AccountHardDeleteWorker`), then its English forms.
            "akun dihapus",
            "deleted user",
            "deleted account",
        )

    /** Reserved only when the whole name consists of reserved words: "Official" is, "Toko Kue Official" is not. */
    private val GENERAL =
        listOf(
            "official",
            "official account",
            "official team",
            "akun official",
            "tim official",
            "akun resmi",
            "tim resmi",
            "support",
            "tim support",
            "team support",
            "support team",
            "layanan pelanggan",
            "pusat bantuan",
            "help desk",
            "system",
            "sistem",
            "akun sistem",
        )

    /**
     * Characters that pass for a letter, after [normalize]: digits and symbols, then Cyrillic, Greek and
     * small-capital forms. Escaped, because in source they look the same as the letter.
     *
     * ponytail: a fixed table of common look-alikes; ICU's confusables data if reports show it is too small.
     */
    private val LOOK_ALIKES =
        mapOf(
            'a' to "4@\u0251\u0430\u03B1\u1D00",
            'b' to "8\u0432\u03B2\u0299",
            'c' to "\u0441\u1D04",
            'd' to "\u0501\u0111\u1D05",
            'e' to "3\u0435\u0454\u03B5\u1D07",
            'f' to "\u0493\uA730",
            'g' to "9\u0261\u0262",
            'h' to "\u043D\u04BB\u029C",
            'i' to "1l!|\u0456\u03B9\u0131\u026A",
            'k' to "\u043A\u03BA\u1D0B",
            'l' to "1i!|\u04CF\u0142\u029F",
            'm' to "\u043C\u03BC\u1D0D",
            'n' to "\u043F\u0438\u03B7\u03BD\u0274",
            'o' to "0\u043E\u03BF\u00F8\u1D0F",
            'p' to "\u0440\u03C1\u1D18",
            'r' to "\u0433\u044F\u0280",
            's' to "5$\u0455\uA731",
            't' to "7+\u0442\u03C4\u1D1B",
            'u' to "\u03C5\u1D1C",
            'v' to "\u03BD\u1D20",
            'y' to "\u0443\u04AF\u03B3\u03C5\u028F",
        )

    private val COMBINING_MARKS = Regex("\\p{M}+")

    /** White letters on a black circle (U+1F150) or square (U+1F170), A to Z. NFKC leaves them as symbols. */
    private val ENCLOSED_LETTER = Regex("[\\x{1F150}-\\x{1F169}\\x{1F170}-\\x{1F189}]")

    private val BRAND_WORDS = BRAND.map(::spelling)
    private val WHOLE_WORDS = (BRAND + STAFF_AND_PLACEHOLDER).map(::spelling)
    private val WHOLE_NAME_WORDS = (BRAND + STAFF_AND_PLACEHOLDER + GENERAL).map(::spelling)

    /** Reads the name once, so the time is bounded whatever it contains. */
    fun isReserved(displayName: String): Boolean {
        val name = normalize(displayName).codePoints().toArray()
        val glued = BRAND_WORDS.map { Reader(it, gapsAllowed = false) }
        val wholeWord = WHOLE_WORDS.map { Reader(it) }
        val wholeName = WHOLE_NAME_WORDS.map { Reader(it) }
        // Everything read so far is: no letter at all / reserved words and no other letter.
        var noLetterYet = true
        var onlyReserved = false
        name.forEachIndexed { i, char ->
            if (glued.any { it.read(char, mayStart = true) }) return true

            val atWordStart = i == 0 || !makesWordLonger(name[i - 1])
            val wordEnds = wholeWord.count { it.read(char, mayStart = atWordStart) } > 0
            if (wordEnds && !goesOnAfter(name, i)) return true

            val partStarts = noLetterYet || onlyReserved
            val partEnds = wholeName.count { it.read(char, mayStart = partStarts) } > 0
            val letter = Character.isLetter(char)
            onlyReserved = partEnds || (onlyReserved && !letter)
            noLetterYet = noLetterYet && !letter
        }
        return onlyReserved
    }

    /** Follows one list word through a name. Bit n of [lastRead] and [beforeGap] stands for the word's letter n. */
    private class Reader(
        private val spelling: List<IntArray>,
        private val gapsAllowed: Boolean = true,
    ) {
        private var lastRead = 0
        private var beforeGap = 0

        /** Takes the next character of the name; `true` when the word can end with it. */
        fun read(
            char: Int,
            mayStart: Boolean,
        ): Boolean {
            val reached = lastRead or beforeGap
            val possible = reached or (reached shl 1) or (if (mayStart) 1 else 0)
            lastRead = spelling.indices.filter { char in spelling[it] }.fold(0) { bits, n -> bits or (1 shl n) } and possible
            beforeGap = if (gapsAllowed && !Character.isLetterOrDigit(char)) reached else 0
            return lastRead and (1 shl spelling.lastIndex) != 0
        }
    }

    /** "Admin123" is the word and "Staf4n" is a longer one: the word goes on when a letter follows, also after digits. */
    private fun goesOnAfter(
        name: IntArray,
        index: Int,
    ): Boolean {
        val next = (index + 1..name.lastIndex).firstOrNull { !Character.isDigit(name[it]) } ?: return false
        return makesWordLonger(name[next])
    }

    /** A letter of another script, such as the katakana "tsu" of many nicknames, only decorates the word next to it. */
    private fun makesWordLonger(char: Int): Boolean =
        Character.isLetter(char) &&
            when (Character.UnicodeScript.of(char)) {
                Character.UnicodeScript.LATIN, Character.UnicodeScript.GREEK, Character.UnicodeScript.CYRILLIC -> true
                else -> false
            }

    /** The keyword matcher's form (invisible characters removed, NFKC, lowercase), without accents and enclosures. */
    private fun normalize(displayName: String): String =
        Normalizer
            .normalize(KeywordMatcher.normalizeForMatch(displayName), Normalizer.Form.NFD)
            .replace(COMBINING_MARKS, "")
            .replace(ENCLOSED_LETTER) { ('a' + (it.value.codePointAt(0) - 0x1F150) % 0x20).toString() }

    /** Per letter of the word, the characters that pass for it. Any letter may repeat, so "ff" counts as one. */
    private fun spelling(word: String): List<IntArray> {
        val letters = word.filter { it != ' ' }
        return letters
            .filterIndexed { i, letter -> i == 0 || letter != letters[i - 1] }
            .map { letter -> (letter + LOOK_ALIKES[letter].orEmpty()).codePoints().toArray() }
    }
}
