package id.nearyou.app.infra.supabaserealtime

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/** mobile-chat § "ChatRealtimeSubscriber is a vendor-SDK-free seam": the pure decode + merge of one channel's two events. */
@OptIn(ExperimentalUuidApi::class)
class RealtimeEventsTest {
    private val conv = Uuid.parse("0c1f2e3d-4b5a-4697-8a8b-9c0d1e2f3a4b")
    private val sender = Uuid.parse("1a2b3c4d-5e6f-4a7b-8c9d-0e1f2a3b4c5d")
    private val reader = Uuid.parse("2b3c4d5e-6f7a-4b8c-9d0e-1f2a3b4c5d6e")
    private val messageId = Uuid.parse("3c4d5e6f-7a8b-4c9d-8e0f-2a3b4c5d6e7f")

    private fun obj(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private val message =
        obj(
            """{"id":"$messageId","conversation_id":"$conv","sender_id":"$sender","content":"halo",""" +
                """"created_at":"2026-12-22T03:04:05.123456Z","redacted_at":null,"embedded_post_id":null,""" +
                """"embedded_post_snapshot":null,"embedded_post_edit_id":null}""",
        )

    private fun receipt(readThrough: String) = obj("""{"conversation_id":"$conv","reader_id":"$reader","read_through":"$readThrough"}""")

    @Test
    fun bothEventKindsArriveOnOneSubscription() =
        runTest {
            // The message arrives first, the receipt a moment later (virtual time).
            val events =
                realtimeEvents(
                    messages = flow { emit(message) },
                    receipts =
                        flow {
                            delay(10)
                            emit(receipt("2026-12-22T03:04:05.123456Z"))
                        },
                ).toList()

            assertEquals(2, events.size)
            assertEquals(messageId, (events[0] as ChatMessageInbound).id)
            assertEquals(
                ReadReceiptInbound(conv, readerId = reader, readThrough = Instant.parse("2026-12-22T03:04:05.123456Z")),
                events[1],
            )
        }

    @Test
    fun aMalformedReadReceiptPayloadIsDropped() =
        runTest {
            val good = receipt("2026-12-22T03:04:06Z")
            val events =
                realtimeEvents(
                    messages =
                        flow {
                            delay(10)
                            emit(message)
                        },
                    receipts =
                        flow {
                            emit(receipt("not-a-time"))
                            delay(20)
                            emit(good)
                        },
                ).toList()

            assertEquals(2, events.size)
            assertEquals(messageId, (events[0] as ChatMessageInbound).id)
            assertEquals(Instant.parse("2026-12-22T03:04:06Z"), (events[1] as ReadReceiptInbound).readThrough)
        }

    @Test
    fun onlyAJoinAfterADropIsARejoin() =
        runTest {
            // Before the first join, the first join, a repeat, a drop that holds for a while, the rejoin, and a second drop.
            val joined = flow { listOf(false, true, true, false, false, true, false, true).forEach { emit(it) } }
            assertEquals(listOf(ChatRealtimeRejoined, ChatRealtimeRejoined), rejoins(joined).toList())
        }

    // chat-realtime-join-recovery: the subscriber puts a true in front when the first join came late.
    @Test
    fun aLateFirstJoinCountsAsARejoin() =
        runTest {
            assertEquals(listOf(ChatRealtimeRejoined), rejoins(flow { listOf(true, false, true).forEach { emit(it) } }).toList())
        }

    @Test
    fun theFirstJoinAloneIsNoRejoin() =
        runTest {
            assertEquals(emptyList(), rejoins(flow { emit(true) }).toList())
            assertEquals(emptyList(), rejoins(flow { listOf(false, true, true).forEach { emit(it) } }).toList())
        }
}
