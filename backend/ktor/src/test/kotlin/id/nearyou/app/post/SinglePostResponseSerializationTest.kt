package id.nearyou.app.post

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlinx.serialization.json.Json

/**
 * Pins the [SinglePostResponse] wire to the shipped timeline post DTO's mixed-case convention
 * (`city_name` / `liked_by_viewer` / `reply_count` snake_case; the rest bare camelCase) and the
 * PR #128 casing-drift negative guard. No DB — pure serializer behavior.
 */
class SinglePostResponseSerializationTest : StringSpec({

    // Mirror production ContentNegotiation.
    val json =
        Json {
            explicitNulls = false
            ignoreUnknownKeys = true
        }

    "6.1 serializes with the mixed-case keys (snake city_name/liked_by_viewer/reply_count/like_count; camel rest)" {
        val encoded =
            json.encodeToString(
                SinglePostResponse.serializer(),
                SinglePostResponse(
                    id = "11111111-1111-1111-1111-111111111111",
                    authorUserId = "22222222-2222-2222-2222-222222222222",
                    authorUsername = "raka.jkt",
                    authorDisplayName = "Raka Pratama",
                    authorIsPremium = false,
                    content = "halo",
                    cityName = "Jakarta Selatan",
                    createdAt = "2026-01-01T00:00:00Z",
                    likedByViewer = true,
                    replyCount = 5,
                    likeCount = 0,
                    followedByViewer = false,
                ),
            )
        // snake_case keys
        encoded shouldContain "\"city_name\""
        encoded shouldContain "\"liked_by_viewer\""
        encoded shouldContain "\"reply_count\""
        // feed-like-count: no default, so a zero is on the wire too
        encoded shouldContain "\"like_count\":0"
        // bare camelCase keys
        encoded shouldContain "\"id\""
        // mobile-block-from-content D1: the author UUID at timeline-wire parity (bare camelCase)
        encoded shouldContain "\"authorUserId\""
        encoded shouldNotContain "\"author_user_id\""
        encoded shouldContain "\"authorUsername\""
        encoded shouldContain "\"authorDisplayName\""
        encoded shouldContain "\"content\""
        encoded shouldContain "\"createdAt\""
        // the snake-mapped fields MUST NOT also appear in camelCase
        encoded shouldNotContain "\"cityName\""
        encoded shouldNotContain "\"likedByViewer\""
        encoded shouldNotContain "\"replyCount\""
        encoded shouldNotContain "\"likeCount\""
        // distanceM is null in v1 → omitted under explicitNulls = false
        encoded shouldNotContain "distanceM"
        // editedAt null (never-edited post) → omitted under explicitNulls = false
        encoded shouldNotContain "editedAt"
        // isAuthor defaults to false → omitted at its default under encodeDefaults = false (like distanceM);
        // a non-author single-post-read carries no isAuthor key (the client SinglePostDto defaults it false).
        encoded shouldNotContain "isAuthor"
        // followedByViewer has NO default, so `false` is always on the wire (the client reads an absent key as
        // "unknown" and hides the post-detail follow toggle) — bare camelCase, never snake_case.
        encoded shouldContain "\"followedByViewer\":false"
        encoded shouldNotContain "followed_by_viewer"
        // content-author-premium: no default either, so `false` is on the wire.
        encoded shouldContain "\"authorIsPremium\":false"
        encoded shouldNotContain "author_is_premium"
    }

    "6.3 editedAt serializes bare camelCase when present, and binds only from editedAt" {
        val encoded =
            json.encodeToString(
                SinglePostResponse.serializer(),
                SinglePostResponse(
                    id = "p1",
                    authorUserId = "a1",
                    authorUsername = "u",
                    authorDisplayName = "D",
                    authorIsPremium = true,
                    content = "c",
                    cityName = "Jakarta",
                    createdAt = "2026-01-01T00:00:00Z",
                    editedAt = "2026-01-01T00:05:00Z",
                    likedByViewer = false,
                    replyCount = 0,
                    likeCount = 0,
                    isAuthor = true,
                    followedByViewer = true,
                ),
            )
        // bare camelCase key (like createdAt), NOT snake_case
        encoded shouldContain "\"editedAt\""
        encoded shouldNotContain "\"edited_at\""
        // isAuthor IS serialized when true (non-default) — the author-own case
        encoded shouldContain "\"isAuthor\":true"
        encoded shouldContain "\"followedByViewer\":true"
        // negative guard: a snake_case edited_at decoy does NOT bind — only the camelCase key binds
        val decoded =
            json.decodeFromString(
                SinglePostResponse.serializer(),
                """{"id":"p1","authorUserId":"a1","authorUsername":"u","authorDisplayName":"D","authorIsPremium":false,"content":"c",""" +
                    """"city_name":"Jakarta","createdAt":"t","edited_at":"WRONG_SNAKE",""" +
                    """"editedAt":"2026-01-01T00:05:00Z","liked_by_viewer":false,""" +
                    """"reply_count":0,"like_count":0,"followedByViewer":false}""",
            )
        decoded.editedAt shouldBe "2026-01-01T00:05:00Z"
    }

    "6.2 negative guard — camelCase cityName does NOT bind (only @SerialName(\"city_name\") binds)" {
        // A decoy camelCase `cityName` alongside the real snake_case `city_name`: the camelCase key
        // is an unknown field (ignored), so `cityName` binds ONLY from `city_name`.
        val body =
            """{"id":"p1","authorUserId":"a1","authorUsername":"u","authorDisplayName":"D","authorIsPremium":false,"content":"c",""" +
                """"cityName":"WRONG_CAMEL","city_name":"Jakarta","createdAt":"t",""" +
                """"liked_by_viewer":false,"reply_count":0,"like_count":0,"followedByViewer":false}"""
        val dto = json.decodeFromString(SinglePostResponse.serializer(), body)
        dto.cityName shouldBe "Jakarta"
    }
})
