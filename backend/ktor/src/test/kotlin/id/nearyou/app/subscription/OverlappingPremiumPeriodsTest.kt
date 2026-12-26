package id.nearyou.app.subscription

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.sun.net.httpserver.HttpServer
import id.nearyou.app.TestDb
import id.nearyou.app.admin.postedits.PostEditsTestSupport
import id.nearyou.app.config.SecretResolver
import id.nearyou.app.infra.repo.JdbcNotificationRepository
import id.nearyou.app.infra.revenuecatapi.NoOpReferralEntitlementGranter
import id.nearyou.app.infra.revenuecatapi.ReferralEntitlementGranter
import id.nearyou.app.infra.revenuecatapi.RevenueCatPromotionalGranter
import id.nearyou.app.notifications.DbNotificationEmitter
import id.nearyou.app.notifications.NoopNotificationDispatcher
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.testing.testApplication
import org.slf4j.LoggerFactory
import java.io.File
import java.net.InetSocketAddress
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import ch.qos.logback.classic.Logger as LogbackLogger

private const val PAID = "nearyou_premium_monthly"
private const val GRANT = "rc_promo_premium_custom"

/** One Premium period, as the webhook event and RevenueCat's customer answer both describe it. */
private data class Period(
    val product: String,
    val start: Instant,
    val end: Instant,
    val refundedAt: Instant? = null,
)

/**
 * `subscription-billing-webhook` § "Expiration events downgrade the user to Free": the webhook route, the real
 * RevenueCat client and the database, with a local server that answers as RevenueCat did on staging (2026-12-25).
 */
