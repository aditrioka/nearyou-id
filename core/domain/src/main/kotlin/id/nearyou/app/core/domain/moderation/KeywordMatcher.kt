package id.nearyou.app.core.domain.moderation

import java.text.Bidi
import java.text.BreakIterator
import java.text.Normalizer
import java.util.Locale

/**
 * Result of a [KeywordMatcher.match] call.
 *
 * `matchedKeywords` is in first-occurrence order across the content (left-to-right),
 * with each distinct keyword listed at most once even if it appears multiple times.
 * `matchCount` is the size of `matchedKeywords` (distinct count, not occurrence count). Each
 * entry is the keyword in [KeywordMatcher.normalizeForMatch] form.
 *
 * The threshold semantics in `TextModerator` are over distinct list entries — repeating
 * the same keyword does not move you closer to the threshold. See `### Requirement:
 * KeywordMatcher is a pure-Kotlin Aho-Corasick engine in :core:domain` § "Distinct-keyword
 * counting" rationale.
 */
data class MatchResult(
    val matchedKeywords: List<String>,
    val matchCount: Int,
)

/**
 * Pure-Kotlin Aho-Corasick keyword matcher. No vendor SDK dependency, no I/O, no internal
 * caching — a fresh automaton is built per [match] call (sub-millisecond cost for ~50
 * patterns; rebuild profiling deferred to a future memoization layer if p99 ever shows
 * this matters per `content-moderation-keyword-lists` spec).
 *
 * Match semantics:
 *  - **Case-insensitive** — content and keywords are lowercased with `Locale.forLanguageTag("id")`
 *    before comparison so Indonesian text is folded correctly + non-ASCII diacritics are preserved.
 *  - **Word-boundary-aware** — a keyword's match span MUST be flanked on both sides by either
 *    start-of-string / end-of-string OR a boundary: any code point that is not a letter, a digit /
 *    number or a combining mark (whitespace, punctuation incl. `_ - ' " # @ / *`, symbols incl.
 *    emoji; #685), classified in [normalizeForMatch] form; on the left edge a combining mark counts
 *    as its base character, a keycap emoji (U+20E3 on `0`-`9`, `#` or `*`) ends the word on either
 *    side, and on the right edge a lone `2` after a letter is the reduplication shorthand
 *    (`"kata2"` = `"kata-kata"`). Adjacent / overlapping matches form a "chain"
 *    whose outer boundaries are checked once for the whole chain (so `"abcd"` matches both
 *    `"abc"` and `"bcd"` because the chain `[0,3]` has start-of-string + end-of-string;
 *    `"xabcdy"` matches neither).
 *  - **Distinct counting** — repeated occurrences of one keyword count once.
 *  - **Invisible-character-blind** — content and keywords are matched in [normalizeForMatch] form:
 *    every format / default-ignorable / non-whitespace control character removed ([visibleText]),
 *    then NFKC, then lowercased, so `"ka\u200Bsar"` matches `"kasar"`.
 *  - **Display-order-aware** — content with an explicit bidi control is also matched in display
 *    order, so letters reversed under a right-to-left override still match the word they show.
 *  - The caller's content is never changed, and [MatchResult] carries no offsets, so no span maps
 *    back to the original text.
 *
 * The matcher SHALL NOT mutate the keyword list.
 */
object KeywordMatcher {
    private val ID_LOCALE: Locale = Locale.forLanguageTag("id")

    private val EMPTY_RESULT = MatchResult(matchedKeywords = emptyList(), matchCount = 0)

    private const val COMBINING_ENCLOSING_KEYCAP = 0x20E3

    fun match(
        content: String,
        keywords: List<String>,
    ): MatchResult {
        if (content.isEmpty() || keywords.isEmpty()) return EMPTY_RESULT

        val loweredKeywords = keywords.map { normalizeForMatch(it) }

        val automaton = AhoCorasickAutomaton.build(loweredKeywords)
        if (automaton.isEmpty) return EMPTY_RESULT

        // LinkedHashSet preserves first-occurrence order while deduping by normalized keyword
        // string (so two keyword indices that normalize to the same string also dedupe).
        val emitted = LinkedHashSet<String>()
        matchInto(normalizeForMatch(content), automaton, loweredKeywords, emitted)
        // A bidi override displays its letters reversed, so "<RLO>rasak" shows as "kasar":
        // match the display order as well (the union counts each keyword once).
        if (content.any { isBidiControl(it) }) {
            matchInto(normalizeForMatch(displayOrder(content)), automaton, loweredKeywords, emitted)
        }
        if (emitted.isEmpty()) return EMPTY_RESULT
        return MatchResult(matchedKeywords = emitted.toList(), matchCount = emitted.size)
    }

