package id.nearyou.app.infra.supabaserealtime

import io.github.jan.supabase.annotations.SupabaseInternal
import io.github.jan.supabase.logging.LogLevel
import io.github.jan.supabase.logging.SupabaseLoggingProcessor
import io.github.jan.supabase.realtime.RealtimeMessage
import io.github.jan.supabase.realtime.websocket.RealtimeWebsocket
import io.github.jan.supabase.realtime.websocket.RealtimeWebsocketFactory
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondOk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

private const val SECOND = 1_000L

/**
 * mobile-chat § "A failed token or join ends the realtime subscription". The real supabase-kt runs against a scripted server
 * and a virtual clock. An exception that nobody handles in the SDK's own scope ends the app on a phone; here runTest fails
 * the test on it.
 */
@OptIn(ExperimentalUuidApi::class, ExperimentalCoroutinesApi::class, SupabaseInternal::class)
class SubscriberRecoveryTest {
    private val conv = Uuid.parse("0c1f2e3d-4b5a-4697-8a8b-9c0d1e2f3a4b")
    private val server = FakeRealtimeServer()

    private val sdkLog = mutableListOf<String>()

    // The token requests so far, and what the next one does.
    private var tokenRequests = 0
    private var fetchToken: suspend () -> String = { "token-$tokenRequests" }

    @Test
    fun aFailedTokenOnARejoinEndsTheFlow() =
        runTest {
            val sub = subscribe()
            advanceTimeBy(1 * SECOND)
            assertEquals(1, server.joins.size)
            assertTrue(sub.job.isActive)

            fetchToken = { throw IllegalStateException("token endpoint down") }
            server.dropSocket()
            advanceTimeBy(20 * SECOND)

            assertEquals(2, tokenRequests, "the SDK reconnected and asked for a new token")
            assertEnded("token", sub)
            assertEquals(1, server.joins.size, "no join goes out without a token")
        }

    @Test
    fun aTokenTimeoutOnARejoinEndsTheFlow() =
        runTest {
            val sub = subscribe()
            advanceTimeBy(1 * SECOND)

            // A TimeoutCancellationException is a CancellationException: it must not pass for the collector's own cancel.
            fetchToken = { withTimeout(5 * SECOND) { awaitCancellation() } }
            server.dropSocket()
            advanceTimeBy(20 * SECOND)

            assertEnded("token", sub)
        }

    @Test
    fun aFailedTokenOnTheFirstJoinEndsTheFlow() =
        runTest {
            fetchToken = { throw IllegalStateException("token endpoint down") }
            val sub = subscribe()
            advanceTimeBy(1 * SECOND)

            assertEnded("token", sub)
            assertEquals(0, server.joins.size)
            assertFalse(server.socketOpen, "a failed subscription leaves no client behind")
        }

    @Test
    fun aTokenTimeoutOnTheFirstJoinEndsTheFlow() =
        runTest {
            fetchToken = { withTimeout(5 * SECOND) { awaitCancellation() } }
            val sub = subscribe()
            advanceTimeBy(6 * SECOND)

            assertEnded("token", sub)
        }

    // A decoding error can quote the response body, token included.
    @Test
    fun theFailureCarriesNothingFromTheProvider() =
        runTest {
            fetchToken = { throw IllegalStateException("text of the provider") }
            val sub = subscribe()
            advanceTimeBy(1 * SECOND)

            assertEnded("token", sub)
            assertFalse("text of the provider" in assertNotNull(sub.failure).stackTraceToString())
        }

    @Test
    fun aRefusedFirstJoinEndsTheFlowAndTheNextSubscriptionIsLive() =
        runTest {
            server.answerJoin = Answer.REFUSE
            val refused = subscribe()
            // The SDK's own retry would take two seconds just to begin.
            advanceTimeBy(2 * SECOND)
            assertEnded("refused", refused)
            assertEquals(1, server.joins.size, "the SDK does not retry on its own beside the caller")
            assertFalse(server.socketOpen)

            server.answerJoin = Answer.ACCEPT
            val next = subscribe()
            advanceTimeBy(1 * SECOND)
            server.broadcastMessage()
            advanceTimeBy(1 * SECOND)
            assertEquals("halo", (next.events.single() as ChatMessageInbound).content)
            assertTrue(next.job.isActive)
        }

    @Test
    fun aRefusedRejoinEndsTheFlow() =
        runTest {
            val sub = subscribe()
            advanceTimeBy(1 * SECOND)

            server.answerJoin = Answer.REFUSE
            server.dropSocket()
            advanceTimeBy(20 * SECOND)

            assertEquals(2, server.joins.size)
            assertEnded("refused", sub)
        }

