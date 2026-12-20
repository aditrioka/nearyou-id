package id.nearyou.app.infra.db

import com.zaxxer.hikari.HikariDataSource
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

class DataSourceFactoryTest : StringSpec({

    // Two things need this setting: the connection pooler (docs/11 §3.2), and the Nearby query, whose good plan
    // depends on planning with the bound values (WITHIN_RADIUS_SQL). Measure Nearby again before changing it.
    "server-side prepared statements stay off" {
        // Port 1 refuses: creating the pool needs no database.
        val config = DbConfig(url = "jdbc:postgresql://127.0.0.1:1/none", user = "none", password = "none", maxPoolSize = 1)
        (DataSourceFactory.create(config) as HikariDataSource).use { pool ->
            pool.dataSourceProperties.getProperty("prepareThreshold") shouldBe "0"
        }
    }
})
