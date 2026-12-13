package id.nearyou.app.profile

import id.nearyou.app.auth.InMemoryTokenStore
import id.nearyou.app.auth.SessionInvalidator
import id.nearyou.app.data.block.BlockOutcome
import id.nearyou.app.data.block.BlockSubmitter
import id.nearyou.app.data.profile.SelfIdentity
import id.nearyou.app.data.profile.SelfProfileCache
import id.nearyou.app.data.report.ReportApiClient
import id.nearyou.app.data.report.ReportOutcome
import id.nearyou.app.data.report.ReportReasonCategory
import id.nearyou.app.data.report.ReportSubmitter
import id.nearyou.app.network.HttpClientFactory
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandler
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.time.Instant

private val JSON = headersOf("Content-Type", "application/json")

class ProfileRepositoryTest {
    private fun repo(
        selfProfileCache: SelfProfileCache = SelfProfileCache(),
        handler: MockRequestHandler,
    ): ProfileRepository {
        val client: HttpClient =
            HttpClientFactory.create(
                installTimeouts = false,
                apiBaseUrl = "http://test.local",
                tokenStore = InMemoryTokenStore(),
                sessionInvalidator = SessionInvalidator(InMemoryTokenStore()),
                engine = MockEngine(handler),
                installLogging = false,
                nowMillis = { 0L },
            )
        // The report path delegates to the shared ReportSubmitter (data/report/), wired here over the SAME
        // MockEngine so the profile report tests still exercise the full repo → submitter → api → wire
        // path end-to-end (the relocation's regression oracle; the USER target flows through). The block
        // path likewise delegates to the shared BlockSubmitter (data/block/ — mobile-block-from-content D2),
        // wired over the same MockEngine for the same end-to-end regression oracle.
        return ProfileRepository(
            ProfileApiClient(client),
            reportSubmitter = ReportSubmitter(ReportApiClient(client)),
            blockSubmitter = BlockSubmitter(client),
            selfProfileCache = selfProfileCache,
        )
    }

    private fun profileBody(
        userId: String,
        isSelf: Boolean,
        displayName: String = "Raka",
    ) = """{"userId":"$userId","username":"raka.jkt","displayName":"$displayName","followerCount":0,""" +
        """"followingCount":0,"isSelf":$isSelf,"followedByViewer":false,"isPremium":false}"""

    @Test
    fun `loadProfile writes the self profile through to the self cache`() =
        runTest {
            val cache = SelfProfileCache()
            repo(cache) { respond(profileBody("self-1", isSelf = true, displayName = "Raka Baru"), HttpStatusCode.OK, JSON) }
                .loadProfile("self-1")
            assertEquals(SelfIdentity("self-1", "raka.jkt", "Raka Baru"), cache.identityFor("self-1"))
        }

    @Test
    fun `loadProfile of another user or a failed read leaves the self cache untouched`() =
        runTest {
            val cache = SelfProfileCache()
            repo(cache) { respond(profileBody("u1", isSelf = false), HttpStatusCode.OK, JSON) }.loadProfile("u1")
            assertNull(cache.identityFor("u1"))

            repo(cache) { respond("", HttpStatusCode.InternalServerError) }.loadProfile("self-1")
            assertNull(cache.identityFor("self-1"))
        }

    @Test
    fun `loadProfile 200 maps to Loaded with the domain projection`() =
        runTest {
            val outcome =
                repo {
                    respond(
                        """
                        {"userId":"u1","username":"raka.jkt","displayName":"Raka","bio":null,"followerCount":3,
                         "followingCount":5,"postCount":1204,"joinedAt":"2026-02-14T03:00:00Z",
                         "locationCity":"Jakarta Selatan","isSelf":false,"followedByViewer":true,"isPremium":true}
                        """.trimIndent(),
                        HttpStatusCode.OK,
                        JSON,
                    )
                }.loadProfile("u1")
            val loaded = assertIs<ProfileOutcome.Loaded>(outcome)
            assertEquals("raka.jkt", loaded.profile.username)
            assertEquals(3, loaded.profile.followerCount)
            assertEquals(true, loaded.profile.isPremium)
            assertEquals(true, loaded.profile.followedByViewer)
            assertEquals(1204, loaded.profile.postCount)
            assertEquals("2026-02-14T03:00:00Z", loaded.profile.joinedAt)
            assertEquals("Jakarta Selatan", loaded.profile.locationCity)
        }

