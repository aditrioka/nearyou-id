# content-moderation-keyword-lists Specification

## Purpose

The `content-moderation-keyword-lists` capability is the foundational text-moderation gate every text-write path runs through before content reaches the database. It owns three tightly-coupled components: a pure-Kotlin Aho-Corasick `KeywordMatcher` in `:core:domain`, a `ModerationListLoader` with the canonical 4-tier fallback ladder (Redis 5-min cache → Firebase Remote Config Server template → repo-committed `*.default.txt` resource files → GCP Secret Manager last-resort), and a `TextModerator` orchestrator that combines them into a single `moderate(content): Verdict` entrypoint mapping to `Allow` / `Reject` (Layer 1 profanity blocklist, sync HTTP 4xx) / `Flag` (Layer 2 UU ITE wordlist, sync soft-flag → `moderation_queue` row).

This capability closes the Pre-Launch security-review §5 gap by making sure no user-supplied post / reply / chat-message content is persisted without first being keyword-matched against operator-curated wordlists. It establishes the matcher contract and observability surface (Sentry breadcrumbs that NEVER carry user content) that future Perspective API integration (Phase 2 §16) and Premium username customization (separate change) will both consume — both writers will reuse the same matcher engine and queue-writer pattern. Decision rules + threshold semantics are canonicalized at [`docs/06-Security-Privacy.md`](../../../docs/06-Security-Privacy.md); operational tuning happens via Firebase Remote Config without a backend redeploy.
## Requirements
### Requirement: `KeywordMatcher` is a pure-Kotlin Aho-Corasick engine in `:core:domain`

A pure-Kotlin Aho-Corasick `KeywordMatcher` SHALL live in `:core:domain` (no vendor dependencies, no I/O). The matcher SHALL expose a single function `match(content: String, keywords: List<String>): MatchResult` that returns:

```
data class MatchResult(
    val matchedKeywords: List<String>,  // distinct keywords that hit, in normalizeForMatch form; empty when no match
    val matchCount: Int                  // total distinct keyword hits (== matchedKeywords.size)
)
```

The matcher SHALL be:
- **Case-insensitive**: input content and keywords are lowercased (Locale-Indonesian where applicable) before comparison.
- **Word-boundary-aware**: a keyword's match SHALL be flanked on each side by start-of-string, end-of-string or a boundary character. A boundary character is any code point that is not a letter (`L*`), a digit or other number (`N*`) or a combining mark (`M*`): whitespace, all punctuation (including `-`, `_`, `'`, `"`, `/`, `#`, `@`) and all symbols (including emoji). Characters are classified per code point (so a letter outside the BMP, such as U+20000, continues the word rather than reading as two surrogate halves) and in the `normalizeForMatch` form (after NFKC). A combining mark belongs to the character before it: on the left edge the matcher looks past marks to their base, so a mark on a symbol still ends the word (`"´kasar"`, which NFKC makes a space plus U+0301, and the keycap emoji `"#️⃣kasar"`), and marks alone back to start-of-string count as start-of-string; a mark right after the keyword's last letter extends that letter and continues the word. A keycap emoji (U+20E3 on a base `0`–`9`, `#` or `*`, as in `"1️⃣"`) ends the word on either side, digit base included, because it is drawn as one emoji; U+20E3 on any other base is an ordinary combining mark. A keyword `"foo"` SHALL therefore match in `"hello foo bar"`, `"foo!"`, `"#foo"`, `"\"foo\""` and `"foo😡"`, but SHALL NOT match inside `"foobar"`, `"barfoo"` or `"foo23"` (a letter, digit or combining mark continues the word). Rationale (#685, operator decision 2026-12-14): a reader sees a keyword in quotes or next to an emoji, `#`, `@` or `/` as a separate word, and the earlier fixed set (`[.,!?;:()\[\]{}]` plus the hyphen) let such a keyword through. The accepted cost is that a handle, username or URL segment containing the keyword as a whole `_`- or `/`-separated part matches (`.` already was a boundary) (`@si_kasar`, `x_kasar`, `contoh.id/berita/kasar`). Digits stay word characters, so unit or code strings like `500ml` and `kasar123` are single words, with one exception: a lone `2` directly after a letter and followed by a boundary or end-of-string is the Indonesian reduplication shorthand (`kasar2` for `kasar-kasar`) and SHALL end the word, so `kasar2` matches the keyword `kasar` (operator decision 2026-12-14). Classification is after NFKC, so a superscript `²` or a fullwidth `２` counts as `2`. `kasar22`, `kasar2x` and `2kasar` stay single words, and so does a number ending in `2` (`142` does not match the keyword `14`). The hyphen stays a boundary, so `kata-kata` is two words. Every content type moderated through `TextModerator` (posts, replies, chat messages, post edits, profile text, usernames) inherits this.
- **Distinct-keyword counting**: a keyword that appears multiple times in the content counts once (the matcher returns *distinct keywords matched*, not total occurrences). Rationale: threshold semantics are over distinct list entries, not repetitions of one entry.
- **Invisible-character-blind**: content AND every keyword SHALL be compared in one normalized form (`KeywordMatcher.normalizeForMatch`): the matcher's working copy first has removed each Unicode format character (`\p{Cf}`: zero-width space U+200B, ZWNJ U+200C, ZWJ U+200D, bidi controls, BOM U+FEFF, soft hyphen U+00AD, …), each other `Default_Ignorable_Code_Point` (combining grapheme joiner, variation selectors, Hangul fillers, tag characters, …) and each control character that is not whitespace (`\p{Cc}` except tab, LF, VT, FF, CR and U+001C–U+001F, which stay word boundaries), then it is NFKC-normalized (content normally arrives NFKC from `ContentLengthGuard` already; keyword entries may not; removing first means an invisible character between a letter and its combining mark cannot block composition, and NFKC never outputs a removed character), then it is lowercased. A keyword split or flanked by such characters SHALL therefore match exactly like the plain keyword. ZWJ is removed too: #621 suggested keeping it in the working copy, but between letters it is as invisible as a zero-width space (`"ka\u200Dsar"` reads as `"kasar"`), and the `profile-edit` moderation copy already removed it; removing a ZWJ from an emoji sequence leaves the emoji themselves, so it cannot create a match. An invisible character is not a word boundary: removing it joins its neighbours the way the reader sees them. U+2800 BRAILLE PATTERN BLANK is the exception that is drawn: `visibleText` turns it into a space, so it separates words as a reader sees them (#691). A keyword with no visible character (blank after `visibleText`: only invisible characters, whitespace or U+2800) SHALL be skipped. The caller's content SHALL NOT be modified (stored text keeps its ZWJ for emoji sequences), and `MatchResult` carries no character offsets, so no match span maps back to the original text. The character set SHALL be defined once in `:core:domain` (`INVISIBLE_CHAR_CLASS` / `visibleText`), shared with `ContentLengthGuard` (every guarded key, profile text included), the report-note normalizer and the admin wordlist editor's entry normalization. Every content type moderated through `TextModerator` (posts, replies, chat messages, post edits, profile text, usernames) inherits this.
- **Display-order-aware**: when the content contains an explicit bidi control (embeddings, overrides and isolates, U+202A–U+202E and U+2066–U+2069), the matcher SHALL also match the content's display order (Unicode Bidirectional Algorithm via `java.text.Bidi`: runs reordered, right-to-left runs reversed by user-perceived character (extended grapheme cluster), so a combining mark, a keycap or an emoji sequence stays on its base as drawn), and the result SHALL be the union of both matches with each keyword counted once (a word whose logical and display forms are both list entries counts as two distinct keywords). Letters reversed under a right-to-left override, which are drawn as the keyword, therefore match it. Content without an explicit bidi control is matched in logical order only.
- **Allocation-free for the common no-match path**: when no keyword matches, the returned `matchedKeywords` is an empty immutable list (singleton), no per-call allocation beyond the `MatchResult` data instance.

The matcher SHALL NOT mutate the keyword list. Automaton-build cost is sub-millisecond for ~50 patterns; the matcher SHALL build a fresh automaton per call by default (no internal cache). If profiling at p99 shows the rebuild matters, a future change MAY introduce a per-call-site memoization layer; the current contract is "build per call, no caching" so test surface stays simple and the implementation is deterministic.

#### Scenario: Single match returns one element
- **WHEN** `KeywordMatcher.match("apa kabar dunia", listOf("kabar", "salam"))` is invoked
- **THEN** the result equals `MatchResult(matchedKeywords = listOf("kabar"), matchCount = 1)`

#### Scenario: Multiple distinct matches
- **WHEN** `KeywordMatcher.match("ini adalah teks yang penuh dengan kata-kata", listOf("ini", "yang", "kata"))` is invoked
- **THEN** the result's `matchedKeywords` contains exactly the elements `["ini", "yang", "kata"]` in the order they first appear in the content AND `matchCount == 3`

#### Scenario: Repeated occurrence of one keyword counts once
- **WHEN** `KeywordMatcher.match("foo bar foo baz foo", listOf("foo"))` is invoked
- **THEN** the result equals `MatchResult(matchedKeywords = listOf("foo"), matchCount = 1)` (distinct keywords, not occurrences)

#### Scenario: Word boundary respected — substring inside larger word does not match
- **WHEN** `KeywordMatcher.match("foobar barfoo foo", listOf("foo"))` is invoked
- **THEN** the result equals `MatchResult(matchedKeywords = listOf("foo"), matchCount = 1)` (the standalone `foo` matches; the embedded substrings do NOT match)

#### Scenario: A keyword next to a quote, symbol or emoji matches
- **WHEN** `KeywordMatcher.match(content, listOf("kasar"))` is invoked with each of `"kata \"kasar\" itu"`, `"\u201Ckasar\u201D"`, `"'kasar'"`, `"#kasar"`, `"@kasar"`, `"kasar/bodoh"`, `"cari?q=kasar&x=1"`, `"kasar😡"`, `"😡kasar"`, `"*kasar*"`, `"_kasar_"`, `"~kasar~"`, `"<kasar>"`, `"kasar+"`, `"´kasar"`, `"#️⃣kasar"`, `"1️⃣kasar"` and `"kasar1️⃣"`
- **THEN** each result equals `MatchResult(matchedKeywords = listOf("kasar"), matchCount = 1)`