    /**
     * The form content and keywords are compared in: [visibleText] first, so an invisible
     * character between a letter and its combining mark cannot block composition, then NFKC
     * (content normally arrives NFKC from `ContentLengthGuard` already; keyword entries may not),
     * then lowercased with the Indonesian locale. NFKC never outputs a character [visibleText]
     * removes. The admin wordlist editor stores entries in this form too.
     */
    fun normalizeForMatch(text: String): String = Normalizer.normalize(visibleText(text), Normalizer.Form.NFKC).lowercase(ID_LOCALE)

    private fun matchInto(
        loweredContent: String,
        automaton: AhoCorasickAutomaton,
        loweredKeywords: List<String>,
        emitted: LinkedHashSet<String>,
    ) {
        val rawMatches = collectRawMatches(loweredContent, automaton, loweredKeywords)
        if (rawMatches.isEmpty()) return

        // Sort by (startIdx, endIdx). Same startIdx is rare (would require two keywords
        // ending at the same content position with same length — only if the keywords are
        // duplicates, which we dedupe at the LinkedHashSet level downstream).
        rawMatches.sortWith(compareBy({ it.startIdx }, { it.endIdx }))

        assembleChainsAndEmit(loweredContent, rawMatches, loweredKeywords, emitted)
    }

    /** Explicit bidi embeddings, overrides and isolates (LRE..RLO, LRI..PDI). */
    private fun isBidiControl(c: Char): Boolean = c in '\u202A'..'\u202E' || c in '\u2066'..'\u2069'

    /**
     * [text] in display order per the Unicode Bidirectional Algorithm: runs reordered, right-to-left runs
     * reversed by user-perceived character (extended grapheme cluster), so a combining mark, a keycap or an
     * emoji sequence stays on its base the way it is drawn (#685; reversing UTF-16 units put the mark first).
     */
    private fun displayOrder(text: String): String {
        val bidi = Bidi(text, Bidi.DIRECTION_DEFAULT_LEFT_TO_RIGHT)
        if (bidi.isLeftToRight) return text
        val runCount = bidi.runCount
        val levels = ByteArray(runCount) { bidi.getRunLevel(it).toByte() }
        val runs =
            Array<Any>(runCount) {
                val run = text.substring(bidi.getRunStart(it), bidi.getRunLimit(it))
                if (bidi.getRunLevel(it) % 2 == 1) reverseGraphemes(run) else run
            }
        Bidi.reorderVisually(levels, 0, runs, 0, runCount)
        return runs.joinToString("")
    }

    private fun reverseGraphemes(run: String): String {
        val clusters = BreakIterator.getCharacterInstance()
        clusters.setText(run)
        val reversed = StringBuilder(run.length)
        var end = clusters.last()
        var start = clusters.previous()
        while (start != BreakIterator.DONE) {
            reversed.append(run, start, end)
            end = start
            start = clusters.previous()
        }
        return reversed.toString()
    }

    private fun collectRawMatches(
        loweredContent: String,
        automaton: AhoCorasickAutomaton,
        loweredKeywords: List<String>,
    ): MutableList<RawMatch> {
        val rawMatches = mutableListOf<RawMatch>()
        var node = AhoCorasickAutomaton.ROOT
        for (i in loweredContent.indices) {
            val c = loweredContent[i]
            // Follow failure links until a transition exists or we hit the root.
            while (node != AhoCorasickAutomaton.ROOT && automaton.transition(node, c) == AhoCorasickAutomaton.NO_TRANSITION) {
                node = automaton.failOf(node)
            }
            val next = automaton.transition(node, c)
            if (next != AhoCorasickAutomaton.NO_TRANSITION) {
                node = next
            }
            // Walk the output link chain to collect ALL keyword emissions ending at i
            // (including suffix-link emissions for shorter keywords nested inside longer ones).
            var u = node
            while (u != AhoCorasickAutomaton.ROOT) {
                val kwIdx = automaton.outputAt(u)
                if (kwIdx >= 0) {
                    val kw = loweredKeywords[kwIdx]
                    val startIdx = i - kw.length + 1
                    rawMatches.add(RawMatch(startIdx = startIdx, endIdx = i, keywordIdx = kwIdx))
                }
                u = automaton.outputLinkOf(u)
            }
        }
        return rawMatches
    }

