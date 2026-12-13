package id.nearyou.app.core.domain.moderation

/**
 * Body of a regex character class for every character a reader cannot see: each Unicode format
 * character (`\p{Cf}`: zero-width space, ZWNJ, ZWJ, bidi controls, BOM, soft hyphen, …) plus each
 * other `Default_Ignorable_Code_Point` (DerivedCoreProperties: CGJ, variation selectors, Hangul
 * fillers, tags, …). `java.util.regex` has no property for the default-ignorable set, so its ranges
 * are listed. The one definition of "invisible" for moderation and visible-emptiness checks.
 */
const val INVISIBLE_CHAR_CLASS: String =
    "\\p{Cf}\\u00AD\\u034F\\u061C\\u115F\\u1160\\u17B4\\u17B5\\u180B-\\u180F\\u200B-\\u200F\\u202A-\\u202E" +
        "\\u2060-\\u206F\\u3164\\uFE00-\\uFE0F\\uFEFF\\uFFA0\\uFFF0-\\uFFF8\\x{1BCA0}-\\x{1BCA3}" +
        "\\x{1D173}-\\x{1D17A}\\x{E0000}-\\x{E0FFF}"

private val INVISIBLE = Regex("[$INVISIBLE_CHAR_CLASS]")

/**
 * [text] as a reader sees it: every [INVISIBLE_CHAR_CLASS] character removed. A copy for keyword
 * matching, emptiness checks and wordlist-entry normalization; stored user text keeps its ZWJ so
 * emoji sequences survive.
 */
fun visibleText(text: String): String {
    // No format or default-ignorable code point lies below U+00AD: plain ASCII text skips the regex.
    if (text.all { it < '\u00AD' }) return text
    return text.replace(INVISIBLE, "")
}