#### Scenario: A handle, username or URL segment that is the keyword matches (accepted trade-off)
- **WHEN** `KeywordMatcher.match(content, listOf("kasar"))` is invoked with each of `"halo @si_kasar"`, `"x_kasar"`, `"kasar_banget"` and `"https://contoh.id/kasar"`
- **THEN** each result equals `MatchResult(matchedKeywords = listOf("kasar"), matchCount = 1)`: a post mentioning such a handle, or a username change to it, is moderated like the bare keyword

#### Scenario: A letter, digit or combining mark keeps the keyword inside a longer word
- **WHEN** `KeywordMatcher.match(content, listOf("kasar"))` is invoked with each of `"kasar123"`, `"kasar22"`, `"2kasar"`, `"kasarnya"`, `"sikasar"`, `"kasar\u0434"` (a Cyrillic letter), `"kasar\uD840\uDC00"` (U+20000, a letter outside the BMP) and `"x\u20DDkasar"` (a mark on a letter before the keyword)
- **THEN** each result equals `MatchResult(matchedKeywords = emptyList(), matchCount = 0)`

#### Scenario: The reduplication shorthand 2 ends a word
- **WHEN** `KeywordMatcher.match(content, listOf("kasar"))` is invoked with each of `"kasar2"`, `"ini kasar2 sekali"`, `"kasar2!"`, `"kasar2-kasar2"` and `"kasar²"`
- **THEN** each result equals `MatchResult(matchedKeywords = listOf("kasar"), matchCount = 1)`
- **AND** `KeywordMatcher.match("harga 142 ribu", listOf("14"))` equals `MatchResult(matchedKeywords = emptyList(), matchCount = 0)` (the `2` follows a digit, so `142` is one number)

#### Scenario: Hyphenated reduplication still splits into words
- **WHEN** `KeywordMatcher.match("kasar-kasar", listOf("kasar"))` is invoked
- **THEN** the result equals `MatchResult(matchedKeywords = listOf("kasar"), matchCount = 1)` (the hyphen is a boundary)

#### Scenario: Case-insensitive match
- **WHEN** `KeywordMatcher.match("APA KABAR", listOf("kabar"))` is invoked
- **THEN** the result equals `MatchResult(matchedKeywords = listOf("kabar"), matchCount = 1)`

#### Scenario: Empty keyword list returns no-match
- **WHEN** `KeywordMatcher.match("any text", emptyList())` is invoked
- **THEN** the result equals `MatchResult(matchedKeywords = emptyList(), matchCount = 0)`

#### Scenario: Empty content returns no-match
- **WHEN** `KeywordMatcher.match("", listOf("foo", "bar"))` is invoked
- **THEN** the result equals `MatchResult(matchedKeywords = emptyList(), matchCount = 0)`

#### Scenario: Punctuation and whitespace boundaries both match
- **WHEN** `KeywordMatcher.match("foo, bar! baz.", listOf("foo", "bar", "baz"))` is invoked
- **THEN** all three keywords are matched (boundaries: `,`, `!`, `.`, whitespace, start-of-string, end-of-string)

#### Scenario: Keyword equal to entire content matches
- **WHEN** `KeywordMatcher.match("foo", listOf("foo"))` is invoked
- **THEN** the result equals `MatchResult(matchedKeywords = listOf("foo"), matchCount = 1)` (start-of-string + end-of-string serve as the boundary on both sides)

#### Scenario: Overlapping keywords both match (Aho-Corasick suffix-link emission)
- **WHEN** `KeywordMatcher.match("abcd", listOf("abc", "bcd"))` is invoked
- **THEN** the result equals `MatchResult(matchedKeywords = listOf("abc", "bcd"), matchCount = 2)` — Aho-Corasick's suffix-link emission detects both patterns from a single content scan; first-occurrence ordering surfaces `"abc"` before `"bcd"`. Note: word-boundary semantics still apply per the existing scenario — `"abcd"` content has start-of-string before `"abc"` and end-of-string after `"bcd"`, both valid boundaries; if instead the content were `"xabcdy"`, neither would match (no word boundary on either side of either keyword)

#### Scenario: Indonesian non-ASCII content lowercased correctly
- **WHEN** `KeywordMatcher.match("halo Dünia", listOf("dünia"))` is invoked
- **THEN** the result equals `MatchResult(matchedKeywords = listOf("dünia"), matchCount = 1)` (the `"D"` lowercases to `"d"` AND the `"ü"` is preserved; Indonesian-locale lowercasing does not strip diacritics)

