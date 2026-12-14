package id.nearyou.app.chat

import id.nearyou.app.infra.supabaserealtime.EmbeddedPostSnapshot
import kotlinx.serialization.Serializable

/**
 * The post a timeline card's send action carries into the chat thread (`mobile-post-card-send-message`):
 * the thread shows it above the input and the next send embeds it ([postId] → `embedded_post_id`). It rides
 * `ChatThreadRoute.pendingEmbed` as a nested value (not a `NavKey`, so no `SerializersModule` entry).
 * [snapshot] is the coordinate-free, UUID-free display projection the server's own `embedded_post_snapshot`
 * uses (author handle + display name, content, city, timestamps) — the same public post fields
 * `PostDetailRoute` already persists — and renders the preview + the optimistic bubble's card.
 */
@Serializable
data class PendingPostEmbed(
    val postId: String,
    val snapshot: EmbeddedPostSnapshot,
)
