package id.nearyou.app.infra.db

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain

class DbConfigTest : StringSpec({
    "a libpq URI maps to a JDBC url plus separate credentials" {
        val cfg = DbConfig.fromPostgresUri("postgresql://admin_app:s3cr%40t@db.example.test:5432/postgres?sslmode=require", 3)
        cfg.url shouldBe "jdbc:postgresql://db.example.test:5432/postgres?sslmode=require"
        cfg.user shouldBe "admin_app"
        cfg.password shouldBe "s3cr@t"
        cfg.maxPoolSize shouldBe 3
    }

    "the postgres:// scheme and a missing port are accepted" {
        DbConfig.fromPostgresUri("postgres://u:p@h/db", 2).url shouldBe "jdbc:postgresql://h/db"
    }

    "a URI without a database path still yields a JDBC URL pgjdbc accepts" {
        DbConfig.fromPostgresUri("postgresql://u:p@h:5432", 3).url shouldBe "jdbc:postgresql://h:5432/"
    }

    "a malformed value is rejected without echoing it" {
        listOf(
            "jdbc:postgresql://h/db?password=hunter2",
            "postgresql://h/db",
            "postgresql://admin_app:hunter2@/db",
            "not a uri hunter2",
        ).forEach { bad ->
            val e = shouldThrow<IllegalArgumentException> { DbConfig.fromPostgresUri(bad, 3) }
            e.message.orEmpty() shouldNotContain "hunter2"
        }
    }

    "toString never prints the password" {
        DbConfig("jdbc:postgresql://h/db", "u", "hunter2").toString() shouldNotContain "hunter2"
    }
})
