package id.nearyou.app.core.domain.moderation

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/**
 * Tests for [KeywordMatcher]. Covers the spec scenarios in
 * `### Requirement: KeywordMatcher is a pure-Kotlin Aho-Corasick engine in :core:domain`
 * plus 4 implementation edge cases:
 *  - keyword equal to entire content
 *  - overlapping Aho-Corasick suffix-link emission
 *  - Indonesian non-ASCII content lowercased
 *  - long content × many keywords (no quadratic blowup)
 * plus the invisible-character scenarios (#621): zero-width / format / default-ignorable /
 * control characters inside or around a keyword, or inside a keyword entry, a right-to-left
 * override, or a fullwidth form never hide a match; and the word-boundary rule (#685): every
 * code point that is not a letter, digit / number or combining mark ends a word.
 */
class KeywordMatcherTest : StringSpec({

    "Single match returns one element" {
        val result = KeywordMatcher.match("apa kabar dunia", listOf("kabar", "salam"))
        result shouldBe MatchResult(matchedKeywords = listOf("kabar"), matchCount = 1)
    }

    "Multiple distinct matches in first-occurrence order" {
        val result =
            KeywordMatcher.match(
                "ini adalah teks yang penuh dengan kata-kata",
                listOf("ini", "yang", "kata"),
            )
        result.matchedKeywords shouldBe listOf("ini", "yang", "kata")
        result.matchCount shouldBe 3
    }

    "Repeated occurrence of one keyword counts once" {
        val result = KeywordMatcher.match("foo bar foo baz foo", listOf("foo"))
        result shouldBe MatchResult(matchedKeywords = listOf("foo"), matchCount = 1)
    }

    "Word boundary respected — embedded substring does not match" {
        val result = KeywordMatcher.match("foobar barfoo foo", listOf("foo"))
        result shouldBe MatchResult(matchedKeywords = listOf("foo"), matchCount = 1)
    }

    "Case-insensitive match" {
        val result = KeywordMatcher.match("APA KABAR", listOf("kabar"))
        result shouldBe MatchResult(matchedKeywords = listOf("kabar"), matchCount = 1)
    }

    "Empty keyword list returns no-match" {
        val result = KeywordMatcher.match("any text", emptyList())
        result shouldBe MatchResult(matchedKeywords = emptyList(), matchCount = 0)
    }

    "Empty content returns no-match" {
        val result = KeywordMatcher.match("", listOf("foo", "bar"))
        result shouldBe MatchResult(matchedKeywords = emptyList(), matchCount = 0)
    }

    "Punctuation and whitespace boundaries both match" {
        val result = KeywordMatcher.match("foo, bar! baz.", listOf("foo", "bar", "baz"))
        result.matchedKeywords shouldBe listOf("foo", "bar", "baz")
        result.matchCount shouldBe 3
    }

    "Keyword equal to entire content matches" {
        val result = KeywordMatcher.match("foo", listOf("foo"))
        result shouldBe MatchResult(matchedKeywords = listOf("foo"), matchCount = 1)
    }

    "Overlapping keywords both match via Aho-Corasick suffix-link emission" {
        val result = KeywordMatcher.match("abcd", listOf("abc", "bcd"))
        result.matchedKeywords shouldBe listOf("abc", "bcd")
        result.matchCount shouldBe 2
    }

    "Overlapping keywords inside larger word do NOT match (no outer boundary)" {
        // Per spec scenario: 'xabcdy' with ['abc', 'bcd'] — outer-left 'x' and outer-right 'y'
        // are not boundaries → neither emits. The chain treatment ensures both fall together.
        val result = KeywordMatcher.match("xabcdy", listOf("abc", "bcd"))
        result shouldBe MatchResult(matchedKeywords = emptyList(), matchCount = 0)
    }

    "Indonesian non-ASCII content lowercased correctly preserves diacritics" {
        val result = KeywordMatcher.match("halo Dünia", listOf("dünia"))
        result shouldBe MatchResult(matchedKeywords = listOf("dünia"), matchCount = 1)
    }

    "Multiple repeated occurrences across word boundaries dedupe" {
        // Three 'foo' tokens, all word-boundary valid. Distinct count = 1.
        val result = KeywordMatcher.match("foo. foo, foo!", listOf("foo"))
        result shouldBe MatchResult(matchedKeywords = listOf("foo"), matchCount = 1)
    }

    "No-match path returns canonical empty result (zero allocations beyond MatchResult)" {
        val result = KeywordMatcher.match("perfectly clean indonesian text", listOf("xyzabc", "qrs"))
        result.matchedKeywords shouldBe emptyList()
        result.matchCount shouldBe 0
    }

    "Long content with 50 patterns scans in linear time" {
        // Edge-case test: 10,000+ char content × 50 patterns. Aho-Corasick is O(content + matches),
        // so this should complete in well under a second even on a slow CI runner. The assertion
        // is correctness (no spurious matches) rather than wall-clock perf, since perf assertions
        // are flaky in CI; the test exists to confirm we did not introduce a quadratic codepath.
        // Use a zero-padded numeric suffix so patterns are not prefix-substrings of each other
        // (e.g., "px01" is NOT a prefix of "px15" — they differ at position 2). Otherwise
        // Aho-Corasick's suffix-link emission semantics would (correctly) emit overlapping
        // shorter prefixes, which is a separate scenario covered elsewhere.
        val keywords = (1..50).map { "px${it.toString().padStart(2, '0')}" }
        val content =
            buildString {
                repeat(2000) { append("clean indonesian content. ") }
                append("px01 px07 px15 px30 px50.")
            }
        val result = KeywordMatcher.match(content, keywords)
        result.matchedKeywords shouldBe listOf("px01", "px07", "px15", "px30", "px50")
        result.matchCount shouldBe 5
    }

    "Empty string in keyword list is silently ignored" {
        // Empty keyword has no semantic value; the matcher skips empties during build rather
        // than treating them as 'matches everything'.
        val result = KeywordMatcher.match("hello world", listOf("", "world"))
        result shouldBe MatchResult(matchedKeywords = listOf("world"), matchCount = 1)
    }

    "A zero-width-split keyword still matches (#621)" {
        val result = KeywordMatcher.match("ini ka\u200Bsar sekali", listOf("kasar"))
        result shouldBe MatchResult(matchedKeywords = listOf("kasar"), matchCount = 1)
    }

    "ZWNJ, ZWJ, BOM and soft hyphen inside a keyword are ignored like ZWSP" {
        for (invisible in listOf("\u200C", "\u200D", "\uFEFF", "\u00AD", "\u2060", "\u034F", "\uFE0F")) {
            KeywordMatcher.match("ini ka${invisible}sar sekali", listOf("kasar")) shouldBe
                MatchResult(matchedKeywords = listOf("kasar"), matchCount = 1)
        }
    }

    "Invisible characters next to a keyword do not hide its word boundary" {
        val result = KeywordMatcher.match("\u200Bkasar\u200B, \u202Ekasar\u202C!", listOf("kasar"))
        result shouldBe MatchResult(matchedKeywords = listOf("kasar"), matchCount = 1)
    }

    "Invisible characters in a keyword entry are ignored" {
        val result = KeywordMatcher.match("ini kasar sekali", listOf("ka\u200Bsar"))
        result shouldBe MatchResult(matchedKeywords = listOf("kasar"), matchCount = 1)
    }

    "A keyword with no visible character is skipped, not a match-everything pattern" {
        // U+2800 and a plain space normalize to a space, which would otherwise match the gap in "! (".
        KeywordMatcher.match("hello\u200B world ! (", listOf("\u200B", "\u200D\uFEFF", "\u2800", " ", "world")) shouldBe
            MatchResult(matchedKeywords = listOf("world"), matchCount = 1)
        KeywordMatcher.match("a\u200Bb", listOf("\u200B")) shouldBe MatchResult(matchedKeywords = emptyList(), matchCount = 0)
    }

    "An emoji ZWJ sequence does not false-match: removing the joiner keeps the emoji" {
        // The emoji still separates "ka" from "sar", so no keyword appears.
        KeywordMatcher.match("ka👨\u200D👩\u200D👧sar", listOf("kasar")) shouldBe
            MatchResult(matchedKeywords = emptyList(), matchCount = 0)
        // A family emoji next to a keyword leaves the keyword's own boundaries alone.
        KeywordMatcher.match("👨\u200D👩\u200D👧 kasar", listOf("kasar")) shouldBe
            MatchResult(matchedKeywords = listOf("kasar"), matchCount = 1)
    }

    "An invisible character is not a word boundary: a word joined by one reads as the joined word" {
        KeywordMatcher.match("kata\u200Bkunci", listOf("kata")) shouldBe
            MatchResult(matchedKeywords = emptyList(), matchCount = 0)
        for (keywords in listOf(listOf("kata"), listOf("kata", "kunci"), listOf("katakunci"))) {
            KeywordMatcher.match("kata\u200Bkunci", keywords) shouldBe KeywordMatcher.match("katakunci", keywords)
        }
    }

    "A keyword displayed through a right-to-left override still matches (display order)" {
        // "rasak" under RLO is drawn as "kasar"; the logical text matches too, so both forms are caught.
        KeywordMatcher.match("lihat \u202Erasak\u202C dong", listOf("kasar")) shouldBe
            MatchResult(matchedKeywords = listOf("kasar"), matchCount = 1)
        KeywordMatcher.match("lihat \u202Ekasar\u202C dong", listOf("kasar")) shouldBe
            MatchResult(matchedKeywords = listOf("kasar"), matchCount = 1)
        // Natural right-to-left text without a bidi control is matched in logical order only: its
        // display order (the letters reversed) would equal this keyword.
        KeywordMatcher.match("\u05E9\u05DC\u05D5\u05DD", listOf("\u05DD\u05D5\u05DC\u05E9")) shouldBe
            MatchResult(matchedKeywords = emptyList(), matchCount = 0)
    }

    "Logical and display order hitting different entries count as two distinct keywords" {
        KeywordMatcher.match("\u202Erasak\u202C", listOf("kasar", "rasak")) shouldBe
            MatchResult(matchedKeywords = listOf("rasak", "kasar"), matchCount = 2)
    }

    "A non-whitespace control character inside a keyword is ignored; whitespace controls stay boundaries" {
        for (control in listOf("\u0001", "\u001B", "\u007F", "\u0085")) {
            KeywordMatcher.match("ini ka${control}sar", listOf("kasar")) shouldBe
                MatchResult(matchedKeywords = listOf("kasar"), matchCount = 1)
        }
        KeywordMatcher.match("ka\tsar", listOf("kasar")) shouldBe MatchResult(matchedKeywords = emptyList(), matchCount = 0)
    }

    "Content and keyword entries are compared in NFKC form (fullwidth letters)" {
        val fullwidth = "\uFF4B\uFF41\uFF53\uFF41\uFF52"
        KeywordMatcher.match("ini $fullwidth sekali", listOf("kasar")) shouldBe
            MatchResult(matchedKeywords = listOf("kasar"), matchCount = 1)
        KeywordMatcher.match("ini kasar sekali", listOf(fullwidth)) shouldBe
            MatchResult(matchedKeywords = listOf("kasar"), matchCount = 1)
    }

    "An invisible character before a combining mark does not block NFKC composition" {
        // u + CGJ + U+0308 is drawn as "\u00FC": the CGJ is removed before NFKC, so the pair composes.
        for (invisible in listOf("\u034F", "\u200B")) {
            KeywordMatcher.match("ini du$invisible\u0308nia", listOf("d\u00FCnia")) shouldBe
                MatchResult(matchedKeywords = listOf("d\u00FCnia"), matchCount = 1)
        }
    }

    "A braille pattern blank separates words like a space (#691)" {
        // U+2800 is drawn as an empty cell: "kasar\u2800jelek" reads as two words, "ka\u2800sar" as "ka sar".
        KeywordMatcher.match("kasar\u2800jelek", listOf("kasar")) shouldBe
            MatchResult(matchedKeywords = listOf("kasar"), matchCount = 1)
        KeywordMatcher.match("ka\u2800sar", listOf("kasar")) shouldBe
            MatchResult(matchedKeywords = emptyList(), matchCount = 0)
    }

    "Brackets and parentheses are recognized as word boundaries" {
        val result = KeywordMatcher.match("text(foo)more[bar]end{baz}", listOf("foo", "bar", "baz"))
        result.matchedKeywords shouldBe listOf("foo", "bar", "baz")
        result.matchCount shouldBe 3
    }

    // #685: every code point that is not a letter, digit / number or combining mark is a boundary.
    val kasar = MatchResult(matchedKeywords = listOf("kasar"), matchCount = 1)
    val none = MatchResult(matchedKeywords = emptyList(), matchCount = 0)

    "A keyword next to quotes, #, @, /, _, emoji or other symbols matches (#685)" {
        val contents =
            listOf(
                "kata \"kasar\" itu", "\u201Ckasar\u201D", "'kasar'", "\u00ABkasar\u00BB",
                "#kasar", "@kasar", "kasar/bodoh", "lihat contoh.id/berita/kasar", "cari?q=kasar&x=1",
                "kasar\uD83D\uDE21", "\uD83D\uDE21kasar", "*kasar*", "_kasar_", "~kasar~", "<kasar>",
                "kasar+", "kasar=", "kasar|", "kasar%", "kasar\$", "kasar\u2026", "kasar\u00BF",
                // A combining mark on a symbol belongs to the symbol: NFKC makes the acute accent a space plus
                // U+0301, and a keycap emoji is "#" + U+FE0F (removed) + U+20E3; a keycap digit is drawn as an emoji.
                // Marks alone back to start-of-string count as start-of-string ("\u20DDkasar").
                "\u00B4kasar", "kasar\u00B4", "#\uFE0F\u20E3kasar", "\u20DDkasar", "\u20E3kasar", "\u0903kasar",
                "1\uFE0F\u20E3kasar", "kasar1\uFE0F\u20E3", "kasar1\u20E3 halo",
            )
        for (content in contents) {
            withClue(content) { KeywordMatcher.match(content, listOf("kasar")) shouldBe kasar }
        }
    }

    "The accepted false-positive side: a handle or username segment that is the keyword matches (#685)" {
        for (content in listOf("halo @si_kasar", "x_kasar", "kasar_banget", "kasar.id", "https://contoh.id/kasar")) {
            withClue(content) { KeywordMatcher.match(content, listOf("kasar")) shouldBe kasar }
        }
    }

    "Letters, digits and combining marks stay inside the word: no match (#685)" {
        // Digits are word characters, so codes like "kasar123" and "kasar22" are one word (only a lone trailing 2 is
        // the reduplication shorthand); a suffix or prefix keeps the keyword inside a longer word; a combining mark
        // belongs to its letter.
        val sameWord =
            listOf(
                "kasar123", "kasar22", "kasar2x", "2kasar", "kasar1", "ini kasar3 sekali", "kasarnya", "sikasar",
                "kasar\u20DD", "kasar\u0E31", "kasar\u0903",
            )
        for (content in sameWord) {
            withClue(content) { KeywordMatcher.match(content, listOf("kasar")) shouldBe none }
        }
        // A letter from another script is a letter too, also outside the BMP (U+20000, which a per-Char check
        // would read as two surrogate boundaries); a mark on a letter before the keyword belongs to that letter.
        val inWord =
            listOf(
                "kasar\u0434", "kasar\uD840\uDC00", "\uD840\uDC00kasar", "x\u20DDkasar", "x\u0301kasar", "\u00E1kasar",
                // Other letter and number classes (an iteration mark, an ideographic zero, a Tamil numeral), a mark
                // outside the BMP, and a digit with a mark that is not a keycap.
                "kasar\u3005", "kasar\u3007", "kasar\u0BF0", "x\uD834\uDD65kasar", "1\u20DDkasar", "kasar1\u0301",
                "kasar2\uD840\uDC00",
            )
        for (content in inWord + listOf("x\u20E3kasar", "kasarx\u20E3")) {
            withClue(content) { KeywordMatcher.match(content, listOf("kasar")) shouldBe none }
        }
    }

    "The reduplication shorthand: a lone trailing 2 ends the word (#685, operator decision 2026-12-14)" {
        // NFKC makes a superscript or fullwidth 2 the ASCII 2 before the boundary check.
        val shorthand =
            listOf(
                "kasar2",
                "ini kasar2 sekali",
                "kasar2!",
                "kasar2\uD83D\uDE21",
                "(kasar2)",
                "kasar2-kasar2",
                "kasar\u00B2",
                "kasar\uFF12",
            )
        for (content in shorthand) {
            withClue(content) { KeywordMatcher.match(content, listOf("kasar")) shouldBe kasar }
        }
        // Only after a letter: a number ending in 2 is one number, not a reduplicated shorter one.
        for ((content, keyword) in listOf("harga 142 ribu" to "14", "882" to "88", "abc12" to "abc1")) {
            withClue(content) { KeywordMatcher.match(content, listOf(keyword)) shouldBe none }
        }
        // A list entry that carries the 2 itself still matches the written form.
        KeywordMatcher.match("kasar2", listOf("kasar2")) shouldBe
            MatchResult(matchedKeywords = listOf("kasar2"), matchCount = 1)
        // The letter before the 2 may lie outside the BMP.
        KeywordMatcher.match("\uD840\uDC002", listOf("\uD840\uDC00")) shouldBe
            MatchResult(matchedKeywords = listOf("\uD840\uDC00"), matchCount = 1)
    }

    "Display order keeps a keycap or combining mark on its base (#685)" {
        // Under a right-to-left override "rasak1\u20E3" is drawn as "1\u20E3kasar": the run is reversed by grapheme
        // cluster, so the keycap stays on its digit and ends the word; the reduplication 2 reads the same way.
        for (content in listOf("\u202Erasak1\uFE0F\u20E3\u202C", "\u202E2rasak\u202C")) {
            withClue(content) { KeywordMatcher.match(content, listOf("kasar")) shouldBe kasar }
        }
        // A mark drawn on the letter after the keyword still continues the word.
        KeywordMatcher.match("\u202Ex\u0301rasak\u202C", listOf("kasar")) shouldBe none
    }

    "Hyphenated reduplication still splits into words (#685 leaves the hyphen a boundary)" {
        KeywordMatcher.match("kasar-kasar", listOf("kasar")) shouldBe kasar
        KeywordMatcher.match("kata-kata", listOf("kata", "kata-kata")) shouldBe
            MatchResult(matchedKeywords = listOf("kata", "kata-kata"), matchCount = 2)
    }
})