    private fun assembleChainsAndEmit(
        loweredContent: String,
        rawMatches: List<RawMatch>,
        loweredKeywords: List<String>,
        emitted: LinkedHashSet<String>,
    ) {
        var chainStart = rawMatches[0].startIdx
        var chainMaxEnd = rawMatches[0].endIdx
        val chainBuffer = mutableListOf(rawMatches[0])
        for (idx in 1 until rawMatches.size) {
            val m = rawMatches[idx]
            // A new chain starts when the current match's startIdx leaves a gap (>1) past
            // the previous chain's max end. Adjacent (startIdx == maxEnd + 1) and
            // overlapping (startIdx <= maxEnd) keep the chain open.
            if (m.startIdx > chainMaxEnd + 1) {
                flushChain(loweredContent, chainStart, chainMaxEnd, chainBuffer, loweredKeywords, emitted)
                chainStart = m.startIdx
                chainMaxEnd = m.endIdx
                chainBuffer.clear()
                chainBuffer.add(m)
            } else {
                chainBuffer.add(m)
                if (m.endIdx > chainMaxEnd) chainMaxEnd = m.endIdx
            }
        }
        flushChain(loweredContent, chainStart, chainMaxEnd, chainBuffer, loweredKeywords, emitted)
    }

    private fun flushChain(
        loweredContent: String,
        chainStart: Int,
        chainMaxEnd: Int,
        chainBuffer: List<RawMatch>,
        loweredKeywords: List<String>,
        emitted: LinkedHashSet<String>,
    ) {
        val leftOk = leftBoundary(loweredContent, chainStart)
        val rightOk = rightBoundary(loweredContent, chainMaxEnd)
        if (!leftOk || !rightOk) return
        for (m in chainBuffer) {
            emitted.add(loweredKeywords[m.keywordIdx])
        }
    }

    /**
     * Whether the text before [start] ends a word. A combining mark extends the character before it
     * (UAX #29 rule WB4), so marks are skipped back to their base: a mark on a symbol, such as
     * `"´kasar"` (NFKC makes it a space plus U+0301) or a keycap emoji (`"#\u20E3kasar"`), still ends the
     * word, and marks alone back to start-of-string count as start-of-string. A keycap (U+20E3 on `0`-`9`,
     * `#` or `*`) ends the word: `"1\u20E3"` is drawn as one emoji, not as the digit 1.
     */
    private fun leftBoundary(
        content: String,
        start: Int,
    ): Boolean {
        var i = start
        while (i > 0) {
            val codePoint = Character.codePointBefore(content, i)
            i -= Character.charCount(codePoint)
            if (codePoint == COMBINING_ENCLOSING_KEYCAP && i > 0 && isKeycapBase(Character.codePointBefore(content, i))) return true
            if (!isMark(codePoint)) return isBoundary(codePoint)
        }
        return true
    }

    /**
     * Whether the text after [end] ends a word. No walk is needed here: a mark right after the keyword's
     * last letter extends that letter and continues the word. Two digits end the word although digits
     * are word characters: a keycap emoji's digit base (`"kasar1\u20E3"`), which is drawn inside the
     * emoji like `"#\u20E3"`, and a lone `2` right after a letter and followed by a boundary or
     * end-of-string, the Indonesian reduplication shorthand (`"kasar2"` = `"kasar-kasar"`; operator
     * decision 2026-12-14; NFKC makes `²` and a fullwidth `2` the ASCII `2` first). `"kasar22"`,
     * `"kasar123"` and a number like `"142"` (never `"14"` reduplicated) stay one word.
     */
    private fun rightBoundary(
        content: String,
        end: Int,
    ): Boolean {
        val next = end + 1
        if (next >= content.length) return true
        val codePoint = Character.codePointAt(content, next)
        if (isBoundary(codePoint)) return true
        val after = next + Character.charCount(codePoint)
        val reduplication =
            codePoint == '2'.code &&
                Character.isLetter(Character.codePointBefore(content, next)) &&
                (after >= content.length || isBoundary(Character.codePointAt(content, after)))
        if (reduplication) return true
        return isKeycapBase(codePoint) &&
            after < content.length &&
            Character.codePointAt(content, after) == COMBINING_ENCLOSING_KEYCAP
    }

    private fun isKeycapBase(codePoint: Int): Boolean = codePoint in '0'.code..'9'.code || codePoint == '#'.code || codePoint == '*'.code

    private fun isMark(codePoint: Int): Boolean =
        when (Character.getType(codePoint).toByte()) {
            Character.NON_SPACING_MARK, Character.ENCLOSING_MARK, Character.COMBINING_SPACING_MARK -> true
            else -> false
        }

