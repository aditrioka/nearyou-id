package id.nearyou.app.admin.accountsecurity

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe

class RelyingPartyTest : StringSpec({
    "the RP ID is the exact host of the configured origin" {
        RelyingParty.resolve("staging", "https://api-staging.nearyou.id") shouldBe
            RelyingParty("https://api-staging.nearyou.id", "api-staging.nearyou.id")
        RelyingParty.resolve("test", "http://localhost:8182") shouldBe RelyingParty("http://localhost:8182", "localhost")
    }

    "only local environments default an unset origin" {
        listOf("test", "dev", "development").forEach {
            RelyingParty.resolve(it, null) shouldBe RelyingParty("http://localhost:8080", "localhost")
        }
        listOf("staging", "production", "prod", "Test").forEach {
            withClue(it) {
                RelyingParty.resolve(it, null).shouldBeNull()
                RelyingParty.resolve(it, " ").shouldBeNull()
            }
        }
    }

    "anything but a plain https origin is refused outside local environments" {
        listOf(
            "http://admin.nearyou.id",
            "https://admin.nearyou.id/",
            "https://admin.nearyou.id/admin",
            "https://Admin.NearYou.id",
            "https://user@admin.nearyou.id",
            "https://admin.nearyou.id?x=1",
            "admin.nearyou.id",
            "https://",
            "https://bad host",
        ).forEach { withClue(it) { RelyingParty.resolve("production", it).shouldBeNull() } }
    }
})
