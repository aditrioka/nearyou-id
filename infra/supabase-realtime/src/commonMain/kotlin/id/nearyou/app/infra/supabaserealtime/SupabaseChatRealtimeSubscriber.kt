package id.nearyou.app.infra.supabaserealtime

import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.SupabaseClientBuilder
import io.github.jan.supabase.createSupabaseClient
import io.github.jan.supabase.logging.LogLevel
import io.github.jan.supabase.realtime.Realtime
import io.github.jan.supabase.realtime.RealtimeChannel
import io.github.jan.supabase.realtime.broadcastFlow
import io.github.jan.supabase.realtime.channel
import io.github.jan.supabase.realtime.realtime
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.datetime.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/**
 * mobile-chat-screen — the supabase-kt-backed implementation of [ChatRealtimeSubscriber] (design D1/D2).
 * This is the ONLY production source file in the codebase permitted to import the supabase-kt vendor SDK
 * (`io.github.jan.supabase.*`); the vendor-free [ChatRealtimeSubscriber] / [ChatMessageInbound] /
 * [RealtimeTokenProvider] seam lives alongside it so `:mobile:app` consumes the interface type without
 * the vendor symbol reaching its compile classpath (CLAUDE.md invariant #16 — no vendor SDK import
 * outside `:infra:*`).
 *
 * **Channel + private RLS.** The backend publishes to the realtime TOPIC `conversation:<lowercase-uuid>`
 * with `private = true` (see `:infra:supabase` `SupabaseBroadcastChatClient` — it constructs the
 * `realtime:conversation:<uuid>` identifier and strips the `realtime:` prefix to derive the topic the
 * V15 `participants_can_subscribe` RLS policy evaluates). supabase-kt's [channel] takes that bare topic
 * (`conversation:<uuid>`) and prepends `realtime:` internally, so the on-wire channel identifier is the
 * canonical `realtime:conversation:<uuid>` (`chat-realtime-broadcast` § Channel name format). The channel
 * is opened `isPrivate = true` so Supabase enforces the participant RLS policy against the HS256 token.
 *
 * **Token + reconnect (design D4).** The Supabase client is created with an `accessToken` provider that
 * calls [tokenProvider] (`RealtimeTokenApiClient` in `:mobile:app`, which hits `GET /api/v1/realtime/token`).
 * supabase-kt invokes this provider for every join, so a transport drop re-fetches a FRESH HS256 token before
 * the rejoin rather than reusing a near-expiry one. The token is never persisted or logged — it lives only for
 * the lifetime of the socket connection inside the SDK.
 *
 * **Failures.** The SDK repairs a socket that drops after the join. These end the flow with a [SubscriptionEnded], and
 * the caller starts over: a failed token and a socket that drops before the join is done ([JoinToken]), a join refused
 * or without an answer, a channel the server closed, as it does when the token expires ([failWhenNotJoined]), and a
 * message that cannot be decoded.
 *
 * **Lifecycle.** [subscribe] returns a cold [Flow]: collecting it creates the client, joins the channel,
 * and emits each inbound `chat_message` and `read_receipt` broadcast (one join, both events, merged by
 * [realtimeEvents]), plus [ChatRealtimeRejoined] on each rejoin after a drop ([rejoins]); cancelling
 * collection runs the `finally` block which closes the client (tearing down the channel + socket).
 */
