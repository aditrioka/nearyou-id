package id.nearyou.app.common

import id.nearyou.app.infra.otel.IpHasher
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldMatch
import java.io.File

/**
 * `rate-limit-infrastructure` § "IP-axis rate-limit keys bucket IPv6 clients by their /64 prefix" (#620).
 */
class RateLimitIpTest : StringSpec({
    "IPv4 is keyed verbatim — subject and hash unchanged from IpHasher.hash(clientIp)" {
        listOf("203.0.113.7", "1.2.3.4", "0.0.0.0", "255.255.255.255").forEach { ip ->
            rateLimitIpSubject(ip) shouldBe ip
            rateLimitIpHash(ip) shouldBe IpHasher.hash(ip)
        }
    }

    "IPv6 addresses inside one /64 collapse to one subject and one hash" {
        val sameSlash64 =
            listOf(
                "2001:db8:1:2::1",
                "2001:db8:1:2::2",
                "2001:db8:1:2:dead:beef:cafe:f00d",
                "2001:db8:1:2:ffff:ffff:ffff:ffff",
            )
        sameSlash64.forEach { rateLimitIpSubject(it) shouldBe "2001:db8:1:2:0:0:0:0/64" }
        sameSlash64.map(::rateLimitIpHash).toSet().size shouldBe 1
    }

    "IPv6 addresses in different /64s keep distinct buckets" {
        rateLimitIpHash("2001:db8:1:2::1") shouldNotBe rateLimitIpHash("2001:db8:1:3::1")
        rateLimitIpHash("2001:db8:1:2::1") shouldNotBe rateLimitIpHash("2001:db9:1:2::1")
    }

    "IPv6 textual forms of one /64 (case, zero-padding, compression) share a bucket" {
        listOf(
            "2001:DB8:1:2::1",
            "2001:0db8:0001:0002:0000:0000:0000:0001",
            "2001:db8:1:2:0:0:0:1",
        ).forEach { rateLimitIpSubject(it) shouldBe "2001:db8:1:2:0:0:0:0/64" }
    }

    "IPv4-mapped IPv6 shares the plain IPv4 bucket, never ::/64" {
        rateLimitIpSubject("::ffff:203.0.113.7") shouldBe "203.0.113.7"
        rateLimitIpSubject("::FFFF:cb00:7107") shouldBe "203.0.113.7" // hex form of the same address
        rateLimitIpHash("::ffff:203.0.113.7") shouldBe rateLimitIpHash("203.0.113.7")
        rateLimitIpHash("::ffff:198.51.100.1") shouldNotBe rateLimitIpHash("::ffff:203.0.113.7")
    }

    "the unknown fallback and other non-literals pass through unchanged" {
        // The literal guard is also what keeps InetAddress off DNS: without it "localhost"
        // would resolve to 127.0.0.1 and "unknown" would throw, failing this test.
        listOf(UNKNOWN_CLIENT_IP, "localhost", ":::", "12345::", "fe80::1%eth0", "1.2.3.4:443").forEach { value ->
            rateLimitIpSubject(value) shouldBe value
            rateLimitIpHash(value) shouldBe IpHasher.hash(value)
        }
    }

    "accepted collapses are pinned: loopback, IPv4-compatible and NAT64 fall into their /64 (design Risks)" {
        rateLimitIpSubject("::1") shouldBe "0:0:0:0:0:0:0:0/64"
        rateLimitIpSubject("::1.2.3.4") shouldBe "0:0:0:0:0:0:0:0/64"
        rateLimitIpSubject("64:ff9b::1.2.3.4") shouldBe "64:ff9b:0:0:0:0:0:0/64"
    }

    "a zero group inside the prefix expands to 0 (the docs/07 break-glass example)" {
        rateLimitIpSubject("2001:db8::1:2:3:4") shouldBe "2001:db8:0:0:0:0:0:0/64"
    }

    "only RateLimitIp.kt hands a client IP to IpHasher, so no IP-axis call site can skip the /64 subject" {
        val main = File("src/main/kotlin")
        File(main, "id/nearyou/app/common/RateLimitIp.kt").exists() shouldBe true
        val offenders =
            main.walkTopDown()
                .filter { it.isFile && it.extension == "kt" && it.name != "RateLimitIp.kt" }
                .filter { "IpHasher" in withoutComments(it.readText()) }
                .map { it.path }
                .toList()
        offenders shouldBe emptyList()
    }

    "blank input still trips the IpHasher regression guard" {
        shouldThrow<IllegalArgumentException> { rateLimitIpHash("") }
        shouldThrow<IllegalArgumentException> { rateLimitIpHash(" ") }
    }

    "the hash is always the 16-hex IpHasher shape, never a raw address" {
        listOf("203.0.113.7", "2001:db8:1:2::1", "::ffff:203.0.113.7", UNKNOWN_CLIENT_IP).forEach {
            rateLimitIpHash(it) shouldMatch Regex("^[0-9a-f]{16}$")
        }
    }
})

/** Block + line comments stripped, so KDoc that names `IpHasher` is not flagged. */
private fun withoutComments(source: String): String =
    source.replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        .lineSequence()
        .joinToString("\n") { it.substringBefore("//") }
