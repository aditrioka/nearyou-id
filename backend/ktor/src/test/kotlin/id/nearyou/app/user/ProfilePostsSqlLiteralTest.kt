package id.nearyou.app.user

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import java.nio.file.Files
import java.nio.file.Path

/**
 * `profile-post-lists` design D8: the profile lists never read a post coordinate, so a reader cannot average
 * the per-post jitter across an author's history. A source scan (no-Postgres lane, the
 * `TimelineSelfArmLiteralTest` precedent) pins that neither coordinate column appears in the repository SQL.
 */
class ProfilePostsSqlLiteralTest : StringSpec({

    fun repoRoot(): Path {
        var dir: Path? = Path.of(System.getProperty("user.dir")).toAbsolutePath()
        while (dir != null) {
            if (Files.exists(dir.resolve("settings.gradle.kts"))) return dir
            dir = dir.parent
        }
        error("Could not locate repo root (settings.gradle.kts) from ${System.getProperty("user.dir")}")
    }

    "the profile post list repository reads neither display_location nor actual_location" {
        val path = repoRoot().resolve("infra/supabase/src/main/kotlin/id/nearyou/app/infra/repo/JdbcProfilePostsRepository.kt")
        Files.exists(path) shouldBe true
        val src = Files.readString(path)
        src shouldNotContain "display_location"
        src shouldNotContain "actual_location"
    }
})