@OptIn(ExperimentalUuidApi::class)
class SupabaseChatRealtimeSubscriber(
    private val supabaseUrl: String,
    private val supabaseKey: String,
    private val tokenProvider: RealtimeTokenProvider,
    // No default: a forgotten wiring would hide why the chat has no live messages.
    private val diagnosticLog: (String) -> Unit,
) : ChatRealtimeSubscriber {
    override fun subscribe(conversationId: Uuid): Flow<ChatRealtimeEvent> = conversationEvents(conversationId)

    /** [subscribe] with the test's hooks: a scripted socket instead of the network, and a virtual clock. */
    internal fun conversationEvents(
        conversationId: Uuid,
        configureClient: SupabaseClientBuilder.() -> Unit = {},
        configureRealtime: Realtime.Config.() -> Unit = {},
    ): Flow<ChatRealtimeEvent> =
        flow {
            val joinToken = JoinToken(tokenProvider)
            val client = createClient(joinToken, configureClient, configureRealtime)
            try {
                val channel =
                    client.channel(channelTopic(conversationId)) {
                        // Private channel → Supabase evaluates the V15 participants_can_subscribe RLS
                        // policy against the HS256 token's `sub` before authorizing the subscription.
                        isPrivate = true
                    }
                // Both events ride the one channel, joined once. broadcastFlow is a cold callbackFlow: each listener
                // registers when realtimeEvents collects it, beside the join. A broadcast before the join is missed;
                // the next resync or load brings it back.
                // The raw `payload` objects are decoded by realtimeEvents (vendor-free, unit-tested).
                val messages = channel.broadcastFlow<JsonObject>(BROADCAST_EVENT)
                val receipts = channel.broadcastFlow<JsonObject>(READ_RECEIPT_EVENT)
                client.realtime.connect()
                // Without a network the SDK keeps trying the socket and then joins every channel itself. A join of our own
                // would be a second one, and the server closes the first.
                val socketOpen = client.realtime.status.value == Realtime.Status.CONNECTED
                if (!socketOpen) diagnosticLog("chat_realtime_socket_not_open")
                // The SDK's reconnect first sets every channel UNSUBSCRIBED, then rejoins (SUBSCRIBING,
                // SUBSCRIBED). The drop lasts its reconnect delay (seconds), so the turn back to SUBSCRIBED is
                // never conflated away.
                val joined =
                    channel.status
                        .map { it == RealtimeChannel.Status.SUBSCRIBED }
                        // The caller's load is old, or failed, by the time of a late first join: report that one too.
                        .onStart { if (!socketOpen) emit(true) }
                emitAll(
                    merge(
                        // A decoding error can quote the message.
                        realtimeEvents(messages, receipts).catch { throw SubscriptionEnded(EndReason.UNREADABLE) },
                        rejoins(joined),
                        // Beside the others, not before them: a failed token leaves this call waiting until it is cancelled.
                        flow { if (socketOpen) channel.subscribe() },
                        flow { joinToken.failure.await() },
                        flow { failWhenNotJoined(client.realtime.status, channel.status, joinToken) },
                    ),
                )
            } catch (ended: SubscriptionEnded) {
                diagnosticLog(checkNotNull(ended.message))
                throw ended
            } finally {
                // Closes the realtime socket and stops the SDK's scope. close() is a suspend function that never
                // suspends in 3.6.0, so it also runs on collection cancellation (route popped / ViewModel cleared).
                // A socket still opening at that moment is not closed: Ktor finishes its handshake (design § Risks).
                client.close()
            }
        }

    private fun createClient(
        joinToken: JoinToken,
        configureClient: SupabaseClientBuilder.() -> Unit,
        configureRealtime: Realtime.Config.() -> Unit,
    ): SupabaseClient =
        createSupabaseClient(supabaseUrl = supabaseUrl, supabaseKey = supabaseKey) {
            // Custom JWT provider: supabase-kt calls this for every join, so each rejoin
            // fetches a fresh realtime token (design D4). We are NOT using the GoTrue/Auth module —
            // the HS256 companion token from the backend is the only credential the socket needs.
            accessToken = { joinToken.fetch() }
            // The SDK builds its log lines itself. Without a log, neither a token nor message text can end up in one.
            defaultLogLevel = LogLevel.NONE
            install(Realtime) {
                // The SDK repairs sockets; every other failure is ours (failWhenNotJoined). So a refused join gets no retry
                // of the SDK's own, which would block its message loop, and a closed channel does not take the socket with
                // it, which would look like a drop.
                maxAttempts = 1
                disconnectOnNoSubscriptions = false
                configureRealtime()
            }
            configureClient()
        }

    private fun channelTopic(conversationId: Uuid): String = "$CHANNEL_TOPIC_PREFIX$conversationId"

    companion object {
        /** Broadcast event name — MUST match the publisher's `BROADCAST_EVENT` (`:infra:supabase`). */
        const val BROADCAST_EVENT: String = "chat_message"

        /** Read-receipt event name — MUST match the publisher's `READ_RECEIPT_EVENT` (`:infra:supabase`). */
        const val READ_RECEIPT_EVENT: String = "read_receipt"

        /** Topic prefix supabase-kt receives; it prepends `realtime:` to form the wire identifier. */
        const val CHANNEL_TOPIC_PREFIX: String = "conversation:"
    }
}