    @Test
    fun aJoinWithoutAnAnswerEndsTheFlow() =
        runTest {
            server.answerJoin = Answer.NONE
            val sub = subscribe()
            advanceTimeBy(20 * SECOND)
            assertNull(sub.failure, "a slow answer is still waited for")
            advanceTimeBy(20 * SECOND)
            assertEnded("no_answer", sub)
        }

    // The SDK's join after the reconnect would be the first one it completes, so nobody would load what was sent meanwhile.
    @Test
    fun aDropBeforeTheFirstJoinEndsTheFlow() =
        runTest {
            fetchToken = {
                delay(12 * SECOND)
                "slow-token"
            }
            val sub = subscribe()
            advanceTimeBy(1 * SECOND)
            server.dropSocket()
            advanceTimeBy(30 * SECOND)

            assertEnded("dropped_before_join", sub)
            assertEquals(0, server.joins.size, "the token request of the lost socket sends no join on the new one")
        }

    @Test
    fun aDropBeforeTheJoinIsAnsweredEndsTheFlow() =
        runTest {
            server.answerJoin = Answer.NONE
            val sub = subscribe()
            advanceTimeBy(5 * SECOND)
            server.answerJoin = Answer.ACCEPT
            server.dropSocket()
            advanceTimeBy(20 * SECOND)

            assertEnded("dropped_before_join", sub)
            assertEquals(1, server.joins.size)
        }

    @Test
    fun aDropBeforeARejoinIsAnsweredEndsTheFlow() =
        runTest {
            val sub = subscribe()
            advanceTimeBy(1 * SECOND)
            server.answerJoin = Answer.NONE
            server.dropSocket()
            advanceTimeBy(10 * SECOND)
            assertEquals(2, server.joins.size)

            server.answerJoin = Answer.ACCEPT
            server.dropSocket()
            advanceTimeBy(20 * SECOND)

            assertEnded("dropped_before_join", sub)
            assertEquals(2, server.joins.size)
        }

    @Test
    fun aSlowTokenIsWaitedFor() =
        runTest {
            fetchToken = {
                delay(20 * SECOND)
                "slow-token"
            }
            val sub = subscribe()
            advanceTimeBy(25 * SECOND)
            assertTrue(sub.job.isActive)
            assertEquals("slow-token", server.joins.single().payload["access_token"]?.jsonPrimitive?.content)
        }

    @Test
    fun aTokenThatNeverComesEndsTheFlow() =
        runTest {
            fetchToken = { awaitCancellation() }
            val sub = subscribe()
            advanceTimeBy(40 * SECOND)
            assertEnded("token", sub)
            assertEquals(0, server.joins.size)
        }

    @Test
    fun aChannelTheServerClosesEndsTheFlow() =
        runTest {
            val sub = subscribe()
            advanceTimeBy(60 * SECOND)
            assertTrue(sub.job.isActive)

            // As seen on staging when a token expired: an error message, then the close. The socket stays open.
            server.push(
                "system",
                """{"message":"Token has expired 0 seconds ago","status":"error","extension":"system","channel":"conversation:$conv"}""",
            )
            server.push("phx_close", "{}")
            advanceTimeBy(5 * SECOND)

            assertEnded("closed", sub)
        }

    @Test
    fun aBareCloseEndsTheFlow() =
        runTest {
            val sub = subscribe()
            advanceTimeBy(60 * SECOND)

            server.push("phx_close", "{}")
            advanceTimeBy(5 * SECOND)

            assertEnded("closed", sub)
        }

    // What Phoenix sends when the process behind the channel crashes.
    @Test
    fun aChannelErrorEndsTheFlow() =
        runTest {
            val sub = subscribe()
            advanceTimeBy(60 * SECOND)

            server.push("phx_error", "{}")
            advanceTimeBy(5 * SECOND)

            assertEnded("closed", sub)
        }

    @Test
    fun anUnreadableMessageEndsTheFlowWithoutQuotingIt() =
        runTest {
            val sub = subscribe()
            advanceTimeBy(1 * SECOND)

            server.push("broadcast", """{"type":"broadcast","event":"chat_message","payload":{"id":7,"content":"rahasia"}}""")
            advanceTimeBy(1 * SECOND)

            assertEnded("unreadable", sub)
            assertEquals(emptyList(), sub.events, "an event would shorten the caller's pause again")
            assertFalse("rahasia" in assertNotNull(sub.failure).stackTraceToString())
        }

    @Test
    fun bothEventsArriveOnOnePrivateChannel() =
        runTest {
            val sub = subscribe()
            advanceTimeBy(1 * SECOND)
            val join = server.joins.single()
            assertEquals("realtime:conversation:$conv", join.topic)
            assertEquals("true", join.payload["config"]?.jsonObject?.get("private")?.jsonPrimitive?.content)

            server.broadcastMessage()
            server.push(
                "broadcast",
                """{"type":"broadcast","event":"read_receipt","payload":{"conversation_id":"$conv",""" +
                    """"reader_id":"1a2b3c4d-5e6f-4a7b-8c9d-0e1f2a3b4c5d","read_through":"2026-12-22T03:04:05.123456Z"}}""",
            )
            advanceTimeBy(1 * SECOND)
            assertEquals("halo", (sub.events.first() as ChatMessageInbound).content)
            assertEquals(conv, (sub.events.last() as ReadReceiptInbound).conversationId)
            assertEquals(2, sub.events.size)
        }