#### Scenario: A ZWSP-split keyword still matches
- **WHEN** `KeywordMatcher.match("ini ka\u200Bsar sekali", listOf("kasar"))` is invoked (a zero-width space U+200B inside the keyword)
- **THEN** the result equals `MatchResult(matchedKeywords = listOf("kasar"), matchCount = 1)`, the same as for `"ini kasar sekali"`; the same holds with ZWNJ U+200C, ZWJ U+200D (removed too, unlike #621's suggestion — see the bullet above), BOM U+FEFF or soft hyphen U+00AD in place of the zero-width space

#### Scenario: Invisible characters around a keyword do not hide its word boundary
- **WHEN** `KeywordMatcher.match("\u200Bkasar\u200B, \u202Ekasar\u202C!", listOf("kasar"))` is invoked
- **THEN** the result equals `MatchResult(matchedKeywords = listOf("kasar"), matchCount = 1)` (with the invisible characters removed, start-of-string, `,` and `!` are the boundaries)

#### Scenario: Invisible characters in a keyword entry are ignored
- **WHEN** `KeywordMatcher.match("ini kasar sekali", listOf("ka\u200Bsar"))` is invoked
- **THEN** the result equals `MatchResult(matchedKeywords = listOf("kasar"), matchCount = 1)`

#### Scenario: A keyword with no visible character is skipped
- **WHEN** `KeywordMatcher.match("hello\u200B world ! (", listOf("\u200B", "\u2800", " ", "world"))` is invoked
- **THEN** the result equals `MatchResult(matchedKeywords = listOf("world"), matchCount = 1)` (the empty pattern does not match everything)

#### Scenario: A keyword drawn through a right-to-left override still matches
- **WHEN** `KeywordMatcher.match("lihat \u202Erasak\u202C dong", listOf("kasar"))` is invoked (the reversed letters inside a right-to-left override are displayed as `"kasar"`)
- **THEN** the result equals `MatchResult(matchedKeywords = listOf("kasar"), matchCount = 1)`; natural right-to-left text without an explicit bidi control is matched in logical order only

#### Scenario: A control character inside a keyword is ignored
- **WHEN** `KeywordMatcher.match("ini ka\u0001sar", listOf("kasar"))` is invoked
- **THEN** the result equals `MatchResult(matchedKeywords = listOf("kasar"), matchCount = 1)`; a tab (`"ka\tsar"`) stays a word boundary and matches nothing

#### Scenario: An invisible character before a combining mark does not block composition
- **WHEN** `KeywordMatcher.match("ini du\u034F\u0308nia", listOf("dünia"))` is invoked (a combining grapheme joiner between `"u"` and the combining diaeresis U+0308)
- **THEN** the result equals `MatchResult(matchedKeywords = listOf("dünia"), matchCount = 1)` (the joiner is removed before NFKC, so `"u"` + U+0308 composes to `"ü"`)

#### Scenario: Fullwidth content or keyword entries match in NFKC form
- **WHEN** `KeywordMatcher.match` is invoked with the content `"ini kasar sekali"` and the keyword entry `"ｋａｓａｒ"` (fullwidth), or with fullwidth content and the plain entry
- **THEN** the result equals `MatchResult(matchedKeywords = listOf("kasar"), matchCount = 1)` in both cases

#### Scenario: A braille pattern blank separates words like a space
- **WHEN** `KeywordMatcher.match("kasar\u2800jelek", listOf("kasar"))` and `KeywordMatcher.match("ka\u2800sar", listOf("kasar"))` are invoked
- **THEN** the first equals `MatchResult(matchedKeywords = listOf("kasar"), matchCount = 1)` AND the second equals `MatchResult(matchedKeywords = emptyList(), matchCount = 0)` (U+2800 is drawn as an empty cell, so `"ka\u2800sar"` reads as two words)

#### Scenario: An emoji ZWJ sequence does not false-match
- **WHEN** `KeywordMatcher.match("ka👨\u200D👩\u200D👧sar", listOf("kasar"))` is invoked
- **THEN** the result equals `MatchResult(matchedKeywords = emptyList(), matchCount = 0)` (removing the joiners leaves the emoji, which still separate `"ka"` from `"sar"`)

### Requirement: `:core:domain` MUST NOT depend on a vendor Aho-Corasick library

The `KeywordMatcher` implementation SHALL be in-house pure Kotlin. `:core:domain`'s `build.gradle.kts` SHALL NOT add a dependency on any third-party Aho-Corasick library (e.g., `org.ahocorasick:ahocorasick`, `com.hankcs:hanlp`, etc.). Rationale: a single ~150-LOC implementation does not justify a third-party dependency that imports an indirect-deps surface.

#### Scenario: No vendor Aho-Corasick library on the `:core:domain` classpath
- **WHEN** `:core:domain`'s `dependencies { ... }` block in `build.gradle.kts` is inspected AND its resolved runtime classpath is enumerated
- **THEN** no artifact named `org.ahocorasick:*`, `com.hankcs:*`, or any other third-party Aho-Corasick package appears

### Requirement: `ModerationListLoader` resolves keyword lists via the canonical 4-tier fallback ladder

A `ModerationListLoader` SHALL live in `:backend:ktor` (under `id.nearyou.app.moderation`) and expose:

```
fun load(list: ModerationList): List<String>
```

where `ModerationList` is a sealed/enum type with at least the values `ProfanityList` and `UuIteList`.

The loader SHALL consult these tiers in strict order, falling through to the next tier on failure (network error, parse error, empty payload, missing resource, missing secret):

1. **Tier 1 — Redis 5-min cache.** Read JSON-serialized `List<String>` from key `{scope:mod_list}:{tier:profanity}` (or `{tier:uu_ite}`). Hit: return parsed list. Miss: proceed to Tier 2.
2. **Tier 2 — Firebase Remote Config.** Fetch parameter `moderation_profanity_list` (or `moderation_uu_ite_list`) as a string-array. On success: cache to Tier 1 with 5-min TTL via Lettuce `SETEX` and return. On network error / parse error / empty payload: emit `Sentry.warn("moderation_list_fallback", tier = "remote_config", to = "repo_file", list = "<...>", reason = "<...>")` and proceed to Tier 3.
3. **Tier 3 — Repo-committed resource file.** Read `backend/ktor/src/main/resources/moderation/profanity.default.txt` (or `uu_ite.default.txt`) line-by-line, trim whitespace, drop empty lines + comment lines (lines starting with `#`). On success: cache to Tier 1 with 5-min TTL and return. On missing resource: emit `Sentry.warn("moderation_list_fallback", tier = "repo_file", to = "secret_manager", list = "<...>")` and proceed to Tier 4.
4. **Tier 4 — Secret Manager.** Read slot value via `secretResolver.resolve("content-moderation-fallback-list")` (the bare slot name; `EnvVarSecretResolver` only maps it to the env var `CONTENT_MODERATION_FALLBACK_LIST`, and the deploy binds that env var to the env-namespaced slot via `--set-secrets` — no in-process prefixing — per the precedent at [`backend/ktor/.../Application.kt:386–388`](../../../../../backend/ktor/src/main/kotlin/id/nearyou/app/Application.kt) where `secrets.resolve("firebase-admin-sa")` is the canonical call shape and `secretKey(env, "firebase-admin-sa")` is computed only for the diagnostic log message). The resolver returns a JSON document with shape `{"profanity": [...], "uu_ite": [...]}`. On success: extract the relevant list, cache to Tier 1 with 5-min TTL, return. On unresolved/null: emit `Sentry.error("moderation_list_unavailable", list = "<...>", outcome = "fail_open")` and return `emptyList()`.

The loader SHALL emit at most ONE Sentry event per `load(list)` call (not per tier-miss); Sentry's built-in deduplication suppresses event floods during sustained outages.

The diagnostic log line emitted on Tier 4 failure SHALL include the env-aware slot name derived via `secretKey(env, "content-moderation-fallback-list")` so operators can immediately see whether `staging-content-moderation-fallback-list` or `content-moderation-fallback-list` was the missing slot — this matches the `Application.kt:391-393` precedent (`event=fcm_init_failed reason=missing_secret slot={} env={}`). Direct hardcoded slot-name reads (bypassing both the `SecretResolver` AND the `secretKey()` helper for diagnostic logging) are forbidden (review-enforced) per [`openspec/project.md`](../../project.md) § "Coding Conventions & CI Lint Rules" (enforced today by review plus the `SecretsTest` source scan that bans `resolve(secretKey(` in `backend/ktor/src/main`; no Detekt rule for secrets is shipped yet — the implementation MUST follow the convention regardless).

The Redis cache key SHALL match the pattern `{scope:mod_list}:{tier:<tier-name>}` exactly, where `<tier-name>` is `profanity` or `uu_ite` (kebab-case, no underscores in the value portion). The key SHALL include the hash-tag braces `{...}` for cluster-safe multi-key ops per `RedisHashTagRule`.

#### Scenario: Tier 1 cache hit short-circuits
- **GIVEN** Redis key `{scope:mod_list}:{tier:profanity}` holds the JSON `["a", "b", "c"]`
- **WHEN** `loader.load(ProfanityList)` is invoked
- **THEN** the result equals `["a", "b", "c"]` AND no Remote Config fetch, file read, or Secret Manager call is made AND no Sentry event is emitted

#### Scenario: Tier 1 cache miss, Tier 2 Remote Config success
- **GIVEN** Redis key `{scope:mod_list}:{tier:profanity}` does NOT exist AND Firebase Remote Config returns `moderation_profanity_list = ["a", "b"]`
- **WHEN** `loader.load(ProfanityList)` is invoked
- **THEN** the result equals `["a", "b"]` AND the Redis key is populated with TTL 300s AND no Sentry event is emitted

#### Scenario: Tier 2 Remote Config fails, Tier 3 repo file succeeds
- **GIVEN** Redis cache miss AND Firebase Remote Config returns a network error
- **WHEN** `loader.load(ProfanityList)` is invoked AND `backend/ktor/src/main/resources/moderation/profanity.default.txt` contains `"a\nb\n# comment\n\nc\n"`
- **THEN** the result equals `["a", "b", "c"]` AND exactly one Sentry WARN is emitted with `event = "moderation_list_fallback"`, `tier = "remote_config"`, `to = "repo_file"`, `list = "profanity"`

#### Scenario: Tier 2 returns empty list, Tier 3 repo file succeeds (empty is treated as failure)
- **GIVEN** Redis cache miss AND Firebase Remote Config returns `moderation_profanity_list = []` (empty array)
- **WHEN** `loader.load(ProfanityList)` is invoked AND the repo file contains `["a", "b"]`
- **THEN** the result equals `["a", "b"]` AND a Sentry WARN with `reason = "empty"` is emitted (empty payload from Remote Config is operator error or stale state; cascade to fallback)

#### Scenario: Tier 3 missing, Tier 4 Secret Manager succeeds
- **GIVEN** Redis cache miss AND Remote Config network error AND the repo resource file does not exist
- **WHEN** `loader.load(ProfanityList)` is invoked AND `secretResolver.resolve("content-moderation-fallback-list")` returns the JSON `{"profanity": ["a", "b"], "uu_ite": ["c"]}`
- **THEN** the result equals `["a", "b"]` AND a Sentry WARN with `tier = "repo_file"`, `to = "secret_manager"` is emitted

#### Scenario: All four tiers fail, return empty list and emit ERROR
- **GIVEN** Redis cache miss AND Remote Config network error AND no repo resource file AND `secretResolver.resolve(...)` returns `null`
- **WHEN** `loader.load(ProfanityList)` is invoked
- **THEN** the result equals `emptyList()` AND exactly one Sentry ERROR is emitted with `event = "moderation_list_unavailable"`, `list = "profanity"`, `outcome = "fail_open"`

#### Scenario: Tier 2 returns malformed payload, cascade to Tier 3
- **GIVEN** Redis cache miss AND Firebase Remote Config returns a value that fails JSON-array deserialization (e.g., the parameter holds the literal string `"not-an-array"` or `{"key": "value"}`)
- **WHEN** `loader.load(ProfanityList)` is invoked AND the repo file contains `["a", "b"]`
- **THEN** the result equals `["a", "b"]` AND exactly one Sentry WARN is emitted with `tier = "remote_config"`, `to = "repo_file"`, `reason = "parse"`

#### Scenario: Tier 3 file present but contains only comment / blank lines, cascade to Tier 4
- **GIVEN** Redis cache miss AND Remote Config returns a network error AND the repo resource file `profanity.default.txt` exists but contains ONLY comment lines (`# placeholder`) and blank lines (no parseable keyword lines remaining after the trim+drop step)
- **WHEN** `loader.load(ProfanityList)` is invoked AND `secretResolver.resolve(...)` returns the JSON `{"profanity": ["a", "b"], "uu_ite": ["c"]}`
- **THEN** the result equals `["a", "b"]` AND exactly one Sentry WARN is emitted with `tier = "repo_file"`, `to = "secret_manager"`, `reason = "empty"` (an empty post-parse list is treated as a Tier 3 failure analogous to Tier 2 empty payload — locks the repo-file integrity contract from `### Requirement: Repo-committed default fallback wordlists exist`)

#### Scenario: Tier 4 returns malformed JSON, cascade to empty list + ERROR
- **GIVEN** Redis cache miss AND Remote Config network error AND the repo resource file is missing AND `secretResolver.resolve("content-moderation-fallback-list")` returns the literal string `"not-a-json-document"`
- **WHEN** `loader.load(ProfanityList)` is invoked
- **THEN** the result equals `emptyList()` AND exactly one Sentry ERROR is emitted with `event = "moderation_list_unavailable"`, `list = "profanity"`, `outcome = "fail_open"` AND the `reason` tag (if present) is `"parse"`

#### Scenario: Tier 4 resolve call matches the established `SecretResolver` precedent
- **WHEN** the loader's Tier 4 call site is inspected statically
- **THEN** the call site SHALL be `secretResolver.resolve("content-moderation-fallback-list")` (bare slot name; the deploy binds the env-namespaced slot to its env var via `--set-secrets`, mirroring [`Application.kt:388`](../../../../../backend/ktor/src/main/kotlin/id/nearyou/app/Application.kt) `secrets.resolve("firebase-admin-sa")`) AND a `secretKey(env, "content-moderation-fallback-list")` computation SHALL be present for the diagnostic log emitted on Tier 4 failure (mirroring `Application.kt:386` `secretSlot = secretKey(ktorEnv, "firebase-admin-sa")` used at line 392 in the structured error log) — neither shape SHALL be a hardcoded `"staging-content-moderation-fallback-list"` literal

#### Scenario: Cache key uses canonical hash-tag format
- **WHEN** the loader writes to Redis after a successful Tier 2 / 3 / 4 resolution for the profanity list
- **THEN** the Redis key written equals exactly `"{scope:mod_list}:{tier:profanity}"` (matching the `RedisHashTagRule` Detekt expectation)

### Requirement: `ModerationMatchThresholdLoader` resolves the threshold via the same Remote Config + fallback path

A separate loader OR a sibling method on `ModerationListLoader` SHALL resolve the integer `moderation_match_threshold` from Firebase Remote Config (default value 3 when Remote Config is unreachable or returns a non-positive integer or returns a non-integer string). The 5-min Redis cache and Sentry-on-fallback contract apply equally; the cache key SHALL be `{scope:mod_list}:{tier:threshold}` (the `mod_list` scope namespace is reused across `tier:profanity` / `tier:uu_ite` / `tier:threshold` for cluster-safe `MGET`/`MULTI` operations on the same Redis hash slot — the threshold is treated as another moderation parameter colocated with the lists; the alternative `{scope:moderation}` scope was considered but `mod_list` keeps continuity with the lists' shape).

The threshold loader SHALL clamp the resolved value to `[1, 10000]`; values outside that range fall back to the default 3 (mirrors the oversized-flag clamp in `like-rate-limit` / `reply-rate-limit` precedents). The clamp SHALL apply on EVERY read, including Tier 1 (Redis cache) reads — a stale cached value from a prior bad Remote Config push (e.g., `0` or `999999`) MUST NOT propagate to the matcher. When the loader resolves to the default 3, it SHALL cache that default for the same 5 minutes, never the rejected value, so an unset, invalid or unreadable threshold does not reach Google for every moderated text. The default 3 aligns with Pre-Phase 1 §36 (`moderation_match_threshold` numeric parameter, default 3).

#### Scenario: Threshold default 3 when Remote Config unreachable
- **GIVEN** Redis cache miss for `{scope:mod_list}:{tier:threshold}` AND Firebase Remote Config returns a network error
- **WHEN** `loader.loadThreshold()` is invoked AND no repo fallback for the threshold exists
- **THEN** the result equals `3` AND a Sentry WARN with `tier = "remote_config"`, `to = "default_3"` is emitted

#### Scenario: Threshold clamped on out-of-range value
- **GIVEN** Firebase Remote Config returns `moderation_match_threshold = 0` (out of `[1, 10000]`)
- **WHEN** `loader.loadThreshold()` is invoked
- **THEN** the result equals `3` (default; out-of-range value is treated as failure) AND a Sentry WARN with `reason = "out_of_range"` is emitted

#### Scenario: The default is cached, the rejected value is not
- **GIVEN** Redis cache miss AND `moderation_match_threshold` is not set, or is out of range
- **WHEN** `loader.loadThreshold()` is invoked
- **THEN** the key `{scope:mod_list}:{tier:threshold}` holds `3`

#### Scenario: Threshold honored when within range
- **GIVEN** Firebase Remote Config returns `moderation_match_threshold = 5`
- **WHEN** `loader.loadThreshold()` is invoked
- **THEN** the result equals `5` (no clamp, no fallback)

#### Scenario: Threshold clamped on cached out-of-range value (cached-0 poisoning prevention)
- **GIVEN** Redis key `{scope:mod_list}:{tier:threshold}` holds the value `"0"` (a stale cached value from a prior bad Remote Config push that has since been corrected, but the cache TTL has not yet elapsed)
- **WHEN** `loader.loadThreshold()` is invoked
- **THEN** the result equals `3` (the default; the Tier 1 cache hit's `0` value is rejected by the same `[1, 10000]` clamp that applies to Tier 2 reads — a single bad Remote Config push CANNOT poison Layer 2 enforcement for the 5-min cache window)

#### Scenario: Threshold falls back to default on non-integer Remote Config value
- **GIVEN** Redis cache miss AND Firebase Remote Config returns `moderation_match_threshold = "abc"` (non-numeric string)
- **WHEN** `loader.loadThreshold()` is invoked
- **THEN** the result equals `3` (the default; the `RemoteConfigClient.fetchInt(...)` returns `null` for non-integer values, cascading to the next tier; if no further tier resolves, the default 3 is used) AND a Sentry WARN with `reason = "parse"` is emitted

### Requirement: `TextModerator.moderate(content)` orchestrates loader + matcher into a `Verdict`

A `TextModerator` SHALL live in `:backend:ktor` (under `id.nearyou.app.moderation`) and expose:

```
fun moderate(content: String): Verdict

sealed interface Verdict {
    data object Allow : Verdict
    data class Reject(val matchedKeywords: List<String>) : Verdict
    data class Flag(val matchedKeywords: List<String>) : Verdict
}
```

The orchestrator SHALL:
1. Load the profanity list via `loader.load(ProfanityList)`.
2. Run `KeywordMatcher.match(content, profanityList)`.
3. If `matchCount >= 1`, return `Verdict.Reject(matchedKeywords)` immediately (do NOT consult Layer 2).
4. Otherwise load the UU ITE list via `loader.load(UuIteList)` and the threshold via `loader.loadThreshold()`.
5. Run `KeywordMatcher.match(content, uuIteList)`.
6. If `matchCount >= threshold`, return `Verdict.Flag(matchedKeywords)`.
7. Otherwise return `Verdict.Allow`.

When BOTH lists return empty (full fail-open path per the loader's all-tier-fail behavior), the moderator SHALL return `Verdict.Allow` (treats empty list as "no possible matches"). The all-tier-fail Sentry ERROR is emitted by the loader, not the moderator; the moderator does not duplicate the alert.

The moderator SHALL be a Koin singleton instance — `TextModerator.moderate(...)` is invoked once per content-write request, and the underlying loader handles caching internally.

#### Scenario: Single profanity match short-circuits to Reject
- **GIVEN** profanity list `["badword"]` AND UU ITE list `["sara"]` AND threshold `3`
- **WHEN** `TextModerator.moderate("this contains badword somewhere")` is invoked
- **THEN** the result equals `Verdict.Reject(matchedKeywords = listOf("badword"))` AND the UU ITE list and threshold are NOT loaded (short-circuit)

#### Scenario: UU ITE single match below threshold returns Allow
- **GIVEN** profanity list `[]` AND UU ITE list `["sara1", "sara2", "sara3"]` AND threshold `3`
- **WHEN** `TextModerator.moderate("only one sara1 in this text")` is invoked
- **THEN** the result equals `Verdict.Allow` (matchCount = 1, threshold = 3, below threshold)

#### Scenario: UU ITE matches at threshold returns Flag
- **GIVEN** profanity list `[]` AND UU ITE list `["sara1", "sara2", "sara3", "sara4"]` AND threshold `3`
- **WHEN** `TextModerator.moderate("text with sara1 and sara2 and sara3")` is invoked
- **THEN** the result equals `Verdict.Flag(matchedKeywords = listOf("sara1", "sara2", "sara3"))` (matchCount = 3, ≥ threshold)

#### Scenario: UU ITE matches above threshold returns Flag
- **GIVEN** profanity list `[]` AND UU ITE list `["sara1", "sara2", "sara3", "sara4"]` AND threshold `3`
- **WHEN** `TextModerator.moderate("text with sara1 and sara2 and sara3 and sara4")` is invoked
- **THEN** the result equals `Verdict.Flag(matchedKeywords = listOf("sara1", "sara2", "sara3", "sara4"))` (matchCount = 4, > threshold)

#### Scenario: Both lists empty (fail-open) returns Allow
- **GIVEN** profanity list `[]` AND UU ITE list `[]` (loader returned empty for both — full fail-open path, ERROR already logged by loader)
- **WHEN** `TextModerator.moderate("any content here, including profane words")` is invoked
- **THEN** the result equals `Verdict.Allow` (no possible matches when both lists are empty)

#### Scenario: Profanity precedence — content matching both lists is Rejected (not Flagged)
- **GIVEN** profanity list `["badword"]` AND UU ITE list `["sara1", "sara2", "sara3"]` AND threshold `3` AND content `"this contains badword and sara1, sara2, sara3"`
- **WHEN** `TextModerator.moderate(content)` is invoked
- **THEN** the result equals `Verdict.Reject(matchedKeywords = listOf("badword"))` AND `loader.load(UuIteList)` was NOT called AND `loader.loadThreshold()` was NOT called (Layer 1 short-circuits before Layer 2 runs; UU ITE matches are not surfaced; verifiable via mock-spy call count on the loader)

### Requirement: `TextModerator` Sentry events do NOT carry user content

When `TextModerator.moderate(...)` produces a `Reject` or `Flag`, the orchestrator SHALL emit a Sentry breadcrumb-level event for ops auditability (the SHALL — not MAY — matches the test contract in `tasks.md` 6.6 which asserts the event fires; without emission the omission test cannot run). The event payload SHALL include:
- `event = "content_moderation_rejected"` (Reject) or `"content_moderation_flagged"` (Flag)
- `verdict_kind = "reject" | "flag"`
- `matched_keyword_count = <int>`

The event SHALL NOT include:
- The original `content` string (raw user input)
- The full `matchedKeywords` list (would leak which list entries triggered, useful for bypass-pattern reverse-engineering)
- Any user identifier (the calling handler may layer on a hashed `user.id` per the OTel forbidden-attributes contract from [`observability-otel-foundation/spec.md`](../../../specs/observability-otel-foundation/spec.md), but `TextModerator` itself does not consume the user identity)

The matched-keyword set MAY be shipped as a separate, sample-rate-limited DEBUG breadcrumb consumed only by ops review tooling — outside the Sentry surface this requirement governs.

#### Scenario: Reject Sentry event omits raw content
- **GIVEN** content `"sentinel-content-DO-NOT-LEAK badword"` produces `Verdict.Reject(matchedKeywords = listOf("badword"))`
- **WHEN** the Sentry event for the rejection is captured
- **THEN** the event payload does NOT contain the substring `"sentinel-content-DO-NOT-LEAK"` AND does NOT contain the matched keyword `"badword"` AND has `matched_keyword_count = 1`

#### Scenario: Flag Sentry event omits matched keyword list
- **GIVEN** content matches 3 UU ITE keywords (above threshold) AND produces `Verdict.Flag(matchedKeywords = listOf("k1", "k2", "k3"))`
- **WHEN** the Sentry event for the flag is captured
- **THEN** the event payload does NOT contain the literal strings `"k1"`, `"k2"`, or `"k3"` AND has `matched_keyword_count = 3`

### Requirement: Repo-committed default fallback wordlists exist

The repo SHALL ship the following resource files committed to source control:
- `backend/ktor/src/main/resources/moderation/profanity.default.txt`
- `backend/ktor/src/main/resources/moderation/uu_ite.default.txt`

Each file SHALL be UTF-8 plaintext, one keyword per line, supporting comment lines (`#` prefix) and blank lines. Each file SHALL contain at least one non-comment, non-blank line so Tier 3 fallback can succeed under boot-time integrity verification — initial content MAY be a placeholder sentinel that no genuine user input would match (e.g., `__seed_profanity_placeholder__`). Production wordlists are operator-managed via Firebase Remote Config; the repo files exist as fail-soft fallbacks, not as the operational list.

The files SHALL be addressable from the `:backend:ktor` JVM classpath via `/moderation/profanity.default.txt` (i.e., resources root, not Kotlin package layout).

#### Scenario: Both default resource files exist on the classpath
- **WHEN** the `:backend:ktor` JVM is booted AND `Thread.currentThread().contextClassLoader.getResource("/moderation/profanity.default.txt")` is invoked AND the same is invoked for `"/moderation/uu_ite.default.txt"`
- **THEN** both calls return non-null URLs

#### Scenario: Both files contain at least one non-comment line
- **GIVEN** both default resource files are read line-by-line AND empty/whitespace lines AND lines starting with `#` are dropped
- **THEN** the remaining line count is ≥ 1 for each file

### Requirement: Boot-time loader prime exercises Tier 3 fallback per list

On `Application.module()` startup, the loader SHALL invoke `load(ProfanityList)` AND `load(UuIteList)` exactly once each in a non-blocking coroutine. This boot-prime: (a) seeds the Redis cache with the canonical wordlists (so first-traffic requests do not pay the Tier 2 / 3 / 4 cascade cost), (b) verifies Tier 3 integrity at boot rather than at first user-content-write traffic — a missing or corrupt repo resource surfaces in Sentry pre-traffic instead of degrading the first user's submission. The boot-prime SHALL NOT block startup; if it fails entirely, the fail-open posture (per `### Requirement: TextModerator.moderate(content) orchestrates loader + matcher into a Verdict`) preserves availability and the Sentry events emitted by the loader's cascade are the operator-visible signal.

#### Scenario: Boot prime emits Sentry WARN if Tier 3 resource is missing
- **GIVEN** the repo resource `/moderation/profanity.default.txt` is absent at boot AND Remote Config is unreachable AND Secret Manager is reachable with a valid `content-moderation-fallback-list` value
- **WHEN** `Application.module()` boots AND the boot-prime coroutine completes
- **THEN** within 5s of boot, exactly one Sentry event is emitted with `event = "moderation_list_fallback"`, `tier = "repo_file"`, `to = "secret_manager"`, `list = "profanity"` AND startup completes (the boot-prime does not throw)

#### Scenario: Boot prime success does not emit Sentry events on the happy path
- **GIVEN** Tier 1 cache miss AND Tier 2 Remote Config returns valid lists for both profanity and UU ITE
- **WHEN** `Application.module()` boots AND the boot-prime coroutine completes
- **THEN** within 5s of boot, the Redis cache holds populated keys for both `{scope:mod_list}:{tier:profanity}` and `{scope:mod_list}:{tier:uu_ite}` AND zero Sentry events are emitted by the loader (Tier 2 success is not a fallback)

### Requirement: Tier-fallback Sentry events emit at most once per `load(list)` call

A single `loader.load(list)` invocation that cascades through multiple tiers SHALL emit at most one Sentry event (the most-severe one in the cascade — typically the highest-tier WARN or the all-tier ERROR). Repeated tier-misses within the SAME `load(list)` call SHALL NOT each emit their own Sentry event; only the cumulative outcome is reported. This prevents Sentry-event flooding during sustained Remote Config outages where every `moderate()` call would otherwise produce 3+ events.

Sentry's built-in event deduplication MAY further suppress repeated events of the same `(event, tier, list)` key across calls; the in-call rate limit is the spec contract, the cross-call dedup is best-effort.

#### Scenario: Cascade through 3 tiers emits exactly 1 Sentry event
- **GIVEN** Redis miss → Remote Config network error → repo file missing → Secret Manager success
- **WHEN** `loader.load(ProfanityList)` is invoked
- **THEN** exactly ONE Sentry event is emitted (the latest cascade transition: `tier = "repo_file"`, `to = "secret_manager"`) — NOT one event for each cascade step

#### Scenario: Full-fallthrough cascade emits exactly 1 ERROR event
- **GIVEN** Redis miss → Remote Config error → repo file missing → Secret Manager null
- **WHEN** `loader.load(ProfanityList)` is invoked
- **THEN** exactly ONE Sentry ERROR event is emitted (the all-tier-fail condition) AND no intermediate WARN events are emitted (the ERROR supersedes the cumulative WARN trail)

### Requirement: `:infra:remote-config` is the sole owner of the Firebase Remote Config Admin SDK

A new Gradle module `:infra:remote-config` SHALL be created under `infra/remote-config/` (alongside `:infra:fcm`, `:infra:oidc`, `:infra:otel`, `:infra:redis`, `:infra:supabase`). All `import com.google.firebase.remoteconfig.*` AND all Firebase Admin SDK Remote Config Java types SHALL live entirely inside `:infra:remote-config`.

`:backend:ktor` SHALL depend on `:infra:remote-config` and SHALL NOT carry any direct `com.google.firebase.*` import in its source files. Business modules (`:core:domain`, `:core:data`, `:shared:*`) SHALL NOT depend on `:infra:remote-config` — they remain pure-Kotlin / interface-only.

The new module SHALL initialize its OWN named FirebaseApp (e.g., `"nearyou-rc"`) reading the service-account JSON via `secretResolver.resolve("firebase-admin-sa")` (bare slot name, mirroring the [`Application.kt:388`](../../../../../backend/ktor/src/main/kotlin/id/nearyou/app/Application.kt) precedent), with `secretKey(env, "firebase-admin-sa")` computed for the diagnostic startup log only. This is the same secret slot already consumed by `:infra:fcm`'s `FirebaseAdminInit`, but a separate FirebaseApp instance — keeps the modules cleanly independent without an `:infra:remote-config` → `:infra:fcm` dependency edge. The named-FirebaseApp pattern mirrors `FirebaseAdminInit`'s `"nearyou-default"` pattern.

The module SHALL expose ONLY the `RemoteConfigClient` public interface + a Koin-bindable implementation. The Firebase Admin SDK types (`FirebaseRemoteConfig`, `Template`, `Parameter`, etc.) SHALL NOT leak into the public interface — `RemoteConfigClient` returns plain Kotlin types (`Map<String, String>` for parameters, `List<String>` for parsed string-arrays, `Int` for parsed numbers).

#### Scenario: Module exists at the canonical path with the canonical name
- **WHEN** the project structure is inspected
- **THEN** `infra/remote-config/build.gradle.kts` exists AND the module is included in `settings.gradle.kts` as `:infra:remote-config`

#### Scenario: `:backend:ktor` depends on `:infra:remote-config`
- **WHEN** `:backend:ktor`'s `build.gradle.kts` `dependencies { ... }` block is inspected
- **THEN** `implementation(project(":infra:remote-config"))` (or equivalent) appears in the declarations

#### Scenario: `:core:domain` source files contain no Firebase import
- **WHEN** the source files of `:core:domain` are scanned for `import com.google.firebase`
- **THEN** zero matches are found

#### Scenario: `:backend:ktor` source files contain no Firebase Remote Config import
- **WHEN** the source files of `:backend:ktor` are scanned for `import com.google.firebase.remoteconfig`
- **THEN** zero matches are found (the `RemoteConfigClient` symbol imported into `:backend:ktor` is from `:infra:remote-config`, not from the Firebase Admin SDK directly)

#### Scenario: `RemoteConfigClient` interface returns plain Kotlin types, not Firebase SDK types
- **WHEN** the public interface declaration of `RemoteConfigClient` in `:infra:remote-config` is inspected
- **THEN** every public function's return type is a Kotlin standard-library type (`String`, `Int`, `Long`, `List<String>`, `Map<String, ...>`, `Boolean`, or null variants thereof) — no `Template`, `Parameter`, `ParameterValue`, or any other `com.google.firebase.remoteconfig.*` type appears in the public surface

#### Scenario: `:infra:remote-config` initializes a named FirebaseApp distinct from `:infra:fcm`'s
- **WHEN** the `RemoteConfigClient` implementation is initialized
- **THEN** the FirebaseApp instance bound to it has a `name` value distinct from `"nearyou-default"` (the name owned by `:infra:fcm`'s `FirebaseAdminInit`)

#### Scenario: `:infra:remote-config` resolves the service-account secret via the precedent call shape
- **WHEN** the module's FirebaseApp initialization call site is inspected statically
- **THEN** the service-account JSON is sourced via `secretResolver.resolve("firebase-admin-sa")` (bare slot name, mirroring [`Application.kt:388`](../../../../../backend/ktor/src/main/kotlin/id/nearyou/app/Application.kt)) AND a `secretKey(env, "firebase-admin-sa")` computation is present for the diagnostic startup log line (mirroring `Application.kt:386` and used at line 392 — `event=...init_failed reason=missing_secret slot={} env={}`) AND no hardcoded `"staging-firebase-admin-sa"` literal appears

### Requirement: User-facing rejection message is in Bahasa Indonesia, omits matched keywords

When a write-path handler maps a `Verdict.Reject` to an HTTP 4xx response, the response body SHALL include `code = "content_moderated_profanity"` and a Bahasa Indonesia user-facing `message` field. The matched keyword list from the verdict SHALL NOT appear in the response (would tip off bypass attempts). Initial canonical message:

> `"Konten ini mengandung kata yang tidak diperbolehkan. Silakan ubah dan coba lagi."`

Other 4xx envelope fields (request ID, timestamp, etc.) follow the existing error envelope pattern from [`openspec/specs/post-creation/spec.md`](../../specs/post-creation/spec.md) `### Requirement: Error envelope matches existing auth routes`.

#### Scenario: Reject response carries the canonical code and Bahasa Indonesia message
- **GIVEN** a write-path handler that received `Verdict.Reject(matchedKeywords = listOf("badword"))`
- **WHEN** the handler maps the Reject to an HTTP response
- **THEN** the response status is 400 AND the response body's `error.code` is `"content_moderated_profanity"` AND the response body's `error.message` is `"Konten ini mengandung kata yang tidak diperbolehkan. Silakan ubah dan coba lagi."` AND the response body does NOT contain the literal `"badword"`

#### Scenario: Reject response does not include matched keywords list
- **GIVEN** content matched 3 distinct profanity keywords AND a `Verdict.Reject(matchedKeywords = listOf("k1", "k2", "k3"))` was produced
- **WHEN** the response body is captured AND scanned for the literal strings `"k1"`, `"k2"`, `"k3"`
- **THEN** none of the literals appear

### Requirement: `TextModerator` integration is invoked AFTER existing length and rate-limit gates, BEFORE INSERT

Every write-path handler that wires `TextModerator.moderate(...)` SHALL run the moderator AFTER existing length validation, rate-limit check, and (where applicable) block check, AND BEFORE the content INSERT. The exact order is:

1. Authentication / authorization
2. Per-endpoint rate limit (existing where applicable)
3. Block check (existing where applicable: chat send)
4. Content length guard (post 280 / reply 280 / chat 2000)
5. **`TextModerator.moderate(content)`** ← Layer 1 + Layer 2 (synchronous)
6. INSERT into the relevant table
7. **`layer3DispatcherScope.dispatch(coroutineContext) { layer3Moderator.moderate(targetType, newRowId, content) }`** ← Layer 3 (asynchronous, fire-and-forget) — applies to `posts` and `post_replies` per the [`text-moderation-perspective-api-layer`](../../../specs/text-moderation-perspective-api-layer/spec.md) capability; does NOT apply to chat as of this change (see that capability's design Open Question 1 for the chat deferral rationale)
8. (chat path only) broadcast publish via `ChatRealtimeClient`

This ordering ensures: cheap deterministic checks (length, rate limit, block) reject malformed/abusive requests before invoking the moderator (which has Redis/Remote Config network surface); the moderator runs against already-length-validated content (no content too long to fingerprint); content is moderated before becoming visible.

For `Verdict.Flag`, the `moderation_queue` row SHALL be written in the same SQL transaction as the content INSERT, with `ON CONFLICT (target_type, target_id, trigger) DO NOTHING` for idempotency (per existing [`moderation-queue/spec.md`](../../specs/moderation-queue/spec.md) UNIQUE constraint).

**Layer 3 boundary:** Layer 3 (asynchronous toxicity classifier — OpenAI Moderation today, vendor-neutral interface) runs AFTER the synchronous INSERT in a separate async dispatcher (the `Layer3DispatcherScope`). Layer 3 is NOT part of the synchronous `Verdict` produced by `TextModerator.moderate(content)`. The synchronous moderator returns `Allow` / `Reject` / `Flag`; the asynchronous Layer 3 produces a separate `Outcome` (`NoAction` / `FlagOnly` / `AutoHide`) per the [`text-moderation-perspective-api-layer`](../../../specs/text-moderation-perspective-api-layer/spec.md) capability. The two surfaces have different lifetimes (synchronous request vs fire-and-forget coroutine), different transaction boundaries (Layer 1+2 share the request transaction; Layer 3 owns its own transaction), and different failure semantics (Layer 1+2 throw or return Allow on loader failure; Layer 3 always fails open via `Outcome.NoAction`).

**Defense-in-depth enforcement.** This call-order contract is enforced by TWO complementary layers:

1. **Test-time** (existing): three static-source-scan integration tests at [`PostCreationModerationIntegrationTest.kt:477`](../../../../../backend/ktor/src/test/kotlin/id/nearyou/app/post/PostCreationModerationIntegrationTest.kt) (`"POST /api/v1/posts handler source: length guard → moderator → INSERT call order"`), [`PostRepliesModerationIntegrationTest.kt:406`](../../../../../backend/ktor/src/test/kotlin/id/nearyou/app/engagement/PostRepliesModerationIntegrationTest.kt) (`"ReplyService.post: visibility resolution → moderator → INSERT → notification emit call order"`), and [`ChatModerationIntegrationTest.kt:442`](../../../../../backend/ktor/src/test/kotlin/id/nearyou/app/chat/ChatModerationIntegrationTest.kt) (`"ChatRepository.sendMessage: block check → preInsertHookInTx → INSERT call order"`).

2. **Compile-time** (added by the `ContentWriteRequiresModerationRule` requirement above): a Detekt rule that fires on candidate content-write call sites when the enclosing function does NOT also invoke `TextModerator.moderate(...)` BEFORE the write call. The rule's allowlist mechanism (`@AllowContentWriteWithoutModeration("<reason>")` annotation with reasons `tombstone` / `admin_redaction` / `seed` / `embedded_snapshot` / `service_layer_moderated`) provides documented bypass for legitimate carve-outs. **Effective coverage scope** (extended 2026-06-11): the rule fires on Kotlin sources scanned by the project Detekt invocation — `:backend:ktor`'s `src/main/kotlin` (per `nearyou.ktor.gradle.kts`) AND the `:infra:*` / `:core:*` JVM modules (per the `nearyou.detekt` convention plugin + `config/detekt/invariants.yml`). Repository-layer SQL INSERTs in `:infra:supabase` (`JdbcPostRepository.kt`, `JdbcPostReplyRepository.kt`) ARE now scanned; as structurally-moderation-free sinks they carry `@AllowContentWriteWithoutModeration("service_layer_moderated")`, and the 3 integration tests remain the end-to-end call-order defence.

The two layers are independent — neither replaces the other. Compile-time enforcement provides faster developer feedback (IDE squiggles) and catches regressions in `:backend:ktor`-scoped service-layer call sites; test-time enforcement provides end-to-end behavioural assertion (HTTP handler → moderator → INSERT) across all 3 paths regardless of source-set scope.

#### Scenario: Moderator runs after length guard, before INSERT
- **WHEN** a write-path handler is statically analyzed for the call order of `contentLengthGuard`, `TextModerator.moderate`, and the canonical INSERT call
- **THEN** the call order is exactly: `contentLengthGuard` → `TextModerator.moderate` → `INSERT` (no INSERT before moderate; no moderate before length guard)

#### Scenario: Flag verdict writes moderation_queue row in the same transaction as INSERT
- **WHEN** `Verdict.Flag` is produced AND the handler proceeds to INSERT
- **THEN** the SQL transaction emits both the content INSERT (e.g., `INSERT INTO posts ...`) AND the `INSERT INTO moderation_queue (target_type, target_id, trigger, ...) VALUES (...) ON CONFLICT DO NOTHING` AND a single COMMIT (atomicity)

#### Scenario: Flag with idempotent retry does not double-write moderation_queue
- **GIVEN** a `Verdict.Flag` writes a `moderation_queue` row with `(target_type, target_id, trigger) = ('post', U, 'uu_ite_keyword_match')` AND a retry of the same content+target produces another `Verdict.Flag`
- **WHEN** the second handler attempts the INSERT
- **THEN** the `ON CONFLICT (target_type, target_id, trigger) DO NOTHING` clause suppresses the duplicate AND the queue contains exactly one row for that target+trigger

#### Scenario: Concurrent Flag inserts collapse to one queue row
- **GIVEN** two concurrent transactions T1 and T2 each produce a `Verdict.Flag` for the same target tuple `(target_type='post', target_id=P, trigger='uu_ite_keyword_match')` (e.g., a retry race where both clients submit the same content nearly simultaneously, both pass auth + length + moderation, both reach the INSERT step)
- **WHEN** both transactions execute `INSERT INTO moderation_queue ... ON CONFLICT (target_type, target_id, trigger) DO NOTHING` AND both COMMIT
- **THEN** exactly one `moderation_queue` row exists for the tuple AND neither transaction surfaces a unique-violation error to its caller (mirrors the existing `moderation-queue` capability's idempotency guarantee on the auto-hide-3-reports writer; the Layer 2 writer this change introduces has the same semantics)

#### Scenario: Layer 3 dispatch fires AFTER the INSERT commit (post path)
- **WHEN** the `POST /api/v1/posts` handler runs AND `TextModerator.moderate(content)` returns `Verdict.Allow` AND the INSERT into `posts` commits successfully
- **THEN** within the handler scope, `layer3DispatcherScope.dispatch(coroutineContext) { layer3Moderator.moderate(POST, <new post id>, content) }` is invoked exactly once AFTER the INSERT commit AND BEFORE the response is sent (Layer 3 runs in a fire-and-forget coroutine; the response is not blocked on the vendor)

#### Scenario: Layer 3 dispatch fires AFTER the INSERT commit (reply path)
- **WHEN** the `POST /api/v1/posts/{post_id}/replies` handler runs AND `TextModerator.moderate(content)` returns `Verdict.Allow` AND the INSERT into `post_replies` commits successfully
- **THEN** within the handler scope, `layer3DispatcherScope.dispatch(coroutineContext) { layer3Moderator.moderate(REPLY, <new reply id>, content) }` is invoked exactly once AFTER the INSERT commit AND BEFORE the response is sent

#### Scenario: Layer 1 reject prevents Layer 3 dispatch
- **WHEN** `TextModerator.moderate(content)` returns `Verdict.Reject(matchedKeywords = listOf("badword"))` AND the handler returns HTTP 400
- **THEN** `layer3DispatcherScope.dispatch(coroutineContext) { ... }` is NOT invoked (no row was INSERTed; no target exists to moderate; the handler short-circuits before reaching the dispatch call site — verifiable via mock-spy call count on the dispatcher scope)

#### Scenario: Layer 2 flag still triggers Layer 3 dispatch
- **WHEN** `TextModerator.moderate(content)` returns `Verdict.Flag(matchedKeywords = listOf("sara1", "sara2", "sara3"))` (Layer 2 writes a queue row with `trigger = 'uu_ite_keyword_match'`) AND the INSERT commits successfully
- **THEN** `layer3DispatcherScope.dispatch(coroutineContext) { ... }` IS invoked AFTER the INSERT commit (Layer 3 runs independently of Layer 2's outcome — both can fire on the same row, producing two queue rows with distinct triggers per [`docs/05-Implementation.md:545`](../../../../../docs/05-Implementation.md))

#### Scenario: Chat path does NOT invoke Layer 3 dispatch (as of this change)
- **WHEN** `POST /api/v1/chat/{conversation_id}/messages` runs AND `TextModerator.moderate(content)` returns `Verdict.Allow` AND the INSERT into `chat_messages` commits successfully
- **THEN** `layer3DispatcherScope.dispatch(coroutineContext) { ... }` is NOT invoked (chat-message Layer 3 is explicitly deferred per the `text-moderation-perspective-api-layer` capability design Open Question 1; chat ships Layer 1+2 only as of this change)

#### Scenario: Compile-time rule fires on new content-write surface without preceding moderate
- **WHEN** a future contributor adds a new content-write function (e.g., a Phase 4 admin chat-redaction handler that updates `chat_messages.content`, or a future post-edit handler that updates `posts.content`) AND the function does NOT invoke `TextModerator.moderate(content)` BEFORE the write AND the function does NOT carry the `@AllowContentWriteWithoutModeration("<reason>")` annotation
- **THEN** the `./gradlew detekt` run fails with a `ContentWriteRequiresModerationRule` finding on the write call site (the compile-time defence catches the regression at IDE-feedback latency, before the existing 3 test-time integration tests would surface it AND before any new write path slips through their path-specific scans)

### Requirement: `ContentWriteRequiresModerationRule` fences content-write call sites without preceding `TextModerator.moderate`

The `:lint:detekt-rules` module SHALL ship a Detekt `Rule` named `ContentWriteRequiresModerationRule` that fires on candidate content-write `KtCallExpression`s when the enclosing function does NOT also invoke `TextModerator.moderate(...)` BEFORE the write call. This is the compile-time complement to the existing test-time enforcement at [`PostCreationModerationIntegrationTest.kt:477`](../../../../../../backend/ktor/src/test/kotlin/id/nearyou/app/post/PostCreationModerationIntegrationTest.kt), [`PostRepliesModerationIntegrationTest.kt:406`](../../../../../../backend/ktor/src/test/kotlin/id/nearyou/app/engagement/PostRepliesModerationIntegrationTest.kt), and [`ChatModerationIntegrationTest.kt:442`](../../../../../../backend/ktor/src/test/kotlin/id/nearyou/app/chat/ChatModerationIntegrationTest.kt).

**Candidate content-write surfaces** (the rule's match set):

1. **SQL-string-literal pattern**: any `KtStringTemplateExpression` whose flat content matches the regex `(?i)\bINSERT\s+INTO\s+(posts|post_replies|chat_messages)\b[^)]*\bcontent\b`. Covers raw JDBC INSERT call sites at the Repository layer.
2. **Repository-method pattern**: `KtCallExpression`s whose callee short-name + receiver-expression text matches one of the verified canonical write-method shapes (production-source-verified at proposal time):
   - `posts.create(conn, ...)` — receiver `posts` (the `PostRepository` constructor-injected parameter name in [`CreatePostService.kt:41,97`](../../../../../backend/ktor/src/main/kotlin/id/nearyou/app/post/CreatePostService.kt))
   - `replies.insertInTx(conn, ...)` — receiver `replies` (the `PostReplyRepository` constructor-injected parameter name in [`ReplyService.kt:66,155`](../../../../../backend/ktor/src/main/kotlin/id/nearyou/app/engagement/ReplyService.kt))
   - `repository.sendMessage(conversationId, senderId, content, ...)` — receiver `repository` (the `ChatRepository` constructor-injected parameter name in [`ChatService.kt:69,256`](../../../../../backend/ktor/src/main/kotlin/id/nearyou/app/chat/ChatService.kt))

   These receiver names are intentionally generic (Kotlin idiom for constructor-injected dependencies). The match-set MUST be exact text — matching just the short-name (`create`/`insertInTx`/`sendMessage`) without the receiver-text gate would produce false positives on unrelated classes. Future additions to the match-set go through the spec amendment process.

**Detection mechanism**: PSI walk for `TextModerator.moderate` ancestry within the enclosing function. The rule visits each candidate write-call expression, walks UP the PSI tree to the enclosing `KtNamedFunction` or `KtFunctionLiteral`, then walks DOWN the function body searching for any `KtCallExpression` whose callee short-name is `moderate` AND whose receiver context matches `TextModerator`. If such a call is found AND its source position PSI-precedes the write call, the rule passes; otherwise it fires on the write call's PSI element.

**Annotation-bypass**: a function annotated with `@AllowContentWriteWithoutModeration("<reason>")` (where `<reason>` is non-blank and one of `tombstone` / `admin_redaction` / `seed` / `embedded_snapshot` / `service_layer_moderated` — the last two added 2026-06-11: `embedded_snapshot` for writes copying ALREADY-MODERATED content verbatim with `content` itself NULL, `service_layer_moderated` for repository-layer INSERT sinks whose `moderate()` call lives at the service call site per docs/11 layering) SHALL pass the rule. Empty-string reasons MUST fail the rule (mirror `RateLimitTtlRule`'s `@AllowDailyTtlOverride` enforcement). Reasons not in the enumerated set MUST fail the rule with an error message naming the allowed reasons. The annotation lives alongside the existing `@AllowDailyTtlOverride` / `@AllowRawRedisKey` / `@AllowForbiddenSpanAttribute` annotations (the canonical 3 in-project bypass annotations as of this change — verified by `grep -rn "AllowDailyTtlOverride\|AllowRawRedisKey\|AllowForbiddenSpanAttribute" core/ lint/`).

**Path + package-FQN allowlist**: the rule SHALL short-circuit (return early without firing) on any `KtFile` whose:
- `virtualFilePath` contains the substring `/src/test/` (path-based test-source allowlist), OR
- `packageFqName` equals `id.nearyou.test.fixtures` OR begins with `id.nearyou.test.fixtures.` (package-FQN fallback covering Detekt-test-harness synthetic files whose `virtualFilePath` is null).

This dual-allowlist pattern mirrors the canonical 3-rule precedent: [`RedisHashTagRule.kt:115-120`](../../../../../lint/detekt-rules/src/main/kotlin/id/nearyou/lint/detekt/RedisHashTagRule.kt), [`RateLimitTtlRule.kt:92-100`](../../../../../lint/detekt-rules/src/main/kotlin/id/nearyou/lint/detekt/RateLimitTtlRule.kt), [`BlockExclusionJoinRule.kt:176-186`](../../../../../lint/detekt-rules/src/main/kotlin/id/nearyou/lint/detekt/BlockExclusionJoinRule.kt). All three use `id.nearyou.test.fixtures.*` as the FQN fallback.

The rule SHALL be registered in `lint/detekt-rules/src/main/kotlin/id/nearyou/lint/detekt/NearYouRuleSetProvider.kt` AND listed with `active: true` in every project Detekt config that runs the ruleset (`backend/ktor/config/detekt/detekt.yml`, `config/detekt/invariants.yml`). The original "default-active pattern" claim here was WRONG — detekt 1.23 treats a rule absent from a provided config as INACTIVE (`valueOrDefault(ACTIVE_KEY, false)`); rules default to active only under `Config.empty`, i.e. in `:lint:detekt-rules`' own unit tests. That asymmetry left 7 of 10 rules (including this one) dormant in every project Detekt run until the 2026-06-11 backend review activated them; `DetektConfigActivationTest` now pins every provider rule against both config files.

**Effective coverage scope**: the rule's effective enforcement scope MATCHES the project Detekt source-set configuration. Since 2026-06-11 that scope is `:backend:ktor`'s `src/main/kotlin` (per `nearyou.ktor.gradle.kts`) PLUS the `:infra:*` and `:core:*` JVM modules' `src/main/kotlin` (per the `nearyou.detekt` convention plugin). The original `:backend:ktor`-only profile below is retained as the historical record of the asymmetry that motivated the extension:

- **`chat_messages`**: arm (a) SQL-literal regex catches the inlined INSERTs at [`ChatRepository.kt:529, 727`](../../../../../backend/ktor/src/main/kotlin/id/nearyou/app/chat/ChatRepository.kt) (which lives in `:backend:ktor` per the chat package's in-tree Repository placement); arm (b) catches the `repository.sendMessage(...)` call site at `ChatService.kt:256`. Both arms cover the chat path.
- **`posts`**: arm (a) does NOT catch the `INSERT INTO posts (...)` SQL literal — it lives at [`infra/supabase/.../JdbcPostRepository.kt:15`](../../../../../infra/supabase/src/main/kotlin/id/nearyou/app/infra/repo/JdbcPostRepository.kt) which is NOT in Detekt's source-set scope. Arm (b) DOES catch the `posts.create(conn, ...)` call site at `CreatePostService.kt:97` (in `:backend:ktor`).
- **`post_replies`**: arm (a) does NOT catch the `INSERT INTO post_replies (...)` SQL literal — it lives at [`infra/supabase/.../JdbcPostReplyRepository.kt:37, 166`](../../../../../infra/supabase/src/main/kotlin/id/nearyou/app/infra/repo/JdbcPostReplyRepository.kt) (NOT in Detekt's scope). Arm (b) DOES catch the `replies.insertInTx(conn, ...)` call site at `ReplyService.kt:155` (in `:backend:ktor`).

Net (historical): arm (b) was the load-bearing arm for `posts` and `post_replies` defence while arm (a) was functionally chat-only. The 2026-06-11 extension closed that asymmetry: arm (a) now fires on the `:infra:supabase` SQL literals too, and the repository sink functions carry `@AllowContentWriteWithoutModeration("service_layer_moderated")` so the contract is visible at the SQL site while arm (b) + the integration tests keep enforcing the actual call order.

This requirement complements — and does NOT replace — the existing test-time enforcement scenarios on the parent capability. Together the two layers form defense-in-depth on the call-order contract: compile-time call-site mechanical (this rule, backend + infra/core source-set scope) + test-time end-to-end behaviour (the 3 existing integration tests, full call-graph including `:infra:supabase` Repository writes).

#### Scenario: Inlined INSERT into posts.content without preceding moderate call fires
- **WHEN** a non-allowlisted Kotlin file contains a function whose body invokes `connection.prepareStatement("INSERT INTO posts (id, author_id, content, ...) VALUES (?, ?, ?, ...)")` (or any equivalent INSERT-into-posts SQL string literal containing the `content` column reference) WITHOUT a preceding `TextModerator.moderate(...)` invocation in the same function
- **THEN** the rule fires on the `KtStringTemplateExpression` containing the INSERT SQL literal AND the error message recommends invoking `TextModerator.moderate(content)` BEFORE the INSERT

#### Scenario: Inlined INSERT into post_replies.content without preceding moderate call fires
- **WHEN** a non-allowlisted Kotlin file contains a function whose body invokes an INSERT-into-`post_replies` SQL containing the `content` column reference WITHOUT a preceding `TextModerator.moderate(...)` call
- **THEN** the rule fires

#### Scenario: Inlined INSERT into chat_messages.content without preceding moderate call fires
- **WHEN** a non-allowlisted Kotlin file contains a function whose body invokes an INSERT-into-`chat_messages` SQL containing the `content` column reference WITHOUT a preceding `TextModerator.moderate(...)` call
- **THEN** the rule fires

#### Scenario: Service-method PostRepository.create without preceding moderate call fires
- **WHEN** a non-allowlisted Kotlin file contains a function whose body invokes `postRepository.create(content, ...)` (or `PostRepository(...).create(content, ...)`) WITHOUT a preceding `TextModerator.moderate(...)` call
- **THEN** the rule fires on the `KtCallExpression`

#### Scenario: Service-method ReplyService.post without preceding moderate call fires
- **WHEN** a non-allowlisted Kotlin file contains a function whose body invokes `replyService.post(content, ...)` WITHOUT a preceding `TextModerator.moderate(...)` call
- **THEN** the rule fires

#### Scenario: Service-method ChatRepository.sendMessage without preceding moderate call fires
- **WHEN** a non-allowlisted Kotlin file contains a function whose body invokes `chatRepository.sendMessage(content, ...)` WITHOUT a preceding `TextModerator.moderate(...)` call
- **THEN** the rule fires

#### Scenario: Inlined INSERT WITH preceding TextModerator.moderate call passes
- **WHEN** a non-allowlisted Kotlin file contains a function whose body invokes `val verdict = textModerator.moderate(content)` THEN proceeds to `connection.prepareStatement("INSERT INTO posts (..., content, ...) VALUES (...)")` (the canonical call-order shape)
- **THEN** the rule does NOT fire

#### Scenario: Function annotated with `@AllowContentWriteWithoutModeration("tombstone")` passes
- **WHEN** a non-allowlisted Kotlin file contains a function annotated with `@AllowContentWriteWithoutModeration("tombstone")` whose body INSERTs into a content table WITHOUT a `TextModerator.moderate(...)` call (e.g., admin tombstone replacement that overwrites user content with a fixed `[konten dihapus]` string — no need to moderate the system-controlled string)
- **THEN** the rule does NOT fire (the annotation's reason is non-blank AND in the enumerated set)

#### Scenario: Function annotated with `@AllowContentWriteWithoutModeration("admin_redaction")` passes
- **WHEN** a non-allowlisted Kotlin file (specifically the Phase 3.5 admin chat-redaction handler) contains a function annotated with `@AllowContentWriteWithoutModeration("admin_redaction")` whose body UPDATEs `chat_messages.content` to a fixed system-controlled redaction string WITHOUT a `TextModerator.moderate(...)` call
- **THEN** the rule does NOT fire

#### Scenario: Function annotated with `@AllowContentWriteWithoutModeration("seed")` passes
- **WHEN** a non-allowlisted Kotlin source file contains a function annotated with `@AllowContentWriteWithoutModeration("seed")` whose body INSERTs seed-data content rows WITHOUT a `TextModerator.moderate(...)` call (covers test-fixture seed harnesses; Flyway `.sql` migrations themselves are out of scope per `proposal.md` § Out of scope, but Kotlin-driven seed harnesses are in scope)
- **THEN** the rule does NOT fire

#### Scenario: Function annotated with `@AllowContentWriteWithoutModeration("")` (empty reason) fires
- **WHEN** a non-allowlisted Kotlin file contains a function annotated with `@AllowContentWriteWithoutModeration("")` (empty-string reason) whose body INSERTs into a content table WITHOUT a `TextModerator.moderate(...)` call
- **THEN** the rule fires (the annotation requires a non-blank reason; this is the canonical anti-`@Suppress`-style-bypass enforcement, mirror `RateLimitTtlRule`'s `@AllowDailyTtlOverride` empty-reason enforcement)

#### Scenario: Function annotated with `@AllowContentWriteWithoutModeration("custom_reason_not_in_enum")` fires
- **WHEN** a non-allowlisted Kotlin file contains a function annotated with `@AllowContentWriteWithoutModeration("custom_reason_not_in_enum")` whose body INSERTs into a content table
- **THEN** the rule fires AND the error message names the allowed reasons (`tombstone` / `admin_redaction` / `seed` / `embedded_snapshot` / `service_layer_moderated`)

#### Scenario: Test-source path allowlist applies
- **WHEN** a Kotlin file under any `/src/test/` path (e.g., `backend/ktor/src/test/kotlin/.../SomeFixtureTest.kt`, the new `lint/detekt-rules/src/test/kotlin/.../ContentWriteRequiresModerationLintTest.kt`) contains a function whose body INSERTs into a content table WITHOUT a `TextModerator.moderate(...)` call
- **THEN** the rule does NOT fire (the `/src/test/` path allowlist suppresses)

#### Scenario: Package-FQN fallback allowlist applies (synthetic test fixtures)
- **WHEN** a Kotlin file with `packageFqName` of `id.nearyou.test.fixtures.contentwrite` (synthetic test fixture from Detekt's `lint(String)` overload, no `virtualFilePath` populated) contains a function whose body INSERTs into a content table WITHOUT a `TextModerator.moderate(...)` call
- **THEN** the rule does NOT fire (the package-FQN fallback covers synthetic test fixtures whose path-based check fails)

#### Scenario: Non-content-table INSERT does not fire
- **WHEN** a non-allowlisted Kotlin file contains a function whose body invokes `connection.prepareStatement("INSERT INTO follows (follower_id, followee_id) VALUES (?, ?)")` (a non-content table) WITHOUT a `TextModerator.moderate(...)` call
- **THEN** the rule does NOT fire (the regex matches only `posts` / `post_replies` / `chat_messages` AND requires the `content` column reference)

#### Scenario: INSERT into a content table but NOT the content column does not fire
- **WHEN** a non-allowlisted Kotlin file contains a function whose body invokes `connection.prepareStatement("INSERT INTO posts (id, view_count) VALUES (?, ?)")` (writes to `posts` but not the `content` column — e.g., a future analytics-only INSERT path) WITHOUT a `TextModerator.moderate(...)` call
- **THEN** the rule does NOT fire (the regex requires the `\bcontent\b` column reference within the INSERT)

#### Scenario: Rule registered via NearYouRuleSetProvider
- **WHEN** the Kotest block `"rule registered in NearYouRuleSetProvider"` co-located inside `ContentWriteRequiresModerationLintTest.kt` invokes `NearYouRuleSetProvider().instance(Config.empty)` AND maps `ruleSet.rules.map { it::class.simpleName }`
- **THEN** the resulting list contains the string `"ContentWriteRequiresModerationRule"` (mirrors the precedent at [`OtelForbiddenAttributeLintTest.kt:807-812`](../../../../../lint/detekt-rules/src/test/kotlin/id/nearyou/lint/detekt/OtelForbiddenAttributeLintTest.kt) — the registration block lives inside each rule's own `*LintTest.kt`, NOT in a separate `NearYouRuleSetProviderTest.kt` file)

### Requirement: Detekt test coverage for `ContentWriteRequiresModerationRule`

The `:lint:detekt-rules` module SHALL ship a Kotest test class `ContentWriteRequiresModerationLintTest` covering the following fixture scenarios. Each scenario is a Detekt-rule unit test exercising the rule against a single inline-Kotlin fixture string via the project's existing Detekt-test harness (mirror the `OtelForbiddenAttributeLintTest` shipped under `observability-otel-foundation`).

1. **Positive — inlined posts INSERT no-moderate**: fixture function with `INSERT INTO posts (..., content, ...)` SQL literal AND no `TextModerator.moderate(...)` call → exactly one finding.
2. **Positive — inlined post_replies INSERT no-moderate**: same shape for `post_replies` → exactly one finding.
3. **Positive — inlined chat_messages INSERT no-moderate**: same shape for `chat_messages` → exactly one finding.
4. **Positive — service-method PostRepository.create no-moderate**: fixture `postRepository.create(content, ...)` no preceding moderate → exactly one finding.
5. **Positive — service-method ReplyService.post no-moderate**: fixture `replyService.post(content, ...)` no preceding moderate → exactly one finding.
6. **Positive — service-method ChatRepository.sendMessage no-moderate**: fixture `chatRepository.sendMessage(content, ...)` no preceding moderate → exactly one finding.
7. **Negative — INSERT WITH preceding moderate**: fixture function with `val verdict = textModerator.moderate(content)` THEN `INSERT INTO posts ...` → zero findings.
8. **Negative — annotation `@AllowContentWriteWithoutModeration("tombstone")`**: positive fixture (1) but with the annotation → zero findings.
9. **Negative — annotation `@AllowContentWriteWithoutModeration("admin_redaction")`**: positive fixture (3) but with the annotation → zero findings.
10. **Negative — annotation `@AllowContentWriteWithoutModeration("seed")`**: positive fixture (1) but with the annotation → zero findings.
11. **Positive — annotation `@AllowContentWriteWithoutModeration("")` (empty reason)**: positive fixture (1) but with empty-reason annotation → exactly one finding (empty reason fails the require check).
12. **Positive — annotation `@AllowContentWriteWithoutModeration("custom_reason")` (non-enumerated reason)**: positive fixture (1) but with non-enumerated-reason annotation → exactly one finding AND the error message contains the allowed-reasons enumeration.
13. **Allowlist — test-source path**: positive fixture (1) under simulated `/src/test/` virtual path → zero findings.
14. **Allowlist — package-FQN fallback**: positive fixture (1) under simulated `id.nearyou.test.fixtures.contentwrite` package (no virtualFilePath) → zero findings.
15. **Negative — non-content-table INSERT**: fixture with `INSERT INTO follows (...)` (non-content table) no preceding moderate → zero findings.
16. **Negative — content-table INSERT without content column**: fixture with `INSERT INTO posts (id, view_count) VALUES (...)` no preceding moderate → zero findings.
17. **Composition with `BlockExclusionJoinRule`**: a fixture line that exercises BOTH (a content-write missing moderate AND a query missing block-exclusion join) → produces TWO independent findings (one per rule), no cross-suppression. The composition test asserts the two finding-IDs both appear.
18. **Provider registration**: a Kotest block `"rule registered in NearYouRuleSetProvider"` co-located inside `ContentWriteRequiresModerationLintTest.kt` (NOT a separate `NearYouRuleSetProviderTest.kt` file) asserts `NearYouRuleSetProvider().instance(Config.empty).ruleSet.rules.map { it::class.simpleName }.contains("ContentWriteRequiresModerationRule")`.

#### Scenario: Test class exists and all positive cases fire
- **WHEN** running `./gradlew :lint:detekt-rules:test`
- **THEN** `ContentWriteRequiresModerationLintTest` is discovered AND every positive-case fixture (1, 2, 3, 4, 5, 6, 11, 12) produces exactly one finding under `ContentWriteRequiresModerationRule` AND each finding's reported message includes the recommended-fix text mentioning `TextModerator.moderate`

#### Scenario: All negative cases pass
- **WHEN** running `./gradlew :lint:detekt-rules:test`
- **THEN** every negative-case fixture (7, 8, 9, 10, 15, 16) produces zero findings under `ContentWriteRequiresModerationRule`

#### Scenario: Allowlist mechanisms suppress findings
- **WHEN** test-source allowlist fixture (13) AND package-FQN-fallback fixture (14) are evaluated
- **THEN** both produce zero findings under `ContentWriteRequiresModerationRule` (the allowlist short-circuits before per-call detection)

#### Scenario: Composition with `BlockExclusionJoinRule` produces independent findings
- **WHEN** fixture (17) is run against BOTH `ContentWriteRequiresModerationRule` AND `BlockExclusionJoinRule` in the same Detekt invocation
- **THEN** the captured findings list contains exactly one finding from each rule (two findings total) AND neither rule suppresses the other

#### Scenario: Project Detekt run includes the rule
- **WHEN** running `./gradlew detekt` against the full project codebase (post-implementation)
- **THEN** `ContentWriteRequiresModerationRule` is one of the executed rules AND every existing content-write call site in `:backend:ktor` either (a) invokes `TextModerator.moderate(...)` first (the canonical shape per the existing 3 integration tests) OR (b) is annotated with `@AllowContentWriteWithoutModeration("<reason>")` for legitimate carve-outs. If any existing call site fires the rule, the implementation MUST either fix the call site (preferred — add the moderate call) OR add the appropriate annotation (with documented reason) BEFORE proceeding to push.

