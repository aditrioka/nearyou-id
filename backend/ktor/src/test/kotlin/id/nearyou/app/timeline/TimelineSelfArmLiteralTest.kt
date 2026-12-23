package id.nearyou.app.timeline

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.nio.file.Files
import java.nio.file.Path

/**
 * Literal-inspection pins for `shadow-ban-feed-self-visibility` (tasks 3.3 + 3.6) —
 * source scans over the repository SQL literals, mirroring the ReplyEndpointsTest
 * "no hard DELETE: grep assertion" precedent. Deliberately NOT `@Tags("database")`:
 * these run in the no-Postgres lane.
 *
 * What they pin:
 *  - Nearby + Global: the visible arm still reads `FROM visible_posts`; the ONLY raw
 *    `posts` / raw `users` references are the self arm's (scoped to `author_id = ?`
 *    with `deleted_at IS NULL`); the arms are disjoint (`author_id <> ?` on the
 *    visible arm); the SQL-holding declaration carries `@AllowRawPostsRead`.
 *  - Following: NO self arm — no `UNION ALL`, no raw `FROM posts` arm, no
 *    `author_id = ?` self-predicate (the following-timeline "Following carries NO
 *    own-content self-arm" requirement; self-follow is impossible, so a self arm
 *    would invert the shadow-ban oracle).
 *  - The private-author gate (`private-profile-timeline-gate`): its shared formula, its plan-safe
 *    `IN` form, and the exact set of reads that carry it.
 *  - The writers of `private_profile_opt_in`: each must leave a deleted account's row alone.
 */
