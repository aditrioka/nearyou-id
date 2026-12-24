## ADDED Requirements

### Requirement: The Notifikasi header stays readable at large text sizes

The title "Notifikasi" and the "mark all read" action SHALL share one line, at its two ends, while both fit. When they do not fit, the action SHALL move to the line below the title. The title SHALL stay on one line at every system text size, shrinking only when it alone is wider than the screen. At normal text size the header SHALL look as it did before this rule.

#### Scenario: The action moves below the title

- **WHEN** Notifikasi with at least one row is shown at a text size where the title and "Tandai semua dibaca" do not fit side by side
- **THEN** the title is one whole line AND the action is below it

#### Scenario: Normal text size is unchanged

- **WHEN** the same screen is shown at font scale 1.0
- **THEN** the title and the action share one line, the title at the start and the action at the end

## MODIFIED Requirements

### Requirement: Response DTOs mirror the SHIPPED notifications wire

`NotificationsApiClient` SHALL define `@Serializable` response DTOs whose wire field names match the **shipped** backend serialization in `backend/ktor/src/main/kotlin/id/nearyou/app/notifications/NotificationRoutes.kt` (`NotificationListResponse` / `NotificationDto`) — which is **mixed-case, NOT uniformly snake_case**; the `in-app-notifications` spec describes the same wire. The mobile DTOs MUST follow that shipped source. Specifically:
- `NotificationDto`: bare (camelCase, no `@SerialName`) `id` (String), `type` (String); `@SerialName` snake_case `actor_user_id` (String?, nullable), `actor_username` (String?, nullable, default null), `actor_display_name` (String?, nullable, default null), `target_type` (String?, nullable), `target_id` (String?, nullable), `body_data` (a non-null JSON object — the backend defaults absent/invalid to `{}`; the DTO field is non-nullable), `created_at` (String), `read_at` (String?, nullable).
- `NotificationListResponse`: `items: List<NotificationDto>`, `@SerialName("next_cursor") nextCursor: String? = null` where `next_cursor` is an **opaque base64url token** (NOT an ISO timestamp).
- The unread-count response DTO SHALL parse `{ "count": <Long> }` (NOT `unread_count`); the read-all response DTO SHALL parse `{ "marked_read": <Int> }` (NOT `marked`).

The shared `Json` (`ignoreUnknownKeys = true`, `explicitNulls = false`) SHALL be reused; `next_cursor` and the nullable fields MUST tolerate absence.

#### Scenario: Full notification shape parses against the shipped mixed-case wire

- **GIVEN** a MockEngine returning a 200 body whose item uses the SHIPPED wire keys (`id`, `type` bare; `actor_user_id`, `target_type`, `target_id`, `body_data`, `created_at`, `read_at` snake) plus top-level `next_cursor`
- **WHEN** the response is parsed
- **THEN** parsing succeeds AND the parsed item exposes `type`, `actorUserId`, `bodyData`, `createdAt`, and `readAt` AND `nextCursor` is present

#### Scenario: Other field names do NOT populate — regression guard

- **GIVEN** a MockEngine returning an unread-count body `{ "unread_count": 3 }` and a read-all body `{ "marked": 5 }` (names an earlier version of the spec used, NOT the shipped wire)
- **THEN** the parsed unread-count DTO's `count` is absent/default (the `unread_count` key does not populate it) AND the parsed read-all DTO's `marked_read` is absent/default — a fixture MUST use the shipped keys (`count`, `marked_read`) so this regression cannot slip in

#### Scenario: body_data is non-null and absent next_cursor tolerated

- **GIVEN** a MockEngine returning an item with `body_data` present as `{}` and a top-level body with no `next_cursor`
- **THEN** parsing succeeds AND `bodyData` is a non-null empty JSON object AND `nextCursor` is null

#### Scenario: Actor identity fields parse when present and default to null when absent

- **GIVEN** a MockEngine returning one item with `actor_username = "bob_x"` and `actor_display_name = "Bob Builder"` and a second item with neither key (the masked / system case)
- **WHEN** the response is parsed
- **THEN** the first item exposes `actorUsername = "bob_x"` and `actorDisplayName = "Bob Builder"` AND the second item's `actorUsername` and `actorDisplayName` are null AND parsing does not fail
