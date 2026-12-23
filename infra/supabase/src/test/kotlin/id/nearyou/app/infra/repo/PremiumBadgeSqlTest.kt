package id.nearyou.app.infra.repo

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

class PremiumBadgeSqlTest : StringSpec({
    "the badge needs an active subscription and an account that still exists" {
        premiumBadgeSql("au") shouldBe "(au.subscription_status = 'premium_active' AND au.deleted_at IS NULL)"
    }

    "anything but a plain alias is refused" {
        listOf("", "u; DROP TABLE users", "u.id", "U").forEach { shouldThrow<IllegalArgumentException> { premiumBadgeSql(it) } }
    }
})