class TimelineSelfArmLiteralTest : StringSpec({

    // Walk up from `user.dir` until we find the directory containing
    // `settings.gradle.kts` — that's the repo root. Gradle sets `user.dir` to the
    // submodule dir (backend/ktor) when running submodule tests, and the inspected
    // files live in a sibling module (infra/supabase), so cross-module source
    // lookups need this (same approach as ReportsReadPathNonRegressionTest).
    fun repoRoot(): Path {
        var dir: Path? = Path.of(System.getProperty("user.dir")).toAbsolutePath()
        while (dir != null) {
            if (Files.exists(dir.resolve("settings.gradle.kts"))) return dir
            dir = dir.parent
        }
        error("Could not locate repo root (settings.gradle.kts) from ${System.getProperty("user.dir")}")
    }

    fun repoSource(relative: String): String {
        val path = repoRoot().resolve(relative)
        Files.exists(path) shouldBe true
        return Files.readString(path)
    }

    // Word-bounded so `FROM visible_posts` / `JOIN visible_users` (the `_` is a word
    // character, so `\bposts\b` does not match inside `visible_posts`) and
    // `FROM post_replies` never count as raw-table reads.
    val rawPostsRead = Regex("""\bFROM\s+posts\b""")
    val rawUsersJoin = Regex("""\bJOIN\s+users\b""")

    fun assertTwoArmShape(src: String) {
        // Visible arm intact, disjoint from the self arm.
        src shouldContain "FROM visible_posts"
        src shouldContain "author_id <> ?"
        src shouldContain "UNION ALL"
        // Self arm: raw posts/users, scoped to the viewer, soft-deleted rows excluded.
        src shouldContain "FROM posts p"
        src shouldContain "JOIN users u"
        src shouldContain "author_id = ?"
        src shouldContain "deleted_at IS NULL"
        // The ONLY raw posts read is the self arm's (the visible arm reads FROM visible_posts).
        rawPostsRead.findAll(src).count() shouldBe 1
        // TWO raw `JOIN users` since account-deletion-tombstone (V24): the self arm's
        // (own-content identity) AND the visible arm's author-identity join — the latter
        // switched visible_users → raw users so a tombstoned author's post surfaces
        // anonymized ('Akun Dihapus'); shadow-ban-safe because visible_posts already
        // excludes shadow-banned authors, block exclusion stays via the NOT-IN tokens.
        rawUsersJoin.findAll(src).count() shouldBe 2
        // RawFromPostsRule allowlist annotation on the SQL-holding declaration.
        src shouldContain "@AllowRawPostsRead"
        // The private-author gate: the shared formula, and `IN` instead of a correlated EXISTS, which takes
        // seconds on a large table (private-profile-timeline-gate D3).
        src shouldContain "NOT \${effectivePrivateSql(\"u\")}"
        src shouldContain "OR p.author_id IN (SELECT followee_id FROM follows WHERE follower_id = ?)"
    }

    "Nearby literal — visible arm intact + allowlisted self arm scoped to the viewer" {
        assertTwoArmShape(
            repoSource("infra/supabase/src/main/kotlin/id/nearyou/app/infra/repo/JdbcPostsTimelineRepository.kt"),
        )
    }

    "Global literal — visible arm intact + allowlisted self arm scoped to the viewer" {
        assertTwoArmShape(
            repoSource("infra/supabase/src/main/kotlin/id/nearyou/app/infra/repo/JdbcPostsGlobalRepository.kt"),
        )
    }

    "Following literal — carries NO self arm (deliberate; self-follow is impossible)" {
        val src =
            repoSource("infra/supabase/src/main/kotlin/id/nearyou/app/infra/repo/JdbcPostsFollowingRepository.kt")
        // Still the single visible_posts shape with the follows filter.
        src shouldContain "FROM visible_posts"
        src shouldContain "follower_id = ?"
        // No two-arm union, no raw posts arm, no viewer self-predicate.
        src shouldNotContain "UNION ALL"
        rawPostsRead.containsMatchIn(src) shouldBe false
        src shouldNotContain "author_id = ?"
    }

    /** The file name once per match, comment lines left out. */
    fun sourcesMatching(pattern: Regex): List<String> =
        listOf("backend/ktor/src/main/kotlin", "infra/supabase/src/main/kotlin").flatMap { root ->
            Files.walk(repoRoot().resolve(root)).use { paths ->
                paths.filter { it.toString().endsWith(".kt") }.toList()
            }
        }.flatMap { path ->
            val code = Files.readAllLines(path).filterNot { it.trimStart().startsWith("*") || it.trimStart().startsWith("//") }
            pattern.findAll(code.joinToString("\n")).map { path.fileName.toString().removeSuffix(".kt") }
        }

    // Post detail, edits, replies, likes and chat embeds stay readable by id, and Following needs no gate
    // (private-profile-timeline-gate D2 + D4). Gating one of them alone would open a post without its replies.
    "exactly these reads hide effectively-private authors" {
        // Plus the hard-delete worker, which reads nothing with it: it stores the outcome.
        sourcesMatching(Regex("""effectivePrivateSql\(""")).distinct() - "EffectivePrivateSql" shouldContainExactlyInAnyOrder
            listOf(
                "AccountHardDeleteWorker",
                "DataExportGatherRepository",
                "JdbcPostsGlobalRepository",
                "JdbcPostsGuestRepository",
                "JdbcPostsTimelineRepository",
                "JdbcProfilePostsRepository",
                "JdbcSearchRepository",
                "JdbcUserProfileReader",
            )
    }

    // chat-thread-header-menu: a person's city goes through one fragment, which carries its own visible_users lookup,
    // block check and private gate. A new caller belongs here only once it shows the city under the same rule.
    "exactly these reads show a person's city" {
        sourcesMatching(Regex("""personCitySql\(""")).distinct() shouldContainExactlyInAnyOrder
            listOf("ChatRepository", "JdbcUserProfileReader")
    }

    // On a deleted account this column keeps the posts hidden for good (#718). A new writer belongs here only once
    // it skips deleted rows, like the first four; the hard-delete worker is the one that stores the outcome.
    "exactly these writes of private_profile_opt_in exist" {
        // `col = …` and the row form `(col, …) = (…)`.
        sourcesMatching(Regex("""private_profile_opt_in(?:[^()]*\))?\s*=(?!=)""")) shouldContainExactlyInAnyOrder
            listOf(
                "PrivateProfileRepository",
                "PrivateProfileRepository",
                "PrivacyFlipWorker",
                "AdminPrivacyFlipsRepository",
                "AccountHardDeleteWorker",
            )
    }
})