/** Why a subscription ended. The name is all that is logged. */
private enum class EndReason { TOKEN, REFUSED, NO_ANSWER, DROPPED_BEFORE_JOIN, CLOSED, UNREADABLE }

/**
 * Ends the flow, so that the caller loads again and subscribes again. Not a CancellationException: the caller takes that
 * for its own cancellation. No cause: a decoding error can quote what it read, a token or a message.
 */
private class SubscriptionEnded(
    reason: EndReason,
) : IllegalStateException("chat_realtime_ended: reason=${reason.name.lowercase()}")

/**
 * The SDK's token source for one subscription. The SDK calls [fetch] in its own scope for a rejoin, where an exception has
 * no handler and ends the app. So [fetch] never throws: it reports through [failure] and waits to be cancelled.
 */
private class JoinToken(
    private val provider: RealtimeTokenProvider,
) {
    val failure = CompletableDeferred<Nothing>()

    /** What a join under way waits for: its token, then the server's answer. Null when no join is under way. */
    val waitingFor = MutableStateFlow<EndReason?>(null)

    suspend fun fetch(): String {
        val reason =
            if (waitingFor.getAndUpdate { EndReason.TOKEN } != null) {
                // The socket dropped before the last join was done, and that join's token request may still send it: two
                // joins on one socket. If it was the first join, nobody would reload after the new one either.
                EndReason.DROPPED_BEFORE_JOIN
            } else {
                try {
                    return provider.fetchToken().also { waitingFor.value = EndReason.NO_ANSWER }
                } catch (_: Throwable) {
                    // A timeout inside the provider is a CancellationException too. After our own cancellation nobody reads this.
                    EndReason.TOKEN
                }
            }
        failure.completeExceptionally(SubscriptionEnded(reason))
        awaitCancellation()
    }
}

/**
 * A join, token request included, gets this long. One token attempt may take 15 s, and a cold start of our server 16.5 s.
 * After some drops the SDK itself ends the wait at 15 s (design § Risks).
 */
private val JOIN_LIMIT = 30.seconds

/** The SDK changes the status of the socket and of the channel one after the other; this bridges the moment in between. */
private val STATUS_GRACE = 1.seconds

/** Throws [SubscriptionEnded] when the socket is open and the channel is neither joined nor joining, or joins too long. */
private suspend fun failWhenNotJoined(
    socket: Flow<Realtime.Status>,
    channel: Flow<RealtimeChannel.Status>,
    joinToken: JoinToken,
) {
    combine(socket, channel, ::Pair).collectLatest { (socketNow, channelNow) ->
        val waitingFor = joinToken.waitingFor
        when {
            channelNow == RealtimeChannel.Status.SUBSCRIBED -> waitingFor.value = null
            // The SDK reconnects and joins again on its own.
            socketNow != Realtime.Status.CONNECTED -> Unit
            channelNow == RealtimeChannel.Status.SUBSCRIBING -> {
                delay(JOIN_LIMIT)
                throw SubscriptionEnded(waitingFor.value ?: EndReason.NO_ANSWER)
            }
            else -> {
                delay(STATUS_GRACE)
                throw SubscriptionEnded(if (waitingFor.value != null) EndReason.REFUSED else EndReason.CLOSED)
            }
        }
    }
}

/**
 * The realtime broadcast `payload`, mirroring the 9-key snake_case wire owned by the
 * `chat-realtime-broadcast` capability (verified against the publisher's `payloadFor` in
 * `:infra:supabase` `SupabaseBroadcastChatClient`). The three `embedded_*` keys are decoded into the
 * vendor-free [ChatMessageInbound] embed fields (chat-embedded-posts); the snapshot JsonElement is
 * decoded to the plain [EmbeddedPostSnapshot] model at this boundary (design D7). `redaction_reason`
 * is intentionally NOT declared — it is never on the wire. [content] is `null` when the message is
 * redacted ([redactedAt] non-null).
 */