@Tags("database")
class OverlappingPremiumPeriodsTest : StringSpec({
    val dataSource = autoClose(TestDb.runtimePool())
    val now = Instant.now()

    fun days(n: Long): Instant = now.plus(n, ChronoUnit.DAYS)
    val justNow = now.minusSeconds(60)

    var answerStatus = 200
    var answer = ""
    var asked = 0
    var connectionsWhileAsked = -1
    var whileAsked: () -> Unit = {}
    val revenueCat =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/v1/subscribers/") { exchange ->
                asked++
                connectionsWhileAsked = dataSource.hikariPoolMXBean.activeConnections
                whileAsked()
                val body = answer.toByteArray()
                exchange.sendResponseHeaders(answerStatus, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            }
            start()
        }
    val client = RevenueCatPromotionalGranter("test-key", baseUrl = "http://127.0.0.1:${revenueCat.address.port}")
    val seededUsers = mutableListOf<UUID>()

    fun execute(sql: String) = dataSource.connection.use { conn -> conn.createStatement().use { it.executeUpdate(sql) } }

    fun strings(sql: String): List<String?> =
        dataSource.connection.use { conn ->
            conn.createStatement().use { st ->
                st.executeQuery(sql).use { rs -> buildList { while (rs.next()) add(rs.getString(1)) } }
            }
        }

    beforeTest {
        answerStatus = 200
        asked = 0
        whileAsked = {}
    }
    afterTest {
        seededUsers.forEach {
            execute("DELETE FROM subscription_events WHERE user_id = '$it'")
            execute("DELETE FROM users WHERE id = '$it'")
        }
        seededUsers.clear()
    }
    afterSpec { revenueCat.stop(0) }

    /** A private profile by default, because it has the most to lose. */
    fun seedUser(
        status: String = "premium_active",
        flipScheduled: Boolean = false,
    ): UUID {
        val id = PostEditsTestSupport.seedUser(dataSource)
        seededUsers += id
        execute(
            "UPDATE users SET subscription_status = '$status', private_profile_opt_in = TRUE, " +
                "privacy_flip_scheduled_at = ${if (flipScheduled) "NOW() + INTERVAL '1 day'" else "NULL"} WHERE id = '$id'",
        )
        return id
    }

    fun status(user: UUID) = strings("SELECT subscription_status FROM users WHERE id = '$user'").single()

    fun flipAt(user: UUID) = strings("SELECT privacy_flip_scheduled_at FROM users WHERE id = '$user'").single()

    fun notices(user: UUID) = strings("SELECT type FROM notifications WHERE user_id = '$user' ORDER BY type")

    fun events(user: UUID) = strings("SELECT event_type FROM subscription_events WHERE user_id = '$user'")

    fun recordEvent(
        user: UUID,
        eventType: String,
        end: Instant,
    ) = execute(
        "INSERT INTO subscription_events (user_id, event_type, source, revenuecat_event_id, entitlement_end) " +
            "VALUES ('$user', '$eventType', 'paid', '${UUID.randomUUID()}', '$end')",
    )

    /** RevenueCat cuts its dates to the second, and the entitlement shows the period that ends last. */
    fun rcDate(at: Instant?) = if (at == null) "null" else "\"${at.truncatedTo(ChronoUnit.SECONDS)}\""

    fun customer(vararg periods: Period): String {
        val shown = periods.maxBy { it.end }
        val subscriptions =
            periods.associateBy { it.product }.values.joinToString(",") {
                """"${it.product}":{"expires_date":${rcDate(it.end)},"purchase_date":${rcDate(it.start)},""" +
                    """"refunded_at":${rcDate(it.refundedAt)},"grace_period_expires_date":null}"""
            }
        return """{"request_date":${rcDate(now)},"request_date_ms":${now.toEpochMilli()},"subscriber":{"entitlements":{"premium":""" +
            """{"expires_date":${rcDate(shown.end)},"grace_period_expires_date":null,"product_identifier":"${shown.product}",""" +
            """"purchase_date":${rcDate(shown.start)}}},"subscriptions":{$subscriptions},"non_subscriptions":{}}}"""
    }

    fun service(port: ReferralEntitlementGranter) =
        SubscriptionService(
            dataSource = dataSource,
            repository = SubscriptionEventRepository(),
            notifications = DbNotificationEmitter(JdbcNotificationRepository(dataSource)),
            dispatcher = NoopNotificationDispatcher(),
            revenueCat = port,
        )
    val secrets =
        object : SecretResolver {
            override fun resolve(name: String): String? = "test-bearer".takeIf { name == "revenuecat-webhook-secret" }
        }

    /** Delivers an event about [period] and returns the response as `200 ok`. */
    suspend fun expire(
        user: UUID,
        period: Period,
        eventId: String = UUID.randomUUID().toString(),
        reason: String = "UNSUBSCRIBE",
        type: String = "EXPIRATION",
        startMs: Long? = period.start.toEpochMilli(),
        port: ReferralEntitlementGranter = client,
    ): String {
        var result = ""
        testApplication {
            application {
                install(ContentNegotiation) { json() }
                revenueCatWebhookRoutes(service(port), secrets, "test")
            }
            val response =
                this.client.post("/internal/revenuecat-webhook") {
                    header(HttpHeaders.Authorization, "Bearer test-bearer")
                    contentType(ContentType.Application.Json)
                    setBody(
                        """{"event":{"type":"$type","id":"$eventId","app_user_id":"$user","product_id":"${period.product}",""" +
                            """"entitlement_ids":["premium"],"expiration_reason":"$reason",""" +
                            """"store":"${if (period.product == GRANT) "PROMOTIONAL" else "PLAY_STORE"}",""" +
                            """"purchased_at_ms":$startMs,"expiration_at_ms":${period.end.toEpochMilli()}}}""",
                    )
                }
            result = "${response.status.value} ${Regex("\"status\":\"(\\w+)\"").find(response.bodyAsText())?.groupValues?.get(1)}"
        }
        return result
    }

    fun expectStillPremium(user: UUID) {
        status(user) shouldBe "premium_active"
        flipAt(user) shouldBe null
        notices(user).shouldBeEmpty()
        events(user) shouldBe listOf("expiration")
    }

    fun expectEnded(user: UUID) {
        status(user) shouldBe "free"
        (flipAt(user) != null) shouldBe true
        notices(user) shouldBe listOf("privacy_flip_warning", "subscription_expired")
        events(user).count { it == "expiration" } shouldBe 1
    }

    fun expectNothingWritten(user: UUID) {
        status(user) shouldBe "premium_active"
        flipAt(user) shouldBe null
        notices(user).shouldBeEmpty()
        events(user).shouldBeEmpty()
    }

    val endedPlan = Period(PAID, days(-30), justNow)
    val runningPlan = Period(PAID, days(-3), days(27))
    val endedGrant = Period(GRANT, days(-7), justNow)
    val runningGrant = Period(GRANT, days(-1), days(6))

    "a paid plan ends while a grant is active" {
        val user = seedUser()
        answer = customer(endedPlan, runningGrant)
        expire(user, endedPlan) shouldBe "200 ok"
        expectStillPremium(user)
        // No connection, and so no row lock, waits for RevenueCat.
        connectionsWhileAsked shouldBe 0
    }

    "a grant ends while a paid plan is active" {
        val user = seedUser()
        answer = customer(endedGrant, runningPlan)
        expire(user, endedGrant) shouldBe "200 ok"
        expectStillPremium(user)
    }

    "the first of two grants ends" {
        val user = seedUser()
        answer = customer(endedGrant, runningGrant)
        expire(user, endedGrant) shouldBe "200 ok"
        expectStillPremium(user)
    }

    "a failed payment ends the plan while a grant is active: the account leaves the retry state" {
        val user = seedUser(status = "premium_billing_retry")
        answer = customer(endedPlan, runningGrant)
        expire(user, endedPlan, reason = "BILLING_ERROR") shouldBe "200 ok"
        expectStillPremium(user)
    }

    "an account that was set to Free by mistake is Premium again, and its countdown stops" {
        val user = seedUser(status = "free", flipScheduled = true)
        answer = customer(endedPlan, runningGrant)
        expire(user, endedPlan) shouldBe "200 ok"
        expectStillPremium(user)
    }

    "a refund during a grant keeps the grant" {
        val user = seedUser()
        val refunded = runningPlan.copy(end = justNow, refundedAt = justNow)
        answer = customer(refunded, runningGrant)
        expire(user, refunded, reason = "CUSTOMER_SUPPORT") shouldBe "200 ok"
        expectStillPremium(user)
    }

    "both periods have ended" {
        val user = seedUser()
        answer = customer(endedPlan, endedGrant.copy(end = justNow.minusSeconds(3600)))
        expire(user, endedPlan) shouldBe "200 ok"
        expectEnded(user)
    }

    "a refunded plan and a revoked grant do not keep Premium alive, although an event row ends later" {
        listOf(runningPlan to "initial_purchase", runningGrant to "grant").forEach { (period, eventType) ->
            val user = seedUser()
            recordEvent(user, eventType, period.end)
            val cutShort = period.copy(end = justNow, refundedAt = justNow.takeIf { period.product == PAID })
            answer = customer(cutShort)
            expire(user, cutShort) shouldBe "200 ok"
            expectEnded(user)
        }
    }

    "no usable answer: nothing is written, and the next delivery counts as the first" {
        val user = seedUser()
        val eventId = UUID.randomUUID().toString()
        val logger = LoggerFactory.getLogger(SubscriptionService::class.java) as LogbackLogger
        val lines = ListAppender<ILoggingEvent>().apply { start() }
        logger.addAppender(lines)
        try {
            answer = customer(endedPlan, runningGrant)
            answerStatus = 503
            expire(user, endedPlan, eventId) shouldBe "500 null"
            expectNothingWritten(user)

            answerStatus = 200
            answer = "<html>$user"
            expire(user, endedPlan, eventId) shouldBe "500 null"
            expectNothingWritten(user)
        } finally {
            logger.detachAppender(lines)
        }
        // Error lines go to Sentry, which must not learn who the user is.
        val errors = lines.list.filter { it.level == Level.ERROR }.map { it.formattedMessage }
        errors.size shouldBe 2
        errors.first() shouldBe "event=revenuecat_premium_unconfirmed rc_event_id=$eventId reason=status=503"
        errors.none { "$user" in it } shouldBe true

        answer = customer(endedPlan, runningGrant)
        expire(user, endedPlan, eventId) shouldBe "200 ok"
        expectStillPremium(user)
    }

    "an answer that still shows the ended period as active is not used" {
        val user = seedUser()
        val refunded = runningPlan.copy(end = justNow, refundedAt = justNow)
        answer = customer(runningPlan)
        expire(user, refunded, reason = "CUSTOMER_SUPPORT") shouldBe "500 null"
        expectNothingWritten(user)
    }

    "an event without a purchase moment cannot rule out an old answer" {
        val user = seedUser()
        answer = customer(runningPlan)
        expire(user, endedPlan, startMs = null) shouldBe "500 null"
        expectNothingWritten(user)
    }

    "an event that is recorded while RevenueCat is asked makes the answer out of date" {
        val user = seedUser()
        val eventId = UUID.randomUUID().toString()
        // The second grant is revoked at that moment: its own expiration sets Free, and this one must not undo it.
        answer = customer(endedGrant, runningGrant)
        whileAsked = {
            recordEvent(user, "expiration", now)
            execute("UPDATE users SET subscription_status = 'free' WHERE id = '$user'")
        }
        expire(user, endedGrant, eventId) shouldBe "500 null"
        status(user) shouldBe "free"
        events(user) shouldBe listOf("expiration")

        whileAsked = {}
        answer = customer(endedGrant, runningGrant.copy(end = justNow))
        expire(user, endedGrant, eventId) shouldBe "200 ok"
        status(user) shouldBe "free"
    }

    "a purchase that is recorded while RevenueCat is asked is not undone" {
        val user = seedUser()
        answer = customer(endedPlan)
        whileAsked = { recordEvent(user, "renewal", days(30)) }
        expire(user, endedPlan) shouldBe "500 null"
        status(user) shouldBe "premium_active"
        events(user) shouldBe listOf("renewal")
    }

    "the cancellation that comes with a refund or a revoke does not get in the way" {
        val user = seedUser()
        answer = customer(endedPlan)
        whileAsked = { recordEvent(user, "cancellation", now) }
        expire(user, endedPlan) shouldBe "200 ok"
        expectEnded(user)
    }

    "a repeated delivery while Premium stays on" {
        val user = seedUser()
        val eventId = UUID.randomUUID().toString()
        answer = customer(endedPlan, runningGrant)
        expire(user, endedPlan, eventId) shouldBe "200 ok"
        answer = customer(endedPlan)
        expire(user, endedPlan, eventId) shouldBe "200 duplicate"
        expectStillPremium(user)
    }

    "without an API key every expiration ends Premium" {
        val user = seedUser()
        expire(user, endedPlan, port = NoOpReferralEntitlementGranter) shouldBe "200 ok"
        expectEnded(user)
    }

    "only an expiration asks RevenueCat" {
        val user = seedUser()
        answerStatus = 503
        expire(user, runningPlan, type = "RENEWAL") shouldBe "200 ok"
        asked shouldBe 0
    }

    // Without this line the service would use its default port and end Premium on every expiration again.
    "Application.kt gives the webhook service the real RevenueCat port" {
        val src = File("src/main/kotlin/id/nearyou/app/Application.kt").readText()
        ("val referralGranter = referralEntitlementGranter(secrets.resolve(\"revenuecat-secret-api-key\"))" in src) shouldBe true
        ("revenueCat = referralGranter," in src.substringAfter("SubscriptionService(").substringBefore("\n        )")) shouldBe true
    }
})
