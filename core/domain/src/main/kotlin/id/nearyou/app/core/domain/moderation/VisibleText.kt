package id.nearyou.app.core.domain.moderation

/**
 * Body of a regex character class for every character that is not drawn as a letter and so can
 * split a word unseen: each Unicode format character (`\p{Cf}`: zero-width space, ZWNJ, ZWJ, bidi
 * controls, BOM, soft hyphen, …), each other `Default_Ignorable_Code_Point` (DerivedCoreProperties:
 * CGJ, variation selectors, Hangul fillers, tags, …) and each control character that is not
 * whitespace (`\p{Cc}` minus tab, LF, VT, FF, CR and FS..US, which stay word boundaries).
 * `java.util.regex` has no property for the default-ignorable set, so its ranges are listed. The one
 * definition of "invisible" for moderation and visible-emptiness checks, with [visibleText]'s
 * U+2800 rule.
 */
const val INVISIBLE_CHAR_CLASS: String =
    "\\p{Cf}\\u00AD\\u034F\\u061C\\u115F\\u1160\\u17B4\\u17B5\\u180B-\\u180F\\u200B-\\u200F\\u202A-\\u202E" +
        "\\u2060-\\u206F\\u3164\\uFE00-\\uFE0F\\uFEFF\\uFFA0\\uFFF0-\\uFFF8\\x{1BCA0}-\\x{1BCA3}" +
        "\\x{1D173}-\\x{1D17A}\\x{E0000}-\\x{E0FFF}\\x00-\\x08\\x0E-\\x1B\\x7F-\\x9F"

private val INVISIBLE = Regex("[$INVISIBLE_CHAR_CLASS]")

/**
 * U+2800 BRAILLE PATTERN BLANK: a symbol, not default-ignorable, but drawn as an empty cell (#691).
 * It reads as a gap, so it becomes a space rather than nothing: content made only of it is blank,
 * and in keyword matching it separates words instead of joining them. Other braille patterns
 * (U+2801..U+28FF) are visible text.
 */
private const val BRAILLE_PATTERN_BLANK = '\u2800'

/**
 * [text] with every [INVISIBLE_CHAR_CLASS] character removed and each [BRAILLE_PATTERN_BLANK]
 * turned into a space. A copy for keyword matching, emptiness checks and wordlist-entry
 * normalization; stored user text keeps its ZWJ so emoji sequences survive.
 */
fun visibleText(text: String): String {
    // Printable ASCII and the whitespace controls hold no class member: such text skips the regex.
    if (text.all { it in ' '..'~' || it in '\t'..'\r' }) return text
    return text.replace(INVISIBLE, "").replace(BRAILLE_PATTERN_BLANK, ' ')
}
