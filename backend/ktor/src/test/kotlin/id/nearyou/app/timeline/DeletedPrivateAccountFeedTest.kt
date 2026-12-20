package id.nearyou.app.timeline

import id.nearyou.app.TestDb
import id.nearyou.app.account.AccountHardDeleteWorker
import id.nearyou.app.admin.PrivacyFlipWorker
import id.nearyou.app.admin.auth.withAuditLogImmutabilityBypassed
import id.nearyou.app.admin.postedits.PostEditsTestSupport
import id.nearyou.app.infra.r2.NoOpObjectStore
import id.nearyou.app.infra.repo.JdbcNotificationRepository
import id.nearyou.app.infra.repo.JdbcPostsGlobalRepository
import id.nearyou.app.infra.repo.JdbcPostsGuestRepository
import id.nearyou.app.infra.repo.JdbcPostsTimelineRepository
import id.nearyou.app.infra.repo.JdbcProfilePostsRepository
import id.nearyou.app.infra.repo.JdbcSinglePostRepository
import id.nearyou.app.notifications.DbNotificationEmitter
import id.nearyou.app.notifications.NoopNotificationDispatcher
import id.nearyou.app.subscription.SubscriptionEventRepository
import id.nearyou.app.subscription.SubscriptionService
import id.nearyou.app.user.PrivateProfileRepository
import io.kotest.assertions.withClue
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.sql.Timestamp
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * The posts of an account that was private when it was deleted stay hidden for good (#718,
 * `account-hard-delete-worker`). Deletion, subscription events and the privacy flip all go through the real
 * worker and services, because the gate reads columns that each of them can write.
 *
 * Time passes by moving the stored window into the past. Posts are dated tomorrow so they top the shared test
 * database, and every read carries an older public control post: an empty feed cannot pass an "absent" check.
 */
