package id.nearyou.app.infra.supabaserealtime

import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.SupabaseClientBuilder
import io.github.jan.supabase.createSupabaseClient
import io.github.jan.supabase.realtime.Realtime
import io.github.jan.supabase.realtime.RealtimeChannel
import io.github.jan.supabase.realtime.broadcastFlow
import io.github.jan.supabase.realtime.channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.merge
import kotlinx.datetime.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/**
 * mobile-chat-screen — the supabase-kt-backed implementation of [ChatRealtimeSubscriber] (design D1/D2).
 * This is the ONLY source file in the codebase permitted to import the supabase-kt vendor SDK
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
 * supabase-kt invokes this provider on every (re)connection of the realtime socket, so a transport drop
 * re-fetches a FRESH HS256 token before the rejoin rather than reusing a near-expiry one. The token is
 * never persisted or logged — it lives only for the lifetime of the socket connection inside the SDK.
 *
 * **Lifecycle.** [subscribe] returns a cold [Flow]: collecting it creates the client, joins the channel,
 * and emits each inbound `chat_message` and `read_receipt` broadcast (one join, both events, merged by
 * [realtimeEvents]), plus [ChatRealtimeRejoined] on each rejoin after a drop ([rejoins]); cancelling
 * collection runs the `finally` block which closes the client (tearing down the channel + socket). The
 * flow never completes on its own.
 */
@OptIn(ExperimentalUuidApi::class)
class SupabaseChatRealtimeSubscriber(
    private val supabaseUrl: String,
    private val supabaseKey: String,
    private val tokenProvider: RealtimeTokenProvider,
) : ChatRealtimeSubscriber {
    override fun subscribe(conversationId: Uuid): Flow<ChatRealtimeEvent> = conversationEvents(conversationId)

    /** [subscribe] with the test's hooks: a scripted socket instead of the network, and a virtual clock. */
    internal fun conversationEvents(
        conversationId: Uuid,
        configureClient: SupabaseClientBuilder.() -> Unit = {},
        configureRealtime: Realtime.Config.() -> Unit = {},
    ): Flow<ChatRealtimeEvent> =
        flow {
            val client = createClient(configureClient, configureRealtime)
            try {
                val channel =
                    client.channel(channelTopic(conversationId)) {
                        // Private channel → Supabase evaluates the V15 participants_can_subscribe RLS
                        // policy against the HS256 token's `sub` before authorizing the subscription.
                        isPrivate = true
                    }
                // Both events ride the one channel, joined once. broadcastFlow is a cold callbackFlow: each listener
                // registers when realtimeEvents collects it, just after the join (as before). A broadcast in that
                // moment is missed like one sent before the join; the next resync or load brings it back.
                // The raw `payload` objects are decoded by realtimeEvents (vendor-free, unit-tested).
                val messages = channel.broadcastFlow<JsonObject>(BROADCAST_EVENT)
                val receipts = channel.broadcastFlow<JsonObject>(READ_RECEIPT_EVENT)
                channel.subscribe()
                // The SDK's reconnect first sets every channel UNSUBSCRIBED, then rejoins (SUBSCRIBING,
                // SUBSCRIBED). The drop lasts its reconnect delay (seconds), so the turn back to SUBSCRIBED is
                // never conflated away.
                val joined = channel.status.map { it == RealtimeChannel.Status.SUBSCRIBED }
                emitAll(merge(realtimeEvents(messages, receipts), rejoins(joined)))
            } finally {
                // Non-suspend teardown: closing the client unsubscribes every channel + closes the
                // realtime socket. Runs on collection cancellation (route popped / ViewModel cleared).
                client.close()
            }
        }

    private fun createClient(
        configureClient: SupabaseClientBuilder.() -> Unit,
        configureRealtime: Realtime.Config.() -> Unit,
    ): SupabaseClient =
        createSupabaseClient(supabaseUrl = supabaseUrl, supabaseKey = supabaseKey) {
            // Custom JWT provider: supabase-kt calls this on every (re)connection, so each rejoin
            // fetches a fresh realtime token (design D4). We are NOT using the GoTrue/Auth module —
            // the HS256 companion token from the backend is the only credential the socket needs.
            accessToken = { tokenProvider.fetchToken() }
            install(Realtime) { configureRealtime() }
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