    @Test
    fun aDropThatTheSdkRepairsStaysOnOneSubscription() =
        runTest {
            val sub = subscribe()
            advanceTimeBy(1 * SECOND)
            server.connectTime = 3 * SECOND
            server.dropSocket()
            advanceTimeBy(20 * SECOND)
            server.broadcastMessage()
            advanceTimeBy(1 * SECOND)

            assertEquals(ChatRealtimeRejoined, sub.events.first())
            assertEquals("halo", (sub.events.last() as ChatMessageInbound).content)
            assertEquals(2, sub.events.size)
            assertEquals(listOf("token-1", "token-2"), server.joins.map { it.payload["access_token"]?.jsonPrimitive?.content })
            assertTrue(sub.job.isActive)
        }

    // A phone that changes networks: nothing says that the socket is gone, only the heartbeat goes unanswered.
    @Test
    fun aSilentSocketIsReplacedOnTheSameSubscription() =
        runTest {
            val sub = subscribe()
            advanceTimeBy(1 * SECOND)
            server.silenceSocket()
            advanceTimeBy(90 * SECOND)

            assertEquals(2, server.connects)
            assertEquals(listOf<ChatRealtimeEvent>(ChatRealtimeRejoined), sub.events)
            assertTrue(sub.job.isActive)
        }

    @Test
    fun aThreadOpenedOfflineJoinsOnceAndReportsIt() =
        runTest {
            server.reachable = false
            val sub = subscribe()
            advanceTimeBy(60 * SECOND)
            assertTrue(sub.job.isActive, "without a network the SDK keeps trying the socket")
            assertEquals(0, tokenRequests)
            assertEquals(listOf("chat_realtime_socket_not_open"), sub.log)

            server.reachable = true
            advanceTimeBy(20 * SECOND)
            assertEquals(1, server.joins.size, "a second join on the same socket makes the server close the first")
            assertEquals(listOf<ChatRealtimeEvent>(ChatRealtimeRejoined), sub.events, "the caller's first load is old by now")

            server.broadcastMessage()
            advanceTimeBy(1 * SECOND)
            assertEquals("halo", (sub.events.last() as ChatMessageInbound).content)
            assertTrue(sub.job.isActive)
        }

    @Test
    fun cancellingTheCollectorClosesTheSocketAndStopsTheSdk() =
        runTest {
            val sub = subscribe()
            advanceTimeBy(1 * SECOND)
            sub.job.cancel()
            advanceTimeBy(60 * SECOND)
            assertCancelled(sub)
        }

    // Opening a thread and leaving it at once.
    @Test
    fun cancellingDuringTheTokenRequestIsNoFailure() =
        runTest {
            fetchToken = { awaitCancellation() }
            val sub = subscribe()
            advanceTimeBy(1 * SECOND)
            sub.job.cancel()
            advanceTimeBy(60 * SECOND)
            assertCancelled(sub)
        }

    // The SDK builds its log lines itself, so the only way to keep a token out of them is to have none.
    @Test
    fun theSdkLogsNothing() =
        runTest {
            server.sendFails = true
            val sub = subscribe()
            advanceTimeBy(20 * SECOND)
            assertEquals(1, server.joins.size, "a join was sent and failed")
            assertEnded("dropped_before_join", sub)
            assertEquals(emptyList(), sdkLog)
        }

    /** The flow failed, so its collector can start over, and the log says why and nothing else. */
    private fun assertEnded(
        reason: String,
        sub: Subscription,
    ) {
        assertNotNull(sub.failure)
        assertEquals(listOf("chat_realtime_ended: reason=$reason"), sub.log)
    }

    /** Nothing is left of the client, and nothing is reported. */
    private fun assertCancelled(sub: Subscription) {
        assertFalse(server.socketOpen)
        assertEquals(1, server.connects)
        assertNull(sub.failure)
        assertEquals(emptyList(), sub.log)
    }

    private class Subscription {
        val events = mutableListOf<ChatRealtimeEvent>()
        val log = mutableListOf<String>()
        var failure: Throwable? = null
        lateinit var job: Job
    }

