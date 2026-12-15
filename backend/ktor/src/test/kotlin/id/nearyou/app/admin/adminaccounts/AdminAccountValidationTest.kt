package id.nearyou.app.admin.adminaccounts

import id.nearyou.app.admin.auth.HashUtil
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldMatch

/** `admin-account-management` design D12 input rules and the D2 token / D3 secret shapes. */
class AdminAccountValidationTest : StringSpec({

    "email is trimmed and lowercased; boundaries and malformed shapes are refused" {
        AdminAccountValidation.normalizeEmail("  New.Mod@Example.COM ") shouldBe "new.mod@example.com"
        val at320 = "a".repeat(320 - "@x.id".length) + "@x.id"
        AdminAccountValidation.normalizeEmail(at320) shouldBe at320
        AdminAccountValidation.normalizeEmail("a$at320") shouldBe null
        for (bad in listOf(null, "", "no-at-sign", "two@@x.id", "a@b@c.id", "@x.id", "a@", "a b@x.id", "a@x\u0000.id")) {
            AdminAccountValidation.normalizeEmail(bad) shouldBe null
        }
    }

    "display name is trimmed, 1-100 characters, no control character" {
        AdminAccountValidation.normalizeDisplayName("  New Mod ") shouldBe "New Mod"
        AdminAccountValidation.normalizeDisplayName("x".repeat(100)) shouldBe "x".repeat(100)
        for (bad in listOf(null, "", "   ", "x".repeat(101), "bad\u0007name", "line\nbreak")) {
            AdminAccountValidation.normalizeDisplayName(bad) shouldBe null
        }
    }

    "role is one of the four CHECK values" {
        AdminAccountValidation.ROLES.forEach { AdminAccountValidation.validRole(it) shouldBe it }
        for (bad in listOf(null, "", "superuser", "Owner", "read-only")) AdminAccountValidation.validRole(bad) shouldBe null
    }

    "password is 12-1024 characters and must equal its confirmation" {
        fun ok(p: String) = AdminAccountValidation.passwordAcceptable(p, p)
        ok("x".repeat(11)) shouldBe false
        ok("x".repeat(12)) shouldBe true
        ok("x".repeat(1024)) shouldBe true
        ok("x".repeat(1025)) shouldBe false
        AdminAccountValidation.passwordAcceptable("x".repeat(12), "x".repeat(12) + "y") shouldBe false
    }

    "an enrollment token is 43 base64url chars from 32 random bytes; only its SHA-256 hex is stored" {
        val minted = List(50) { EnrollmentTokens.mint() }
        minted.map { it.token }.toSet() shouldHaveSize 50
        minted.forEach {
            it.token shouldMatch Regex("^[A-Za-z0-9_-]{43}$")
            it.hash shouldBe HashUtil.sha256Hex(it.token)
            it.hash shouldMatch Regex("^[0-9a-f]{64}$")
            EnrollmentTokens.hashOf(it.token) shouldBe it.hash
        }
    }

    "a malformed token has no hash, so it never reaches the database" {
        for (bad in listOf(null, "", "short", "A".repeat(42), "A".repeat(44), "A".repeat(42) + "=", "A".repeat(42) + "/")) {
            EnrollmentTokens.hashOf(bad) shouldBe null
        }
    }

    "a TOTP secret is 160 random bits" {
        val a = EnrollmentTokens.newTotpSecret()
        a.size shouldBe 20
        a shouldNotBe EnrollmentTokens.newTotpSecret()
    }
})