    /**
     * `### Requirement: KeywordMatcher is a pure-Kotlin Aho-Corasick engine in :core:domain` §
     * "Word-boundary-aware" (#685): a word is letters (`L*`), digits / numbers (`N*`) and combining
     * marks (`M*`); every other code point ends it. Checked per code point, so a letter, digit or mark
     * outside the BMP (e.g. U+20000) continues the word; a lone surrogate half would read as a
     * boundary. Digits stay word characters, so `"500ml"` and `"kata123"` are single words; the
     * reduplication shorthand `"kata2"` is [rightBoundary]'s exception.
     */
    private fun isBoundary(codePoint: Int): Boolean =
        when (Character.getType(codePoint).toByte()) {
            Character.UPPERCASE_LETTER, Character.LOWERCASE_LETTER, Character.TITLECASE_LETTER,
            Character.MODIFIER_LETTER, Character.OTHER_LETTER,
            Character.DECIMAL_DIGIT_NUMBER, Character.LETTER_NUMBER, Character.OTHER_NUMBER,
            Character.NON_SPACING_MARK, Character.ENCLOSING_MARK, Character.COMBINING_SPACING_MARK,
            -> false
            else -> true
        }

    private data class RawMatch(val startIdx: Int, val endIdx: Int, val keywordIdx: Int)
}

/**
 * Aho-Corasick automaton internals. Sparse-trie representation: each node holds a
 * `Map<Char, Int>` of transitions to keep memory bounded for narrow alphabets
 * (Indonesian text + ASCII punctuation; ~30-100 distinct characters typically).
 *
 * Failure links + output links are precomputed via BFS during [build].
 */
private class AhoCorasickAutomaton(
    private val transitions: List<Map<Char, Int>>,
    private val fail: IntArray,
    private val output: IntArray,
    private val outputLink: IntArray,
) {
    val isEmpty: Boolean get() = transitions.size == 1

    fun transition(
        node: Int,
        c: Char,
    ): Int = transitions[node][c] ?: NO_TRANSITION

    fun failOf(node: Int): Int = fail[node]

    fun outputAt(node: Int): Int = output[node]

    fun outputLinkOf(node: Int): Int = outputLink[node]

    companion object {
        const val ROOT: Int = 0
        const val NO_TRANSITION: Int = -1

        fun build(keywords: List<String>): AhoCorasickAutomaton {
            val transitions: MutableList<MutableMap<Char, Int>> = mutableListOf(mutableMapOf())
            val outputBuilder: MutableList<Int> = mutableListOf(-1)
            // Insert each keyword into the trie. Blank keywords are skipped: an empty pattern
            // matches everything, and a whitespace one (e.g. an all-U+2800 entry, which
            // normalizes to a space) matches any gap between words.
            for ((kwIdx, kw) in keywords.withIndex()) {
                if (kw.isBlank()) continue
                var node = ROOT
                for (c in kw) {
                    val existing = transitions[node][c]
                    if (existing != null) {
                        node = existing
                    } else {
                        val newNode = transitions.size
                        transitions.add(mutableMapOf())
                        outputBuilder.add(-1)
                        transitions[node][c] = newNode
                        node = newNode
                    }
                }
                // First-write-wins: if two keywords map to the same trie path (e.g., duplicates
                // after lowercase folding), the first index is kept. The match-phase dedupes by
                // lowercased keyword string downstream so this only affects the index recorded.
                if (outputBuilder[node] == -1) {
                    outputBuilder[node] = kwIdx
                }
            }

            val n = transitions.size
            val fail = IntArray(n)
            val outputLink = IntArray(n)

            // BFS from depth-1 nodes to compute failure + outputLink in one pass.
            val queue: ArrayDeque<Int> = ArrayDeque()
            for ((_, child) in transitions[ROOT]) {
                fail[child] = ROOT
                outputLink[child] = if (outputBuilder[ROOT] >= 0) ROOT else 0
                queue.add(child)
            }
            while (queue.isNotEmpty()) {
                val u = queue.removeFirst()
                for ((c, v) in transitions[u]) {
                    var f = fail[u]
                    while (f != ROOT && transitions[f][c] == null) {
                        f = fail[f]
                    }
                    val candidate = transitions[f][c]
                    fail[v] = if (candidate != null && candidate != v) candidate else ROOT
                    val failV = fail[v]
                    outputLink[v] =
                        if (outputBuilder[failV] >= 0) {
                            failV
                        } else {
                            outputLink[failV]
                        }
                    queue.add(v)
                }
            }

            return AhoCorasickAutomaton(
                transitions = transitions,
                fail = fail,
                output = outputBuilder.toIntArray(),
                outputLink = outputLink,
            )
        }
    }
}