@Tags("database")
class DeletedPrivateAccountFeedTest : StringSpec({
    val dataSource = autoClose(TestDb.runtimePool())
    val nearby = NearbyTimelineService(JdbcPostsTimelineRepository(dataSource))
    val global = GlobalTimelineService(JdbcPostsGlobalRepository(dataSource))
    val guest = JdbcPostsGuestRepository(dataSource)
    val profilePosts = JdbcProfilePostsRepository(dataSource)
    val deletionWorker = AccountHardDeleteWorker(dataSource, deletionLogStore = NoOpObjectStore)
    val flipWorker = PrivacyFlipWorker(dataSource)
    val subscriptions =
        SubscriptionService(
            dataSource = dataSource,
            repository = SubscriptionEventRepository(),
            notifications = DbNotificationEmitter(JdbcNotificationRepository(dataSource)),
            dispatcher = NoopNotificationDispatcher(),
        )
    val tomorrow = Instant.now().truncatedTo(ChronoUnit.MICROS).plus(1, ChronoUnit.DAYS)
    val seededUsers = mutableListOf<UUID>()

    fun execute(
        sql: String,
        vararg args: Any?,
    ) = dataSource.connection.use { conn ->
        conn.prepareStatement(sql).use { ps ->
            args.forEachIndexed { i, arg -> ps.setObject(i + 1, arg) }
            ps.executeUpdate()
        }
    }

    fun seedUser(
        optIn: Boolean = false,
        subscription: String = "free",
        flipAt: Instant? = null,
    ): UUID {
        val id = PostEditsTestSupport.seedUser(dataSource)
        seededUsers += id
        execute(
            "UPDATE users SET private_profile_opt_in = ?, subscription_status = ?, privacy_flip_scheduled_at = ? WHERE id = ?",
            optIn,
            subscription,
            flipAt?.let(Timestamp::from),
            id,
        )
        return id
    }

    fun seedPost(
        author: UUID,
        order: Long = 0,
    ): UUID = PostEditsTestSupport.seedPost(dataSource, author, createdAt = tomorrow.minusSeconds(order))

    fun like(
        viewer: UUID,
        post: UUID,
    ) = execute("INSERT INTO post_likes (post_id, user_id) VALUES (?, ?)", post, viewer)

    suspend fun delete(user: UUID) {
        val request = UUID.randomUUID()
        execute(
            "INSERT INTO deletion_requests (id, user_id, scheduled_hard_delete_at, source) VALUES (?, ?, NOW(), 'user')",
            request,
            user,
        )
        deletionWorker.executeImmediate(request) shouldBe true
    }

    suspend fun event(
        type: String,
        user: UUID,
    ) = subscriptions.process(
        SubscriptionService.IncomingEvent(type, "rc_${UUID.randomUUID()}", user, null, null, null, null),
    ) shouldBe SubscriptionService.Result.Ok

    /** More than 72 hours pass: a stored window is over, and the hourly worker has run. */
    suspend fun windowPasses(user: UUID) {
        execute("UPDATE users SET privacy_flip_scheduled_at = privacy_flip_scheduled_at - INTERVAL '4 days' WHERE id = ?", user)
        flipWorker.execute()
    }

    /** One author with a post, a viewer who liked it, and a public control post the viewer liked too. */
    class Scene(val author: UUID, val post: UUID, val viewer: UUID, val control: UUID)

    fun scene(author: UUID): Scene {
        val control = seedPost(seedUser(), order = 60)
        val post = seedPost(author)
        val viewer = seedUser()
        like(viewer, control)
        like(viewer, post)
        return Scene(author, post, viewer, control)
    }

    /** Checks Nearby, Global and the liked list of a viewer. The guest feed never shows a deleted account. */
    suspend fun Scene.expect(
        listed: Boolean,
        clue: String,
        viewer: UUID = this.viewer,
    ) {
        val reads =
            buildMap {
                put("Nearby", nearby.nearby(viewer, PostEditsTestSupport.LAT, PostEditsTestSupport.LON, 20_000, null).rows.map { it.id })
                put("Global", global.global(viewer, null).rows.map { it.id })
                put("liked list", profilePosts.likedPosts(viewer, null, null, 30).map { it.row.id })
            }
        reads.forEach { (read, ids) ->
            withClue("$read, $clue: control post") { (control in ids) shouldBe true }
            withClue("$read, $clue") { (post in ids) shouldBe listed }
        }
        val guestIds = guest.newest(30).map { it.id }
        withClue("guest feed, $clue: control post") { (control in guestIds) shouldBe true }
        withClue("guest feed, $clue") { (post in guestIds) shouldBe false }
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
            execute("DELETE FROM deletion_requests WHERE user_id = ?", it)
            execute("DELETE FROM subscription_events WHERE user_id = ?", it)
            PostEditsTestSupport.deletePostsByAuthor(dataSource, it)
        }
        seededUsers.forEach { PostEditsTestSupport.deleteUser(dataSource, it) }
        seededUsers.clear()
    }

    "a private account's posts stay hidden when its Premium ends after the deletion" {
        listOf("premium_active", "premium_billing_retry").forEach { status ->
            val scene = scene(seedUser(optIn = true, subscription = status))
            val follower = seedUser()
            execute("INSERT INTO follows (follower_id, followee_id) VALUES (?, ?)", follower, scene.author)
            listOf(scene.post, scene.control).forEach { like(follower, it) }

            delete(scene.author)
            scene.expect(listed = false, clue = "$status, right after the deletion")
            event("EXPIRATION", scene.author)
            windowPasses(scene.author)
            scene.expect(listed = false, clue = "$status, long after the Premium ended")
            scene.expect(listed = false, clue = "$status, former follower", viewer = follower)
        }
    }

    "an account deleted inside its 72-hour window stays hidden after the window is over" {
        val scene = scene(seedUser(optIn = true, flipAt = Instant.now().plus(1, ChronoUnit.DAYS)))
        delete(scene.author)
        scene.expect(listed = false, clue = "inside the window")
        windowPasses(scene.author)
        scene.expect(listed = false, clue = "after the window")
    }

    "a renewal and another expiration after the deletion change nothing" {
        val scene = scene(seedUser(optIn = true, subscription = "premium_active"))
        delete(scene.author)
        event("EXPIRATION", scene.author)
        windowPasses(scene.author)
        event("RENEWAL", scene.author)
        scene.expect(listed = false, clue = "renewed")
        event("EXPIRATION", scene.author)
        windowPasses(scene.author)
        scene.expect(listed = false, clue = "expired again")
    }

    "a deleted public account's posts stay listed" {
        mapOf(
            "never private" to seedUser(),
            "Premium without the opt-in" to seedUser(subscription = "premium_active"),
            "Free with an old opt-in" to seedUser(optIn = true),
            "window over" to seedUser(optIn = true, flipAt = Instant.now().minusSeconds(60)),
        ).forEach { (state, author) ->
            val scene = scene(author)
            delete(author)
            event("EXPIRATION", author)
            windowPasses(author)
            // The guest feed shows no deleted account, so only the signed-in reads can list it.
            scene.expect(listed = true, clue = state)
        }
    }

    "an account deleted before this rule, with its Premium long over, is hidden" {
        listOf(null, Instant.now().minus(9, ChronoUnit.DAYS)).forEach { flipAt ->
            val scene = scene(seedUser(optIn = true, flipAt = flipAt))
            execute("UPDATE users SET deleted_at = NOW() - INTERVAL '10 days' WHERE id = ?", scene.author)
            scene.expect(listed = false, clue = "window $flipAt")
        }
    }

    "a post of a deleted private account still opens by its id" {
        val scene = scene(seedUser(optIn = true, subscription = "premium_active"))
        delete(scene.author)
        val row = JdbcSinglePostRepository(dataSource).findById(scene.viewer, scene.post)
        row?.authorDisplayName shouldBe "Akun Dihapus"
    }

    "a settings write that arrives after the deletion changes nothing" {
        val settings = PrivateProfileRepository(dataSource)
        val private = scene(seedUser(optIn = true, subscription = "premium_active"))
        delete(private.author)
        settings.updatePrivateProfile(private.author, privateProfile = false)
        private.expect(listed = false, clue = "late opt-out")

        val public = scene(seedUser())
        delete(public.author)
        settings.updatePrivateProfile(public.author, privateProfile = true)
        public.expect(listed = true, clue = "late opt-in")
    }
})