    @Test
    fun `loadProfile maps the self-only usernameLastChangedAt to an Instant and absent or malformed to null`() =
        runTest {
            fun body(extra: String) =
                """{"userId":"u1","username":"raka.jkt","displayName":"Raka","followerCount":0,"followingCount":0,
                   "isSelf":true,"followedByViewer":false,"isPremium":true$extra}"""

            suspend fun lastChanged(extra: String) =
                assertIs<ProfileOutcome.Loaded>(
                    repo { respond(body(extra), HttpStatusCode.OK, JSON) }.loadProfile("u1"),
                ).profile.usernameLastChangedAt
            assertEquals(Instant.parse("2026-10-01T08:00:00Z"), lastChanged(""","usernameLastChangedAt":"2026-10-01T08:00:00Z""""))
            assertNull(lastChanged(""))
            assertNull(lastChanged(""","usernameLastChangedAt":"not-a-date""""))
        }

    @Test
    fun `loadProfile constant 404 maps to the single NotFound - no per-cause branch`() =
        runTest {
            val outcome =
                repo { respond("""{"error":{"code":"user_not_found"}}""", HttpStatusCode.NotFound, JSON) }
                    .loadProfile("u1")
            assertEquals(ProfileOutcome.NotFound, outcome)
        }

    @Test
    fun `loadProfile 5xx maps to NetworkError`() =
        runTest {
            val outcome = repo { respond("", HttpStatusCode.InternalServerError) }.loadProfile("u1")
            assertEquals(ProfileOutcome.NetworkError, outcome)
        }

    @Test
    fun `follow 204 maps to Followed`() =
        runTest {
            assertEquals(FollowToggleOutcome.Followed, repo { respond("", HttpStatusCode.NoContent) }.follow("u1"))
        }

    @Test
    fun `follow constant 404 maps to TargetGone`() =
        runTest {
            val outcome =
                repo { respond("""{"error":{"code":"user_not_found"}}""", HttpStatusCode.NotFound, JSON) }.follow("u1")
            assertEquals(FollowToggleOutcome.TargetGone, outcome)
        }

    @Test
    fun `follow 429 maps to RateLimited with the retry-after`() =
        runTest {
            val outcome =
                repo {
                    respond(
                        """{"error":{"code":"rate_limited"}}""",
                        HttpStatusCode.TooManyRequests,
                        headersOf("Content-Type" to listOf("application/json"), "Retry-After" to listOf("90")),
                    )
                }.follow("u1")
            assertEquals(FollowToggleOutcome.RateLimited(90L), outcome)
        }

    @Test
    fun `unfollow 204 maps to Unfollowed`() =
        runTest {
            assertEquals(FollowToggleOutcome.Unfollowed, repo { respond("", HttpStatusCode.NoContent) }.unfollow("u1"))
        }

    @Test
    fun `block 204 maps to Blocked`() =
        runTest {
            assertEquals(BlockOutcome.Blocked, repo { respond("", HttpStatusCode.NoContent) }.block("u1"))
        }

    @Test
    fun `report 409 duplicate_report maps to Duplicate`() =
        runTest {
            val outcome =
                repo { respond("""{"error":{"code":"duplicate_report"}}""", HttpStatusCode.Conflict, JSON) }
                    .report("u1", ReportReasonCategory.SPAM, null)
            assertEquals(ReportOutcome.Duplicate, outcome)
        }

    @Test
    fun `report 409 with the stale reports_duplicate code does NOT map to Duplicate`() =
        runTest {
            // Guard against re-introducing the stale `reports.duplicate` code: a 409 carrying it is NOT
            // the shipped duplicate signal → it falls through to the retryable NetworkError, never Duplicate.
            val outcome =
                repo { respond("""{"error":{"code":"reports.duplicate"}}""", HttpStatusCode.Conflict, JSON) }
                    .report("u1", ReportReasonCategory.SPAM, null)
            assertEquals(ReportOutcome.NetworkError, outcome)
        }

    @Test
    fun `report 429 maps to RateLimited`() =
        runTest {
            val outcome =
                repo {
                    respond(
                        "",
                        HttpStatusCode.TooManyRequests,
                        headersOf("Retry-After", "60"),
                    )
                }.report("u1", ReportReasonCategory.OTHER, "note")
            assertEquals(ReportOutcome.RateLimited(60L), outcome)
        }
}