@Serializable
internal data class RealtimeBroadcastPayload(
    val id: String,
    @SerialName("conversation_id") val conversationId: String,
    @SerialName("sender_id") val senderId: String,
    val content: String? = null,
    @SerialName("created_at") val createdAt: String,
    @SerialName("redacted_at") val redactedAt: String? = null,
    @SerialName("embedded_post_id") val embeddedPostId: String? = null,
    @SerialName("embedded_post_snapshot") val embeddedPostSnapshot: JsonElement? = null,
    @SerialName("embedded_post_edit_id") val embeddedPostEditId: String? = null,
)

/** Lenient JSON for decoding the broadcast payloads and the embedded-post snapshot at the infra boundary. */
private val embeddedSnapshotJson = Json { ignoreUnknownKeys = true }

/** The `read_receipt` payload: exactly the three keys the publisher writes. */
@Serializable
internal data class ReadReceiptPayload(
    @SerialName("conversation_id") val conversationId: String,
    @SerialName("reader_id") val readerId: String,
    @SerialName("read_through") val readThrough: String,
)

/**
 * The per-event decode and the merge of one channel's two broadcast flows, in arrival order. Vendor-free,
 * so it is unit-tested with plain flows. A `read_receipt` payload that does not parse is dropped and
 * logged without its values; it never ends the flow or stops `chat_message` events. A `chat_message`
 * payload decodes exactly as before this event existed.
 */
@OptIn(ExperimentalUuidApi::class)
internal fun realtimeEvents(
    messages: Flow<JsonObject>,
    receipts: Flow<JsonObject>,
): Flow<ChatRealtimeEvent> =
    merge(
        messages.map { embeddedSnapshotJson.decodeFromJsonElement(RealtimeBroadcastPayload.serializer(), it).toInbound() },
        receipts.mapNotNull { it.toReadReceiptOrNull() },
    )

/**
 * One [ChatRealtimeRejoined] each time [joined] turns true again after its first true (the first join, which
 * the caller's own first-page load runs just before). Vendor-free, so it is unit-tested with plain flows.
 */
internal fun rejoins(joined: Flow<Boolean>): Flow<ChatRealtimeRejoined> =
    flow {
        var everJoined = false
        joined.distinctUntilChanged().collect { now ->
            if (!now) return@collect
            if (everJoined) emit(ChatRealtimeRejoined)
            everJoined = true
        }
    }

@OptIn(ExperimentalUuidApi::class)
private fun JsonObject.toReadReceiptOrNull(): ReadReceiptInbound? =
    try {
        val payload = embeddedSnapshotJson.decodeFromJsonElement(ReadReceiptPayload.serializer(), this)
        ReadReceiptInbound(
            conversationId = Uuid.parse(payload.conversationId),
            readerId = Uuid.parse(payload.readerId),
            readThrough = kotlin.time.Instant.parse(payload.readThrough),
        )
    } catch (e: IllegalArgumentException) {
        // SerializationException and the Uuid / Instant parse failures are all IllegalArgumentException.
        println("event=chat_read_receipt_dropped error_class=${e::class.simpleName}")
        null
    }

@OptIn(ExperimentalUuidApi::class)
internal fun RealtimeBroadcastPayload.toInbound(): ChatMessageInbound =
    ChatMessageInbound(
        id = Uuid.parse(id),
        conversationId = Uuid.parse(conversationId),
        senderId = Uuid.parse(senderId),
        // The publisher already nulls content on a redacted row; pass it through (null when redacted).
        content = content,
        createdAt = Instant.parse(createdAt),
        redactedAt = redactedAt?.let { Instant.parse(it) },
        embeddedPostId = embeddedPostId?.let { Uuid.parse(it) },
        embeddedPostSnapshot =
            embeddedPostSnapshot?.takeIf { it != JsonNull }?.let {
                embeddedSnapshotJson.decodeFromJsonElement(EmbeddedPostSnapshot.serializer(), it)
            },
        embeddedPostEditId = embeddedPostEditId?.let { Uuid.parse(it) },
    )
