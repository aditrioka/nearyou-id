package id.nearyou.app

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import id.nearyou.app.config.EnvVarSecretResolver
import id.nearyou.app.infra.db.DbConfig
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.slf4j.LoggerFactory
import ch.qos.logback.classic.Logger as LogbackLogger

/**
 * Main pool selection (database-role-separation § "The main API pool connects as `main_app`",
 * #657), against the extracted resolver like [AdminDataSourceConfigTest]: the slot is required
 * outside local dev/test; dev/test fall back to the migrator `db.*` credentials with a WARN.
 */
class MainDataSourceConfigTest : StringSpec({

    val migrator = DbConfig(url = "jdbc:postgresql://localhost:5433/nearyou_dev", user = "postgres", password = "pw")
    val uri = "postgresql://main_app:s3cret@db.example.test:5432/postgres?sslmode=require"

    fun resolveCapturingWarns(
        env: String,
        connectionString: String?,
    ): Pair<DbConfig, List<String>> {
        val logger = LoggerFactory.getLogger("id.nearyou.app.Application") as LogbackLogger
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        logger.addAppender(appender)
        try {
            val config = resolveMainDbConfig(env, connectionString, maxPoolSize = 7) { size -> migrator.copy(maxPoolSize = size) }
            return config to appender.list.filter { it.level == Level.WARN }.map { it.formattedMessage }
        } finally {
            logger.detachAppender(appender)
            appender.stop()
        }
    }

    "a set connection string connects as main_app in every env, with the configured pool size, no WARN" {
        for (env in listOf("staging", "production", "test", "dev")) {
            val (config, warns) = resolveCapturingWarns(env, uri)
            config.url shouldBe "jdbc:postgresql://db.example.test:5432/postgres?sslmode=require"
            config.user shouldBe "main_app"
            config.password shouldBe "s3cret"
            config.maxPoolSize shouldBe 7
            warns.none { it.contains("event=main_pool_fallback") } shouldBe true
        }
    }

    "unset in local dev/test falls back to the migrator credentials with a WARN" {
        for (env in listOf("test", "dev", "development")) {
            for (unset in listOf(null, "", "  ")) {
                val (config, warns) = resolveCapturingWarns(env, unset)
                config shouldBe migrator.copy(maxPoolSize = 7)
                warns.any { it.contains("event=main_pool_fallback") && it.contains("env=$env") } shouldBe true
            }
        }
    }

    "unset fails boot outside local envs (staging, production, unset, a typo), naming the slot and env var" {
        for (env in listOf("staging", "production", "prod", "")) {
            val ex =
                shouldThrow<IllegalStateException> {
                    resolveMainDbConfig(env, null, maxPoolSize = 7) { error("must not fall back") }
                }
            ex.message!! shouldContain "MAIN_APP_DB_CONNECTION_STRING"
            ex.message!! shouldContain "main-app-db-connection-string"
        }
    }

    "outside local envs a connection string for any role but main_app fails boot without echoing the password" {
        val owner = "postgresql://postgres:s3cret@db.example.test:5432/postgres?sslmode=require"
        for (env in listOf("staging", "production", "prod", "")) {
            val ex =
                shouldThrow<IllegalStateException> {
                    resolveMainDbConfig(env, owner, maxPoolSize = 7) { error("must not fall back") }
                }
            ex.message!! shouldContain "'postgres'"
            ex.message!! shouldContain "main-app-db-connection-string"
            ex.message!! shouldNotContain "s3cret"
        }
        // The Supavisor pooler form of the same role is accepted.
        val pooled = "postgresql://main_app.abcdefghijklmnop:s3cret@pooler.example.test:6543/postgres?sslmode=require"
        resolveMainDbConfig("production", pooled, maxPoolSize = 7) { error("must not fall back") }.user shouldBe
            "main_app.abcdefghijklmnop"
        // Near misses are other roles.
        for (user in listOf("main_appx", "main_app_admin", "xmain_app")) {
            shouldThrow<IllegalStateException> {
                resolveMainDbConfig("staging", "postgresql://$user:s3cret@db.example.test:5432/postgres", maxPoolSize = 7) {
                    error("must not fall back")
                }
            }.message!! shouldContain "'$user'"
        }
        // Local dev/test may point the slot at any role (verify-loop against a local DB).
        resolveMainDbConfig("test", owner, maxPoolSize = 7) { error("must not fall back") }.user shouldBe "postgres"
    }

    "a malformed connection string fails without echoing it" {
        val ex =
            shouldThrow<IllegalArgumentException> {
                resolveMainDbConfig("staging", "main_app:s3cret@db.example.test", maxPoolSize = 7) { migrator }
            }
        ex.message!! shouldNotContain "s3cret"
    }

    // Application.module() builds its pool and dispatcher from this one resolver; a booted-app
    // test would need real credentials, so pin the wiring in source (the admin-pool test's way).
    "Application.kt builds the main pool from the bare main-app slot, and Flyway only on migrator credentials" {
        val src = java.io.File("src/main/kotlin/id/nearyou/app/Application.kt").readText()
        Regex(
            """val dbConfig =\s*resolveMainDbConfig\(\s*ktorEnv\s*=\s*ktorEnv,\s*""" +
                """connectionString\s*=\s*secrets\.resolve\(\s*"main-app-db-connection-string"\s*\),""",
        ).findAll(src).count() shouldBe 1
        Regex("""DataSourceFactory\.create\(dbConfig\)""").findAll(src).count() shouldBe 1
        // Every Flyway run goes through runMigrations(migratorDbConfig(...)): never the main pool.
        Regex("""runMigrations\(""").findAll(src).count() shouldBe 3 // definition + startup switch + migrate entry
        Regex("""runMigrations\(migratorDbConfig\(""").findAll(src).count() shouldBe 2
        Regex("""\.dataSource\(\s*dataSource\s*\)""").findAll(src).count() shouldBe 0
        // The startup switch refuses deployed envs before it migrates.
        Regex(
            """getenv\("RUN_FLYWAY_ON_STARTUP"\) == "true"\) \{\s*check\(ktorEnv in LOCAL_KTOR_ENVIRONMENTS\)""" +
                """[^}]*}\s*runMigrations\(migratorDbConfig\(""",
        ).findAll(src).count() shouldBe 1
    }

    "the bare main-app slot resolves from MAIN_APP_DB_CONNECTION_STRING" {
        val seen = mutableListOf<String>()
        EnvVarSecretResolver(
            getenv = { name ->
                seen += name
                null
            },
            getSystemProperty = { null },
        ).resolve("main-app-db-connection-string")
        seen shouldBe listOf("MAIN_APP_DB_CONNECTION_STRING")
    }

    // database-role-separation § "The serving revision holds no owner credentials".
    "deploy-staging migrates in a Cloud Run Job before the service deploy; the service binds no owner credentials" {
        val workflow = java.io.File("../../.github/workflows/deploy-staging.yml").readText()
        val jobDeploy = workflow.indexOf("gcloud run jobs deploy \"\${MIGRATE_JOB}\"")
        val jobExecute = workflow.indexOf("gcloud run jobs execute \"\${MIGRATE_JOB}\"")
        val serviceDeploy = workflow.indexOf("gcloud run deploy \"\${SERVICE}\"")
        (jobDeploy in 0 until jobExecute) shouldBe true
        (jobExecute in 0 until serviceDeploy) shouldBe true

        val jobStep = workflow.substring(jobDeploy, serviceDeploy)
        jobStep shouldContain "--args=migrate"
        jobStep shouldContain "--wait"
        // The job runs as the migrate SA, the only SA that reads the owner slots (design D8).
        workflow shouldContain "MIGRATE_JOB: nearyou-migrate-staging"
        jobStep shouldContain "--service-account=\"\${MIGRATE_JOB}@\${{ secrets.GCP_PROJECT_ID }}.iam.gserviceaccount.com\""
        jobStep shouldContain
            "--set-secrets=\"DB_URL=staging-db-url:latest,DB_USER=staging-db-user:latest,DB_PASSWORD=staging-db-password:latest\""

        val serviceStep = workflow.substring(serviceDeploy)
        serviceStep shouldContain "MAIN_APP_DB_CONNECTION_STRING=staging-main-app-db-connection-string:latest"
        // Any form: --set-secrets, --update-secrets or --set-env-vars, first in a list or not.
        Regex("""(?<![A-Z_])DB_(URL|USER|PASSWORD)=""").containsMatchIn(serviceStep) shouldBe false
        serviceStep shouldNotContain "RUN_FLYWAY_ON_STARTUP"
        serviceStep shouldNotContain "MIGRATE_JOB}@"
    }

    // database-role-separation § "The staging service runs as a least-privilege runtime account" (#710).
    "deploy-staging runs the service as the API SA, and the provisioning script reads the same slots" {
        val workflow = java.io.File("../../.github/workflows/deploy-staging.yml").readText()
        val serviceStep = workflow.substring(workflow.indexOf("gcloud run deploy \"\${SERVICE}\""))
        // One definition, one use: a later flag or a step-level env would win over these.
        Regex("""\bAPI_SA: .*""").findAll(workflow).map { it.value }.toList() shouldBe listOf("API_SA: nearyou-api-staging")
        Regex("""--service-account""").findAll(serviceStep).count() shouldBe 1
        Regex("""--(update|set)-secrets""").findAll(serviceStep).count() shouldBe 1
        serviceStep shouldContain "--service-account=\"\${API_SA}@\${{ secrets.GCP_PROJECT_ID }}.iam.gserviceaccount.com\""

        val bound =
            serviceStep.substringAfter("--set-secrets=\"").substringBefore("\"")
                .split(",").map { it.substringAfter("=").removeSuffix(":latest") }.toSet()
        val script =
            ProcessBuilder("bash", "../../dev/scripts/provision-api-sa-staging.sh", "slots")
                .redirectErrorStream(true).start()
        val printed = script.inputStream.bufferedReader().readLines()
        script.waitFor() shouldBe 0
        printed shouldBe bound.sorted()
        printed.contains("staging-db-password") shouldBe false
    }

    // Same section § "An unexpected grant fails the check" and "Revoking too early is refused".
    "the API SA script checks, grants, revokes and restores as specified, against a stub gcloud" {
        val script =
            ProcessBuilder("bash", "../../dev/scripts/test-provision-api-sa-staging.sh")
                .redirectErrorStream(true).start()
        val output = script.inputStream.bufferedReader().readText()
        withClue(output) { script.waitFor() shouldBe 0 }
    }

    // database-role-separation § "No production deploy exists yet".
    "no workflow deploys production" {
        java.io.File("../../.github/workflows").listFiles()!!
            .filter { "prod" in it.name || "nearyou-prod" in it.readText() }.map { it.name } shouldBe emptyList()
    }

    "only the API SA script names the default compute SA" {
        val named =
            java.io.File("../../dev/scripts").walk()
                .filter { it.isFile && it.extension == "sh" && "-compute@developer.gserviceaccount.com" in it.readText() }
                .map { it.name }.toList()
        named shouldBe listOf("provision-api-sa-staging.sh")
    }

    // database-role-separation § "CI connects the suites as main_app": the test lane's env.
    "the CI test lane connects as main_app and migrates as the owner" {
        val ci = java.io.File("../../.github/workflows/ci.yml").readText()
        val testEnv = ci.substring(ci.indexOf("./gradlew test "), ci.indexOf("migrate-supabase-parity:"))
        testEnv shouldContain "DB_USER: main_app"
        testEnv shouldContain "DB_MIGRATOR_USER: postgres"
        ci shouldContain "-f dev/scripts/main-app-role-check.sql"
    }

    "every owner-slot dev job runs as the migrate SA" {
        for (script in listOf("provision-main-app-staging.sh", "provision-admin-app-staging.sh", "promote-staging-user.sh")) {
            val src = java.io.File("../../dev/scripts/$script").readText()
            src shouldContain "MIGRATE_SA=\"nearyou-migrate-staging@\${PROJECT}.iam.gserviceaccount.com\""
            val jobs = Regex("""gcloud run jobs create """).findAll(src).count()
            (jobs > 0) shouldBe true
            Regex(Regex.escape("--service-account=\"\$MIGRATE_SA\"")).findAll(src).count() shouldBe jobs
        }
    }
})
