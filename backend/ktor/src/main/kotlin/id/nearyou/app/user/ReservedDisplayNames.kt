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
            "administrator",
            "moderator",
            // Also covers "staff": a letter may repeat.
            "staf",
            "customer service",
            "customer care",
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
            "akun resmi",
            "tim resmi",
            "support",
            "tim support",
            "support team",
            "layanan pelanggan",
            "pusat bantuan",
            "help desk",
            "system",
            "sistem",
        )

    /**
     * Characters that pass for a letter, after [normalize]: digits and symbols, then Cyrillic, Greek and
     * small-capital forms. Escaped, because in source they look the same as the letter.
     *
     * ponytail: a fixed table of common look-alikes; ICU's confusables data if reports show it is too small.
     */
    private val LOOK_ALIKES =
        mapOf(
            'a' to "4@\u0430\u03B1\u1D00",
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

    /** What may stand between the letters of a word: anything but a letter or a digit. */
    private const val GAP = "[^\\p{L}\\p{N}]*"

    private val COMBINING_MARKS = Regex("\\p{M}+")

    private val BRAND_ANYWHERE = Regex(anyOf(BRAND, gap = ""))

    // Right edge: no letter, also not after digits, so "Admin123" is the word and "Staf4n" is a name.
    private val WHOLE_WORD = Regex("(?<!\\p{L})${anyOf(BRAND + STAFF_AND_PLACEHOLDER, GAP)}(?!\\p{N}*\\p{L})")

    private val WHOLE_NAME = Regex("[^\\p{L}]*(?:${anyOf(BRAND + STAFF_AND_PLACEHOLDER + GENERAL, GAP)}[^\\p{L}]*)+")

    fun isReserved(displayName: String): Boolean {
        val name = normalize(displayName)
        return BRAND_ANYWHERE.containsMatchIn(name) || WHOLE_WORD.containsMatchIn(name) || WHOLE_NAME.matches(name)
    }

    /** The keyword matcher's form (invisible characters removed, NFKC, lowercase), without accents. */
    private fun normalize(displayName: String): String =
        Normalizer
            .normalize(KeywordMatcher.normalizeForMatch(displayName), Normalizer.Form.NFD)
            .replace(COMBINING_MARKS, "")

    private fun anyOf(
        words: List<String>,
        gap: String,
    ): String = words.joinToString(separator = "|", prefix = "(?:", postfix = ")") { spelled(it, gap) }

    /** One character class per letter, each repeatable; the second of a doubled letter is optional ("ff" = "f f" = "f"). */
    private fun spelled(
        word: String,
        gap: String,
    ): String {
        val letters = word.filter { it != ' ' }
        return letters
            .mapIndexed { i, letter ->
                val repeat = if (i > 0 && letter == letters[i - 1]) "*" else "+"
                "[$letter${LOOK_ALIKES[letter].orEmpty()}]$repeat"
            }.joinToString(gap)
    }
}
