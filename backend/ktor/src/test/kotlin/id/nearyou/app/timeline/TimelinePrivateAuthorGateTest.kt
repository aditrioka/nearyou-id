package id.nearyou.app.timeline

import id.nearyou.app.TestDb
import id.nearyou.app.admin.postedits.PostEditsTestSupport
import id.nearyou.app.common.Cursor
import id.nearyou.app.infra.repo.JdbcPostsFollowingRepository
import id.nearyou.app.infra.repo.JdbcPostsGlobalRepository
import id.nearyou.app.infra.repo.JdbcPostsTimelineRepository
import io.kotest.assertions.withClue
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import java.sql.Timestamp
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * The private gate on the signed-in timelines (`private-profile` § "Private-profile read-hiding is limited to the
 * listed gates"): an effectively private author's post is listed only to the author and their followers.
 *
 * Every case runs against Nearby AND Global through the real services, so the two feeds cannot drift apart. Posts
 * are dated tomorrow so they top the shared test database, and each feed read carries an older public control post:
 * a feed that is empty for some other reason cannot pass an "absent" check.
 */
@Tags("database")
class TimelinePrivateAuthorGateTest : StringSpec({
    val dataSource = TestDb.runtimePool()
    val nearby = NearbyTimelineService(JdbcPostsTimelineRepository(dataSource))
    val global = GlobalTimelineService(JdbcPostsGlobalRepository(dataSource))
    val following = FollowingTimelineService(JdbcPostsFollowingRepository(dataSource))
    val tomorrow = Instant.now().truncatedTo(ChronoUnit.MICROS).plus(1, ChronoUnit.DAYS)
    val seededUsers = mutableListOf<UUID>()

    // Both feeds behind one shape: (viewer, cursor) -> (post ids, next cursor).
    val feeds: Map<String, suspend (UUID, Cursor?) -> Pair<List<UUID>, Cursor?>> =
        mapOf(
            "Nearby" to { viewer, cursor ->
                nearby.nearby(viewer, PostEditsTestSupport.LAT, PostEditsTestSupport.LON, 20_000, cursor)
                    .let { page -> page.rows.map { it.id } to page.nextCursor }
            },
            "Global" to { viewer, cursor ->
                global.global(viewer, cursor).let { page -> page.rows.map { it.id } to page.nextCursor }
            },
        )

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
        deleted: Boolean = false,
    ): UUID {
        val id = PostEditsTestSupport.seedUser(dataSource)
        seededUsers += id
        execute(
            "UPDATE users SET private_profile_opt_in = ?, subscription_status = ?, privacy_flip_scheduled_at = ?, " +
                "deleted_at = ? WHERE id = ?",
            optIn,
            subscription,
            flipAt?.let(Timestamp::from),
            if (deleted) Timestamp.from(Instant.now()) else null,
            id,
        )
        return id
    }

    fun privateAuthor() = seedUser(optIn = true, subscription = "premium_active")

    /** [order] 0 is the newest. */
    fun seedPost(
        author: UUID,
        order: Long = 0,
    ): UUID = PostEditsTestSupport.seedPost(dataSource, author, createdAt = tomorrow.minusSeconds(order))

    fun follow(
        follower: UUID,
        followee: UUID,
    ) = execute("INSERT INTO follows (follower_id, followee_id) VALUES (?, ?)", follower, followee)

    /** Checks on both feeds whether [viewer] gets [post]; the older [control] post must always be there. */
    suspend fun expectListed(
        viewer: UUID,
        post: UUID,
        control: UUID,
        listed: Boolean,
        clue: String,
    ) = feeds.forEach { (feed, read) ->
        val ids = read(viewer, null).first
        withClue("$feed, $clue: control post") { (control in ids) shouldBe true }
        withClue("$feed, $clue") { (post in ids) shouldBe listed }
    }

    afterTest {
        seededUsers.forEach {
            PostEditsTestSupport.deletePostsByAuthor(dataSource, it)
            PostEditsTestSupport.deleteUser(dataSource, it)
        }
        seededUsers.clear()
    }
    afterSpec { dataSource.close() }

    "a private author's post is hidden from a non-follower, and listed to a follower and to the author" {
        val control = seedPost(seedUser(), order = 60)
        val author = privateAuthor()
        val post = seedPost(author)
        val follower = seedUser().also { follow(it, author) }
        expectListed(seedUser(), post, control, listed = false, clue = "non-follower")
        expectListed(follower, post, control, listed = true, clue = "follower")
        expectListed(author, post, control, listed = true, clue = "the author")
    }

    "only the viewer's own follow opens the gate" {
        val control = seedPost(seedUser(), order = 60)
        val author = privateAuthor()
        val post = seedPost(author)
        // The author follows the viewer, and someone else follows the author: neither is the viewer's follow.
        val viewer = seedUser().also { follow(author, it) }
        follow(seedUser(), author)
        expectListed(viewer, post, control, listed = false, clue = "followed by the author")
    }

    "following opens the gate and unfollowing closes it again" {
        val control = seedPost(seedUser(), order = 60)
        val author = privateAuthor()
        val post = seedPost(author)
        val viewer = seedUser()
        follow(viewer, author)
        expectListed(viewer, post, control, listed = true, clue = "after follow")
        execute("DELETE FROM follows WHERE follower_id = ? AND followee_id = ?", viewer, author)
        expectListed(viewer, post, control, listed = false, clue = "after unfollow")
    }

    "every effectively private state hides, including billing retry and the 72-hour window" {
        val control = seedPost(seedUser(), order = 60)
        val inTwoDays = Instant.now().plus(2, ChronoUnit.DAYS)
        mapOf(
            "Premium" to privateAuthor(),
            "Premium in billing retry" to seedUser(optIn = true, subscription = "premium_billing_retry"),
            "lapsed, inside the 72-hour window" to seedUser(optIn = true, flipAt = inTwoDays),
        ).forEach { (state, author) ->
            val post = seedPost(author)
            expectListed(seedUser(), post, control, listed = false, clue = "$state, non-follower")
            expectListed(seedUser().also { follow(it, author) }, post, control, listed = true, clue = "$state, follower")
        }
    }

    "an author whose privacy does not apply is listed to everyone" {
        val control = seedPost(seedUser(), order = 60)
        mapOf(
            "Free with a stale opt-in" to seedUser(optIn = true),
            "lapsed, window over" to seedUser(optIn = true, flipAt = Instant.now().minusSeconds(60)),
            "Premium without the opt-in" to seedUser(subscription = "premium_active"),
        ).forEach { (state, author) ->
            expectListed(seedUser(), seedPost(author), control, listed = true, clue = state)
        }
    }

    "a deleted account's posts stay listed unless the account was private" {
        val control = seedPost(seedUser(), order = 60)
        val publicPost = seedPost(seedUser(deleted = true))
        val privatePost = seedPost(seedUser(optIn = true, subscription = "premium_active", deleted = true))
        expectListed(seedUser(), publicPost, control, listed = true, clue = "deleted public account")
        expectListed(seedUser(), privatePost, control, listed = false, clue = "deleted private account")
    }

    "a block still hides a private author from a follower" {
        val control = seedPost(seedUser(), order = 60)
        val author = privateAuthor()
        val post = seedPost(author)
        val viewer = seedUser().also { follow(it, author) }
        execute("INSERT INTO user_blocks (blocker_id, blocked_id) VALUES (?, ?)", author, viewer)
        expectListed(viewer, post, control, listed = false, clue = "blocked follower")
    }

    "hidden posts shorten no page and break no cursor" {
        val viewer = seedUser()
        val public = seedUser()
        val hidden = privateAuthor()
        // 35 listed posts with a hidden one before each, so hidden rows sit on both sides of the page boundary.
        val listed =
            (0L until 35L).map { i ->
                seedPost(hidden, order = 2 * i)
                seedPost(public, order = 2 * i + 1)
            }
        feeds.forEach { (feed, read) ->
            withClue(feed) {
                val (first, cursor) = read(viewer, null)
                first shouldBe listed.take(30)
                val (second, _) = read(viewer, cursor.shouldNotBeNull())
                second.take(5) shouldBe listed.drop(30)
            }
        }
    }

    "Following needs no gate: it lists a private author only while the viewer follows them" {
        val author = privateAuthor()
        val post = seedPost(author)
        val viewer = seedUser()

        suspend fun ids() = following.following(viewer, null).rows.map { it.id }
        ids() shouldBe emptyList()
        follow(viewer, author)
        ids() shouldBe listOf(post)
        execute("DELETE FROM follows WHERE follower_id = ? AND followee_id = ?", viewer, author)
        ids() shouldBe emptyList()
    }
})
