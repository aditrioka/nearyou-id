package id.nearyou.app

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.zaxxer.hikari.HikariDataSource
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeSameInstanceAs
import org.slf4j.LoggerFactory
import javax.sql.DataSource
import ch.qos.logback.classic.Logger as LogbackLogger

/**
 * Admin pool selection (admin-panel-scaffold § "The admin module connects as the scoped
 * `admin_app` role on its own pool", #546), exercised against the extracted resolver like
 * [InternalOidcAllowedPrincipalsConfigTest]: unset fails boot outside local dev/test, and in
 * dev/test falls back to the main pool with a WARN.
 */
class AdminDataSourceConfigTest : StringSpec({

    // An unstarted HikariDataSource never connects; only its identity is compared.
    val main = HikariDataSource()
    val admin = HikariDataSource()
    val uri = "postgresql://admin_app:pw@db.example:5432/postgres"

    fun resolveCapturingWarns(
        env: String,
        connectionString: String?,
        created: MutableList<String> = mutableListOf(),
    ): Pair<DataSource, List<String>> {
        val logger = LoggerFactory.getLogger("id.nearyou.app.Application") as LogbackLogger
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        logger.addAppender(appender)
        try {
            val ds =
                resolveAdminDataSource(env, connectionString, main) {
                    created += it
                    admin
                }
            return ds to appender.list.filter { it.level == Level.WARN }.map { it.formattedMessage }
        } finally {
            logger.detachAppender(appender)
            appender.stop()
        }
    }

    "a set connection string builds the dedicated admin pool from it, in every env, no WARN" {
        for (env in listOf("staging", "production", "test", "dev")) {
            val created = mutableListOf<String>()
            val (ds, warns) = resolveCapturingWarns(env, uri, created)
            ds shouldBeSameInstanceAs admin
            created shouldBe listOf(uri)
            warns.none { it.contains("event=admin_pool_fallback") } shouldBe true
        }
    }

    "unset in local dev/test falls back to the main pool with a WARN" {
        for (env in listOf("test", "dev", "development")) {
            for (unset in listOf(null, "", "  ")) {
                val (ds, warns) = resolveCapturingWarns(env, unset)
                ds shouldBeSameInstanceAs main
                warns.any { it.contains("event=admin_pool_fallback") && it.contains("env=$env") } shouldBe true
            }
        }
    }

    "unset fails boot outside local envs (staging, production, a typo), naming the slot and env var" {
        for (env in listOf("staging", "production", "prod", "")) {
            val ex = shouldThrow<IllegalStateException> { resolveAdminDataSource(env, null, main) { error("no pool") } }
            ex.message!! shouldContain "ADMIN_APP_DB_CONNECTION_STRING"
            ex.message!! shouldContain "admin-app-db-connection-string"
            ex.message!! shouldNotContain "pw@"
        }
    }

    // The call site is two statements of Application.module(); a booted-app test would need
    // a real admin_app pool, so pin the wiring in source (SecretsTest's redis-url pattern).
    "Application.kt resolves the bare slot and mounts admin(...) on the admin pool" {
        val src = java.io.File("src/main/kotlin/id/nearyou/app/Application.kt").readText()
        Regex("""resolveAdminDataSource\(\s*ktorEnv,\s*secrets\.resolve\(\s*"admin-app-db-connection-string"\s*\),\s*dataSource\s*\)""")
            .findAll(src).count() shouldBe 1
        Regex("""admin\(\s*dataSource\s*=\s*adminDataSource,""").findAll(src).count() shouldBe 1
    }
})
