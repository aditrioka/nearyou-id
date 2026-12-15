package id.nearyou.app.admin.auth

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.kotest.assertions.assertSoftly
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.slf4j.LoggerFactory
import java.io.File
import ch.qos.logback.classic.Logger as LogbackLogger

/**
 * `admin-ip-allowlist`: parsing, range matching and the startup lines, plus the source-scan pins on
 * the production wiring (a booted app needs the full environment). No database.
 */
class AdminIpAllowlistTest : StringSpec({

    fun allowlist(raw: String?) = AdminIpAllowlist.load(raw, "test")

    "unset, blank, separator-only and off values are off and allow everyone" {
        for (raw in listOf(null, "", "  ", ",", " , ,", "off", " OFF\n")) {
            withClue("raw=[$raw]") {
                val list = allowlist(raw)
                list.enabled shouldBe false
                for (ip in listOf("203.0.113.9", "2001:db8::1", "unknown")) list.allows(ip) shouldBe true
            }
        }
    }

    "each entry matches exactly the addresses in its range" {
        val cases =
            listOf(
                // entry, matching, not matching
                Triple("203.0.113.64/26", listOf("203.0.113.64", "203.0.113.127"), listOf("203.0.113.63", "203.0.113.128")),
                Triple("10.20.0.0/14", listOf("10.20.0.0", "10.23.255.255"), listOf("10.19.255.255", "10.24.0.0")),
                Triple("128.0.0.0/1", listOf("128.0.0.0", "255.255.255.255"), listOf("127.255.255.255")),
                Triple(
                    "2001:db8:1:2::/64",
                    listOf("2001:db8:1:2::1", "2001:0DB8:1:2:ffff:ffff:ffff:ffff"),
                    listOf("2001:db8:1:3::1", "2001:db8:1:1:ffff:ffff:ffff:ffff"),
                ),
                Triple("2001:db8::/33", listOf("2001:db8:7fff::1"), listOf("2001:db8:8000::1")),
                // A bare address is itself only.
                Triple("198.51.100.7", listOf("198.51.100.7"), listOf("198.51.100.6", "198.51.100.8")),
                Triple("2001:db8::7", listOf("2001:db8:0:0:0:0:0:7"), listOf("2001:db8::8")),
                // Host bits in the entry are ignored.
                Triple("203.0.113.7/24", listOf("203.0.113.200"), listOf("203.0.114.7")),
                // A zero prefix is its own family only; a non-literal address never matches.
                Triple("0.0.0.0/0", listOf("203.0.113.9", "::ffff:203.0.113.9"), listOf("2001:db8::1", "unknown", "localhost", "")),
                Triple("::/0", listOf("2001:db8::1", "::1"), listOf("203.0.113.9", "::ffff:203.0.113.9", "unknown")),
                // An IPv4-mapped client is matched as its IPv4 address.
                Triple("203.0.113.0/24", listOf("::ffff:203.0.113.9", "::ffff:cb00:7109"), listOf("::ffff:203.0.114.9")),
            )
        assertSoftly {
            for ((entry, matching, other) in cases) {
                val list = allowlist(entry)
                for (ip in matching) withClue("$entry should match $ip") { list.allows(ip) shouldBe true }
                for (ip in other) withClue("$entry should not match [$ip]") { list.allows(ip) shouldBe false }
            }
        }
    }

    "one entry turns it on, with one startup line" {
        val (list, lines) = capturingAllowlistLogs { allowlist("203.0.113.0/24") }
        list.enabled shouldBe true
        lines.single().level shouldBe Level.INFO
        lines.single().formattedMessage shouldBe "event=admin_ip_allowlist state=on ranges=1 invalid_entries=0"
    }

    "malformed entries are skipped and reported by position, never by text" {
        val malformed =
            listOf(
                "admin.example.test",
                "198.51.100.0/33",
                "2001:db8::/129",
                "198.51.100.0/",
                "198.51.100.0/-1",
                "198.51.100.0/-0",
                "198.51.100.0/+24",
                // Longer than any Int: must be skipped, not fail the boot.
                "198.51.100.0/99999999999",
                "203.0.113.0/24/8",
                "::ffff:198.51.100.0/120",
                "::ffff:c633:6400",
            )
        val (list, lines) = capturingAllowlistLogs { allowlist((listOf("203.0.113.0/24") + malformed).joinToString(", ")) }

        list.allows("203.0.113.9") shouldBe true
        for (ip in listOf("198.51.100.0", "198.51.100.9", "8.8.8.8", "2001:db8::1", "::1")) list.allows(ip) shouldBe false

        val errors = lines.filter { it.level == Level.ERROR }.map { it.formattedMessage }
        errors shouldBe (2..12).map { "event=admin_ip_allowlist_invalid_entry slot=admin-ip-allowlist position=$it" }
        lines.last().formattedMessage shouldBe "event=admin_ip_allowlist state=on ranges=1 invalid_entries=11"
        for (line in lines) for (text in malformed) line.formattedMessage shouldNotContain text
    }

    "a value with no valid entry is on and matches no address" {
        val (list, lines) = capturingAllowlistLogs { allowlist("not-an-address") }
        list.enabled shouldBe true
        for (ip in listOf("203.0.113.9", "2001:db8::1", "127.0.0.1", "unknown")) list.allows(ip) shouldBe false
        lines.last().formattedMessage shouldBe "event=admin_ip_allowlist state=on ranges=0 invalid_entries=1"
    }

    "a lost slot binding is an ERROR on staging and production only; an explicit off is quiet" {
        fun startupLine(
            raw: String?,
            env: String,
        ) = capturingAllowlistLogs { AdminIpAllowlist.load(raw, env) }.second.single()

        for (env in listOf("staging", "production")) {
            for (raw in listOf(null, "", "  ")) {
                val line = startupLine(raw, env)
                withClue("$env [$raw]") {
                    line.level shouldBe Level.ERROR
                    line.formattedMessage shouldBe "event=admin_ip_allowlist state=off reason=unset slot=admin-ip-allowlist"
                }
            }
        }
        for ((raw, env) in listOf("off" to "staging", "off" to "production", "," to "staging", null to "dev", null to "test")) {
            val line = startupLine(raw, env)
            withClue("$env [$raw]") {
                line.level shouldBe Level.INFO
                line.formattedMessage shouldBe "event=admin_ip_allowlist state=off"
            }
        }
    }

    // --- Production wiring pins (source scan) ---

    "Application.kt loads the bare slot, passes it to both admin surfaces and records changes outside tests" {
        val src = File("src/main/kotlin/id/nearyou/app/Application.kt").readText()
        src shouldContain """val adminIpAllowlist = AdminIpAllowlist.load(secrets.resolve("admin-ip-allowlist"), ktorEnv)"""
        for (surface in listOf("admin", "csamWebhookRoutes")) {
            withClue(surface) {
                src.substringAfter("\n    $surface(\n", missingDelimiterValue = "").substringBefore("\n    )\n") shouldContain
                    "\n        ipAllowlist = adminIpAllowlist,"
            }
        }
        Regex(
            """if \(ktorEnv != "test"\) \{\s*@OptIn\([^)]*\)\s*""" +
                """kotlinx\.coroutines\.GlobalScope\.launch\(dbDispatchers\.db\) \{\s*""" +
                """recordAdminIpAllowlistChange\(adminDataSource, adminIpAllowlist, System\.getenv\("K_REVISION"\)\)""",
        ).findAll(src).count() shouldBe 1
    }

    // The /admin guard covers its own subtree only. A new reader of admin sessions elsewhere has to
    // check the allowlist itself, as the CSAM webhook does, before it is added here.
    "only the CSAM webhook authenticates an admin session outside the admin module, and it checks the allowlist" {
        val main = File("src/main/kotlin/id/nearyou/app")
        val readers =
            main.walkTopDown()
                .filter { it.extension == "kt" && !it.startsWith(main.resolve("admin")) && "findBySessionHash(" in it.readText() }
                .toList()
        readers.map { it.name } shouldBe listOf("CsamWebhookRoutes.kt")
        readers.single().readText() shouldContain "!ipAllowlist.admits(call)"
    }

    "deploy-staging.yml binds ADMIN_IP_ALLOWLIST to the latest version of the staging slot" {
        // After the service deploy: the migrate job has its own --set-secrets.
        val serviceDeploy =
            File("../../.github/workflows/deploy-staging.yml").readText()
                .substringAfter("gcloud run deploy \"\${SERVICE}\"", missingDelimiterValue = "")
        Regex("""--set-secrets="([^"]+)"""").findAll(serviceDeploy).flatMap { it.groupValues[1].split(',') }.toList() shouldContain
            "ADMIN_IP_ALLOWLIST=staging-admin-ip-allowlist:latest"
    }

    "docs/07 carries the runbook: the slot, the break-glass commands and the preconditions" {
        val runbook =
            File("../../docs/07-Operations.md").readText()
                .substringAfter("### Admin IP allowlist (`admin-ip-allowlist`)", missingDelimiterValue = "")
                .substringBefore("\n## ")
        val breakGlass = runbook.substringAfter("**Break-glass", missingDelimiterValue = "").substringBefore("**Why was I refused?**")
        breakGlass shouldContain "printf 'off' | gcloud secrets versions add staging-admin-ip-allowlist"
        breakGlass shouldContain "gcloud run services update nearyou-backend-staging"
        // Rebinds a variable that a test left on a numbered slot version.
        breakGlass shouldContain "--update-secrets=ADMIN_IP_ALLOWLIST=staging-admin-ip-allowlist:latest"
        breakGlass shouldContain "Access to the admin panel is restricted to approved networks."
        // Unpin first: a pinned service retires a new revision unstarted, and LATEST means the latest ready one.
        breakGlass.substringBefore("--update-secrets=") shouldContain "--to-latest"
        runbook shouldContain "The Cloudflare origin secret is set and matches the Transform Rule"
        runbook shouldContain "Do not turn the allowlist on from a network without one"
        runbook shouldContain "/cdn-cgi/trace"
        runbook shouldContain "Both families are listed"
        runbook shouldContain "No Cloudflare range is listed"
        runbook shouldContain "No other revision carries a traffic tag"
        runbook shouldContain "takes effect at the next cold start, even without a deploy"
        runbook shouldContain "SecretManagerService.AddSecretVersion"
    }
})

/** Runs [block] and returns its result with every line the allowlist logged meanwhile. */
internal inline fun <T> capturingAllowlistLogs(block: () -> T): Pair<T, List<ILoggingEvent>> {
    val logger = LoggerFactory.getLogger("id.nearyou.app.admin.auth.AdminIpAllowlist") as LogbackLogger
    val appender = ListAppender<ILoggingEvent>().apply { start() }
    logger.addAppender(appender)
    try {
        val result = block()
        return result to appender.list.toList()
    } finally {
        logger.detachAppender(appender)
        appender.stop()
    }
}
