package id.nearyou.app.infra.repo

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

// The service guard only lets `[a-z0-9_.]` through, so `%` and `\` never reach escapeLike over HTTP;
// pin all three metacharacters here directly.
class JdbcSearchRepositoryEscapeLikeTest : StringSpec({
    "backslash, percent and underscore are escaped for ESCAPE '\\'" {
        JdbcSearchRepository.escapeLike("a\\b%c_d") shouldBe "a\\\\b\\%c\\_d"
    }

    "a plain username prefix is unchanged" {
        JdbcSearchRepository.escapeLike("adi.k") shouldBe "adi.k"
    }
})
