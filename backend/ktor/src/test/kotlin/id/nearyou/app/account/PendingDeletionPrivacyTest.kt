package id.nearyou.app.account

import id.nearyou.app.TestDb
import id.nearyou.app.admin.PrivacyFlipWorker
import id.nearyou.app.admin.auth.withAuditLogImmutabilityBypassed
import id.nearyou.app.admin.postedits.PostEditsTestSupport
import id.nearyou.app.infra.r2.NoOpObjectStore
import id.nearyou.app.infra.repo.JdbcNotificationRepository
import id.nearyou.app.infra.repo.JdbcPostsGlobalRepository
import id.nearyou.app.infra.repo.JdbcPostsTimelineRepository
import id.nearyou.app.notifications.DbNotificationEmitter
import id.nearyou.app.notifications.NotificationEmitter
import id.nearyou.app.subscription.PrivacyFlipAction
import id.nearyou.app.subscription.SubscriptionEventRepository
import id.nearyou.app.subscription.SubscriptionService
import id.nearyou.app.timeline.GlobalTimelineService
import id.nearyou.app.timeline.NearbyTimelineService
import id.nearyou.app.user.PrivateProfileRepository
import id.nearyou.data.repository.NotificationType
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.JsonObject
import java.sql.Connection
import java.sql.ResultSet
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * The 72-hour privacy window does not run out while a deletion is pending (#718, `account-deletion` § "A pending
 * deletion keeps a private profile private"). Requests, restores, subscription events and deletions go through
 * the real services, because each of them writes the window or reads it.
 */
@Tags("database")
class PendingDeletionPrivacyTest : StringSpec({
    val dataSource = autoClose(TestDb.runtimePool())
    val emitter = DbNotificationEmitter(JdbcNotificationRepository(dataSource))
    val dispatched = mutableListOf<UUID>()
    val requests = AccountDeletionRepository(dataSource)
    val events = SubscriptionEventRepository()
    val settings = PrivateProfileRepository(dataSource)
    val deletionWorker = AccountHardDeleteWorker(dataSource, deletionLogStore = NoOpObjectStore)
    val flipWorker = PrivacyFlipWorker(dataSource)
    val nearby = NearbyTimelineService(JdbcPostsTimelineRepository(dataSource))
    val global = GlobalTimelineService(JdbcPostsGlobalRepository(dataSource))
    val seededUsers = mutableListOf<UUID>()

    fun execute(sql: String) = dataSource.connection.use { conn -> conn.createStatement().use { it.executeUpdate(sql) } }

    fun <T> query(
        sql: String,
        read: (ResultSet) -> T,
    ): List<T> =
        dataSource.connection.use { conn ->
            conn.createStatement().use { st ->
                st.executeQuery(sql).use { rs -> buildList { while (rs.next()) add(read(rs)) } }
            }
        }

    /** Counts a push only when another connection can read the notification, so one sent before the commit is missing. */
    fun dispatch(id: UUID) {
        dispatched += query("SELECT id FROM notifications WHERE id = '$id'") { it.getObject(1, UUID::class.java) }
    }
    val account = AccountDeletionService(requests, emitter) { dispatch(it) }
    val subscriptions = SubscriptionService(dataSource, events, emitter, { dispatch(it) })

    /** [window] is SQL: `NULL`, or an expression on `NOW()`. */
    fun seedUser(
        optIn: Boolean = true,
        subscription: String = "free",
        window: String = "NULL",
    ): UUID {
        val id = PostEditsTestSupport.seedUser(dataSource)
        seededUsers += id
        execute(
            "UPDATE users SET private_profile_opt_in = $optIn, subscription_status = '$subscription', " +
                "privacy_flip_scheduled_at = $window WHERE id = '$id'",
        )
        return id
    }

    fun window(user: UUID): Instant? =
        query("SELECT privacy_flip_scheduled_at FROM users WHERE id = '$user'") { it.getTimestamp(1)?.toInstant() }.single()

    fun optIn(user: UUID): Boolean = query("SELECT private_profile_opt_in FROM users WHERE id = '$user'") { it.getBoolean(1) }.single()

    fun notifications(
        user: UUID,
        type: String,
    ): List<UUID> = query("SELECT id FROM notifications WHERE user_id = '$user' AND type = '$type'") { it.getObject(1, UUID::class.java) }

    /** The one warning names the stored window and was pushed. */
    fun expectOneWarning(user: UUID) {
        val warnings = notifications(user, "privacy_flip_warning")
        warnings.size shouldBe 1
        query(
            "SELECT (n.body_data ->> 'privacy_flip_scheduled_at')::timestamptz = u.privacy_flip_scheduled_at " +
                "FROM notifications n JOIN users u ON u.id = n.user_id WHERE n.id = '${warnings.single()}'",
        ) { it.getBoolean(1) }.single() shouldBe true
        (warnings.single() in dispatched) shouldBe true
    }

    fun expectNoWarning(user: UUID) = notifications(user, "privacy_flip_warning").shouldBeEmpty()

    fun expectWindowIn72Hours(user: UUID) {
        val off = Duration.between(Instant.now().plus(72, ChronoUnit.HOURS), window(user)).abs()
        withClue("72 hours from now, off by $off") { (off < Duration.ofMinutes(1)) shouldBe true }
    }

    fun thirtyDaysAfter(deletion: Instant): Instant = deletion.plus(30, ChronoUnit.DAYS)

    suspend fun expire(user: UUID) =
        subscriptions.process(
            SubscriptionService.IncomingEvent("EXPIRATION", "rc_${UUID.randomUUID()}", user, null, null, null, null),
        ) shouldBe SubscriptionService.Result.Ok

    /** [days] pass for this account, and the hourly flip worker has run. */
    suspend fun pass(
        user: UUID,
        days: Int,
    ) {
        execute("UPDATE users SET privacy_flip_scheduled_at = privacy_flip_scheduled_at - INTERVAL '$days days' WHERE id = '$user'")
        execute(
            "UPDATE deletion_requests SET scheduled_hard_delete_at = scheduled_hard_delete_at - INTERVAL '$days days' " +
                "WHERE user_id = '$user'",
        )
        flipWorker.execute()
    }

    /** Posts are dated tomorrow so they top the shared test database; an older public control post proves the page reaches them. */
    suspend fun expectPost(
        post: UUID,
        listed: Boolean,
        clue: String,
    ) {
        val viewer = seedUser(optIn = false)
        val control =
            PostEditsTestSupport.seedPost(dataSource, seedUser(optIn = false), createdAt = Instant.now().plus(23, ChronoUnit.HOURS))
        mapOf(
            "Nearby" to nearby.nearby(viewer, PostEditsTestSupport.LAT, PostEditsTestSupport.LON, 20_000, null).rows.map { it.id },
            "Global" to global.global(viewer, null).rows.map { it.id },
        ).forEach { (read, ids) ->
            withClue("$read, $clue: control post") { (control in ids) shouldBe true }
            withClue("$read, $clue") { (post in ids) shouldBe listed }
        }
    }

    fun seedPost(author: UUID): UUID = PostEditsTestSupport.seedPost(dataSource, author, createdAt = Instant.now().plus(1, ChronoUnit.DAYS))

    suspend fun hardDelete(user: UUID) {
        pass(user, days = 30)
        deletionWorker.execute()
        query("SELECT deleted_at IS NOT NULL FROM users WHERE id = '$user'") { it.getBoolean(1) }.single() shouldBe true
    }

    afterTest {
        // The owner: both logs are append-only for the runtime role (V50, V43). The flip worker's audit rows
        // would otherwise lead the audit-log page that other specs read.
        withAuditLogImmutabilityBypassed { owner ->
            listOf("deletion_log WHERE user_id", "admin_actions_log WHERE target_id").forEach {
                owner.prepareStatement("DELETE FROM $it::text = ANY(?)").use { ps ->
                    ps.setArray(1, owner.createArrayOf("text", seededUsers.map(UUID::toString).toTypedArray()))
                    ps.executeUpdate()
                }
            }
        }
        seededUsers.forEach {
            execute("DELETE FROM deletion_requests WHERE user_id = '$it'")
            execute("DELETE FROM subscription_events WHERE user_id = '$it'")
            PostEditsTestSupport.deletePostsByAuthor(dataSource, it)
        }
        seededUsers.forEach { PostEditsTestSupport.deleteUser(dataSource, it) }
        seededUsers.clear()
        dispatched.clear()
    }

    "the Premium ends while the deletion is pending: the posts stay hidden, before and after the deletion" {
        val user = seedUser(subscription = "premium_active")
        val post = seedPost(user)
        val deletion = account.requestDeletion(user)
        window(user) shouldBe null
        expire(user)
        window(user) shouldBe thirtyDaysAfter(deletion)
        expectNoWarning(user)
        notifications(user, "subscription_expired").size shouldBe 1

        pass(user, days = 4)
        expectPost(post, listed = false, clue = "day 4")
        hardDelete(user)
        expectPost(post, listed = false, clue = "deleted")
    }

    "a window that passed while the account still read as premium does not make it public when the Premium ends" {
        // #606: a BILLING_ISSUE that arrived after the EXPIRATION left the old window behind.
        val leftover = "NOW() - INTERVAL '1 day'"
        val waiting = seedUser(subscription = "premium_billing_retry", window = leftover)
        val post = seedPost(waiting)
        val deletion = account.requestDeletion(waiting)
        expire(waiting)
        window(waiting) shouldBe thirtyDaysAfter(deletion)
        expectNoWarning(waiting)
        expectPost(post, listed = false, clue = "Premium over")
        hardDelete(waiting)
        expectPost(post, listed = false, clue = "deleted")

        val live = seedUser(subscription = "premium_billing_retry", window = leftover)
        expire(live)
        expectWindowIn72Hours(live)
        expectOneWarning(live)
    }

    "a second expiration does not revive a window that is over" {
        listOf(false, true).forEach { pending ->
            withClue("deletion pending: $pending") {
                val user = seedUser(window = "NOW() - INTERVAL '1 hour'")
                val before = window(user)
                if (pending) account.requestDeletion(user)
                expire(user)
                window(user) shouldBe before
            }
        }
    }

    "a deletion requested inside the 72-hour window extends it" {
        val user = seedUser(window = "NOW() + INTERVAL '1 day'")
        val post = seedPost(user)
        val deletion = account.requestDeletion(user)
        window(user) shouldBe thirtyDaysAfter(deletion)
        // Asking again neither moves the deletion nor the window.
        account.requestDeletion(user) shouldBe deletion
        window(user) shouldBe thirtyDaysAfter(deletion)
        hardDelete(user)
        expectPost(post, listed = false, clue = "deleted")
    }

    "the Apple events extend the window, and the latest pending deletion counts" {
        val revoked = seedUser(window = "NOW() + INTERVAL '1 day'")
        requests.scheduleConsentRevoked(revoked) shouldBe true
        window(revoked) shouldBe thirtyDaysAfter(requests.getStatus(revoked)!!)

        val deletedAtApple = seedUser(window = "NOW() + INTERVAL '1 day'")
        requests.scheduleAppleAccountDelete(deletedAtApple)
        window(deletedAtApple) shouldBe thirtyDaysAfter(requests.getStatus(deletedAtApple)!!)

        // An immediate deletion on top of one in 30 days must not shorten the window.
        val both = seedUser(window = "NOW() + INTERVAL '1 day'")
        val deletion = account.requestDeletion(both)
        requests.scheduleAppleAccountDelete(both)
        window(both) shouldBe thirtyDaysAfter(deletion)
    }

    "an account that was already public when the deletion was requested stays public" {
        mapOf(
            "never private" to seedUser(optIn = false),
            "Premium long over, old opt-in" to seedUser(),
            "window over, flip not run yet" to seedUser(window = "NOW() - INTERVAL '1 hour'"),
        ).forEach { (state, user) ->
            withClue(state) {
                val post = seedPost(user)
                val before = optIn(user) to window(user)
                account.requestDeletion(user)
                optIn(user) to window(user) shouldBe before
                expectPost(post, listed = true, clue = "$state, requested")
                hardDelete(user)
                optIn(user) shouldBe false
                expectPost(post, listed = true, clue = "$state, deleted")
            }
        }
    }

    "a restore starts a fresh 72 hours with one warning, and the posts are public after them" {
        val user = seedUser(subscription = "premium_active")
        val post = seedPost(user)
        account.requestDeletion(user)
        expire(user)
        account.cancelDeletion(user) shouldBe true
        expectWindowIn72Hours(user)
        expectOneWarning(user)
        expectPost(post, listed = false, clue = "just restored")
        account.cancelDeletion(user) shouldBe false
        expectOneWarning(user)
        pass(user, days = 4)
        optIn(user) shouldBe false
        expectPost(post, listed = true, clue = "72 hours after the restore")
    }

    "a restore that ends no extended window changes nothing and warns nobody" {
        mapOf(
            "Premium still active" to seedUser(subscription = "premium_active"),
            "public profile" to seedUser(optIn = false),
        ).forEach { (state, user) ->
            withClue(state) {
                val before = optIn(user) to window(user)
                account.requestDeletion(user)
                account.cancelDeletion(user) shouldBe true
                optIn(user) to window(user) shouldBe before
                expectNoWarning(user)
            }
        }
        // A request from before this rule: its window was never extended, so it is not made longer either.
        val soon = seedUser(window = "NOW() + INTERVAL '1 day'")
        execute(
            "INSERT INTO deletion_requests (user_id, scheduled_hard_delete_at, source) " +
                "VALUES ('$soon', NOW() + INTERVAL '9 days', 'user')",
        )
        val before = window(soon)
        account.cancelDeletion(soon) shouldBe true
        window(soon) shouldBe before
        expectNoWarning(soon)
    }

    "a restore keeps the window while an Apple deletion is still pending" {
        val user = seedUser(window = "NOW() + INTERVAL '1 day'")
        account.requestDeletion(user)
        requests.scheduleAppleAccountDelete(user)
        val before = window(user)
        account.cancelDeletion(user) shouldBe true
        window(user) shouldBe before
        expectNoWarning(user)
    }

    "a warning that cannot be written rolls the restore back" {
        val failing =
            object : NotificationEmitter {
                override fun emit(
                    conn: Connection,
                    recipientId: UUID,
                    actorUserId: UUID?,
                    type: NotificationType,
                    targetType: String?,
                    targetId: UUID?,
                    bodyData: JsonObject,
                ): UUID? = error("no warning")
            }
        val user = seedUser(window = "NOW() + INTERVAL '1 day'")
        val deletion = account.requestDeletion(user)
        shouldThrow<IllegalStateException> { AccountDeletionService(requests, failing) { dispatched += it }.cancelDeletion(user) }
        account.getStatus(user) shouldBe deletion
        window(user) shouldBe thirtyDaysAfter(deletion)
        dispatched.shouldBeEmpty()
    }

    "turning the private profile off during the wait makes the posts public for good" {
        val user = seedUser(window = "NOW() + INTERVAL '1 day'")
        val post = seedPost(user)
        account.requestDeletion(user)
        expectPost(post, listed = false, clue = "private")
        settings.updatePrivateProfile(user, privateProfile = false)
        window(user) shouldBe null
        expectPost(post, listed = true, clue = "turned off")
        hardDelete(user)
        optIn(user) shouldBe false
        expectPost(post, listed = true, clue = "deleted")
    }

    "renewing during the wait clears the window" {
        val user = seedUser(window = "NOW() + INTERVAL '1 day'")
        account.requestDeletion(user)
        subscriptions.process(SubscriptionService.IncomingEvent("RENEWAL", "rc_${UUID.randomUUID()}", user, null, null, null, null))
        window(user) shouldBe null
    }

    // The two sides of each race write different rows, so only the lock on the users row makes them see each other.

    "a deletion request that overlaps an expiration extends the window, whichever commits first" {
        val expirationFirst = seedUser(subscription = "premium_active")
        dataSource.otherSession().use { webhook ->
            events.applyStatus(webhook, expirationFirst, "free", PrivacyFlipAction.SCHEDULE_IF_PRIVATE)
            holdPrivacyWindow(webhook, expirationFirst) shouldBe false
            val request = inBackground { account.requestDeletion(expirationFirst) }
            webhook.awaitWaiterOn(webhook.backendPid())
            webhook.commit()
            val deletion = request.get(10, TimeUnit.SECONDS)
            window(expirationFirst) shouldBe thirtyDaysAfter(deletion)
        }

        val requestFirst = seedUser(subscription = "premium_active")
        dataSource.otherSession().use { caller ->
            val deletion = requests.requestInTx(caller, requestFirst)
            val expiration = inBackground { expire(requestFirst) }
            caller.awaitWaiterOn(caller.backendPid())
            caller.commit()
            expiration.get(10, TimeUnit.SECONDS)
            window(requestFirst) shouldBe thirtyDaysAfter(deletion)
        }
        expectNoWarning(requestFirst)
    }

    "a restore that overlaps an expiration ends with 72 hours and one warning, whichever commits first" {
        val expirationFirst = seedUser(subscription = "premium_active")
        account.requestDeletion(expirationFirst)
        dataSource.otherSession().use { webhook ->
            events.applyStatus(webhook, expirationFirst, "free", PrivacyFlipAction.SCHEDULE_IF_PRIVATE)
            holdPrivacyWindow(webhook, expirationFirst) shouldBe true
            val restore = inBackground { account.cancelDeletion(expirationFirst) }
            webhook.awaitWaiterOn(webhook.backendPid())
            webhook.commit()
            restore.get(10, TimeUnit.SECONDS) shouldBe true
        }
        expectWindowIn72Hours(expirationFirst)
        expectOneWarning(expirationFirst)

        val restoreFirst = seedUser(subscription = "premium_active")
        account.requestDeletion(restoreFirst)
        dataSource.otherSession().use { caller ->
            requests.cancelInTx(caller, restoreFirst) { _, _ -> error("no window yet, so nobody is warned") } shouldBe true
            val expiration = inBackground { expire(restoreFirst) }
            caller.awaitWaiterOn(caller.backendPid())
            caller.commit()
            expiration.get(10, TimeUnit.SECONDS)
        }
        expectWindowIn72Hours(restoreFirst)
        expectOneWarning(restoreFirst)
    }

    "a request on an account that is already deleted leaves the tombstone alone" {
        val user = seedUser(window = "NOW() + INTERVAL '1 day'")
        account.requestDeletion(user)
        execute("UPDATE deletion_requests SET scheduled_hard_delete_at = NOW() WHERE user_id = '$user'")
        deletionWorker.execute()
        requests.scheduleAppleAccountDelete(user)
        window(user) shouldBe null
        optIn(user) shouldBe true
        expectNoWarning(user)
    }
})
