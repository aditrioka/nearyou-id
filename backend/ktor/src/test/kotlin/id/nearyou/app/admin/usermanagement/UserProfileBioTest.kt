package id.nearyou.app.admin.usermanagement

import com.zaxxer.hikari.HikariDataSource
import id.nearyou.app.admin.auth.AdminAuthProvider
import id.nearyou.app.admin.auth.AdminAuthTestSupport
import id.nearyou.app.admin.reportqueue.ReportQueueTestSupport
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import java.util.UUID

/**
 * `profile-edit` (admin-user-management): the `/admin/users/{id}` Profile card renders the
 * user's bio — autoescaped, line breaks kept by CSS, and an em dash when NULL.
 */
@Tags("database")
class UserProfileBioTest : StringSpec({

    val dataSource: HikariDataSource = AdminAuthTestSupport.hikari()
    afterSpec { dataSource.close() }

    val seededUsers = mutableListOf<UUID>()
    val seededAdmins = mutableListOf<UUID>()
    afterEach {
        ReportQueueTestSupport.cleanup(dataSource, seededUsers)
        seededUsers.clear()
        seededAdmins.forEach { AdminAuthTestSupport.cleanupAdmin(dataSource, it) }
        seededAdmins.clear()
    }

    fun seedUser(bio: String?): UUID {
        val id = ReportQueueTestSupport.seedUser(dataSource).also { seededUsers += it }
        dataSource.connection.use { conn ->
            conn.prepareStatement("UPDATE users SET bio = ? WHERE id = ?").use { ps ->
                ps.setString(1, bio)
                ps.setObject(2, id)
                ps.executeUpdate()
            }
        }
        return id
    }

    suspend fun profileBody(user: UUID): String {
        val admin = AdminAuthTestSupport.seedAdmin(dataSource, role = "owner").id.also { seededAdmins += it }
        val token = AdminAuthTestSupport.seedSession(dataSource, admin)
        var body = ""
        AdminAuthTestSupport.withAdminApp(dataSource) { client ->
            val res = client.get("/admin/users/$user") { header(HttpHeaders.Cookie, "${AdminAuthProvider.COOKIE_NAME}=$token") }
            res.status shouldBe HttpStatusCode.OK
            body = res.bodyAsText()
        }
        return body
    }

    "the bio renders escaped in the Profile card" {
        val body = profileBody(seedUser("Suka <b>kopi</b>"))
        body shouldContain """<dt>Bio</dt><dd class="user-bio">Suka &lt;b&gt;kopi&lt;/b&gt;</dd>"""
        body shouldNotContain "<b>kopi</b>"
    }

    "a NULL bio shows the em-dash placeholder" {
        val body = profileBody(seedUser(null))
        body shouldContain """<dt>Bio</dt><dd class="user-bio">—</dd>"""
    }
})