    private fun TestScope.subscribe(): Subscription {
        val tokens =
            RealtimeTokenProvider {
                tokenRequests++
                fetchToken()
            }
        val sub = Subscription()
        val subscriber = SupabaseChatRealtimeSubscriber("http://realtime.test", "anon-key", tokens, diagnosticLog = { sub.log += it })
        val events =
            subscriber.conversationEvents(
                conv,
                configureClient = {
                    httpEngine = MockEngine { respondOk() }
                    coroutineDispatcher = StandardTestDispatcher(testScheduler)
                    defaultLoggingFactory = { minimum -> RecordingLog(minimum, sdkLog) }
                },
                configureRealtime = { websocketFactory = server },
            )
        sub.job =
            backgroundScope.launch {
                try {
                    events.collect { sub.events += it }
                } catch (e: CancellationException) {
                    // As the caller does: a cancellation is never a failure to recover from.
                    throw e
                } catch (e: IllegalStateException) {
                    sub.failure = e
                }
            }
        return sub
    }
}

private class RecordingLog(
    private val minimum: LogLevel,
    private val lines: MutableList<String>,
) : SupabaseLoggingProcessor {
    override fun isEnabled(level: LogLevel): Boolean = level >= minimum

    override fun processLog(
        level: LogLevel,
        tag: String,
        throwable: Throwable?,
        message: String,
    ) {
        lines += message
    }
}

private enum class Answer { ACCEPT, REFUSE, NONE }

/** The server side of the websocket, as Supabase Realtime (Phoenix) behaves on the wire. */
@OptIn(SupabaseInternal::class)
private class FakeRealtimeServer : RealtimeWebsocketFactory {
    var reachable = true
    var connectTime = 0L
    var sendFails = false
    var answerJoin = Answer.ACCEPT
    var connects = 0
        private set
    val joins = mutableListOf<RealtimeMessage>()
    val socketOpen: Boolean get() = socket?.hasIncomingMessages == true
    private var socket: Socket? = null

    override suspend fun create(url: String): RealtimeWebsocket {
        connects++
        delay(connectTime)
        check(reachable) { "no network" }
        return Socket().also { socket = it }
    }

    fun dropSocket() {
        socket?.toClient?.close(IllegalStateException("connection reset"))
    }

    /** The socket stays open, but nothing passes any more. */
    fun silenceSocket() {
        socket?.silent = true
    }

    fun push(
        event: String,
        payload: String,
    ) {
        socket?.toClient?.trySend(message(joins.last().topic, event, payload))
    }

    /** Like the server, it reaches only a socket that has joined. */
    fun broadcastMessage() {
        if (socket?.joined != true) return
        push(
            "broadcast",
            """{"type":"broadcast","event":"chat_message","payload":{"id":"3c4d5e6f-7a8b-4c9d-8e0f-2a3b4c5d6e7f",""" +
                """"conversation_id":"0c1f2e3d-4b5a-4697-8a8b-9c0d1e2f3a4b","sender_id":"1a2b3c4d-5e6f-4a7b-8c9d-0e1f2a3b4c5d",""" +
                """"content":"halo","created_at":"2026-12-22T03:04:05.123456Z"}}""",
        )
    }

    private fun message(
        topic: String,
        event: String,
        payload: String,
        ref: String? = null,
    ) = RealtimeMessage(topic, event, Json.parseToJsonElement(payload).jsonObject, ref)

    private inner class Socket : RealtimeWebsocket {
        val toClient = Channel<RealtimeMessage>(Channel.UNLIMITED)
        var silent = false
        private var open = true
        var joined = false
            private set

        override val hasIncomingMessages: Boolean get() = open

        override suspend fun receive(): RealtimeMessage = toClient.receive()

        override suspend fun send(message: RealtimeMessage) {
            if (silent) return
            if (message.event == "phx_join") joins += message
            check(!sendFails) { "broken pipe" }
            when (message.event) {
                "phx_join" -> {
                    val duplicate = joined
                    joined = answerJoin == Answer.ACCEPT
                    when (answerJoin) {
                        Answer.ACCEPT -> reply(message, """{"status":"ok","response":{"postgres_changes":[]}}""")
                        Answer.REFUSE -> reply(message, """{"status":"error","response":{"reason":"MissingPartition"}}""")
                        Answer.NONE -> Unit
                    }
                    // For a second join on the same socket Phoenix answers, then closes the channel it already held.
                    if (duplicate) toClient.trySend(message(message.topic, "phx_close", "{}"))
                }
                "phx_leave" -> {
                    joined = false
                    reply(message, """{"status":"ok","response":{}}""")
                }
                "heartbeat" -> reply(message, """{"status":"ok","response":{}}""")
            }
        }

        private fun reply(
            to: RealtimeMessage,
            payload: String,
        ) {
            toClient.trySend(message(to.topic, "phx_reply", payload, to.ref))
        }

        override suspend fun blockUntilDisconnect() = Unit

        override fun disconnect() {
            open = false
            toClient.close()
        }
    }
}
