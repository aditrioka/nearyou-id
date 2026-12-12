## MODIFIED Requirements

### Requirement: A notification row renders a per-type icon container, an unread tint and dot, and a day/time label

Each notification row SHALL render the frame-4 row anatomy:
- a leading **40dp circular icon container** holding a filled 20dp Material glyph (`painterResource(Res.drawable.*)`, decorative `contentDescription = null`), test-tagged `"$NOTIFICATION_TYPE_ICON_TAG:<kind>"`;
- the type-keyed copy (`bodyMedium`, `onSurface` for read and unread rows alike) and the excerpt, which is clipped to one line with an ellipsis, both keyed as in § "Notification row renders type-keyed actor-named copy…";
- a **time label** under them: `labelSmall`, the compact relative age of `createdAt` per `mobile-design-system` § "Post and notification times render as relative ages" (frame 4's "5 mnt" / "1 j" / "Kemarin" / "2 hr"), with `now` taken from the screen's injectable `Clock`. The conversation-list `relativeDayTimeLabel` idiom (clock time today, short weekday this week) is no longer used here;
- when unread, a `surfaceContainerLow` row tint plus a trailing 8dp **primary** dot (`NOTIFICATION_UNREAD_DOT_TAG`). This replaces the previous leading coral dot.

The icon is chosen by a pure `notificationIconKind(type)` carried on the projected row as `iconKind`. Colours come only from theme tokens:

| Kind | Types | Glyph | Container / content |
|---|---|---|---|
| `LIKE` | `post_liked` | `ic_post_like_filled` | `locationPinContainer` / `locationPin` |
| `REPLY` | `post_replied` | `ic_mode_comment` | `primaryContainer` / `onPrimaryContainer` |
| `FOLLOW` | `followed` | `ic_person_add_filled` | `secondaryContainer` / `onSecondaryContainer` |
| `CHAT` | `chat_message`, `chat_message_redacted` | `ic_chat_bubble` | `tertiaryContainer` / `onTertiaryContainer` |
| `HIDDEN` | `post_auto_hidden` | `ic_visibility_off` | `warningContainer` / `onWarningContainer` |
| `MODERATION` | `account_action_applied` | `ic_block` | `warningContainer` / `onWarningContainer` |
| `PRIVACY` | `privacy_flip_warning` | `ic_privacy_shield` | `warningContainer` / `onWarningContainer` |
| `PREMIUM` | `subscription_billing_issue`, `subscription_expired` | `ic_workspace_premium` | `premiumBadgeContainer` / `premiumBadge` |
| `GENERIC` | every other type, incl. unknown future values | `ic_nav_notifications_filled` | `surfaceContainerHigh` / `onSurfaceVariant` |

#### Scenario: The projection maps each type family to its icon kind

- **WHEN** `notificationIconKind` is evaluated for `post_liked`, `post_replied`, `followed`, `chat_message_redacted`, `post_auto_hidden`, `subscription_expired`, and `some_future_type`
- **THEN** it returns `LIKE`, `REPLY`, `FOLLOW`, `CHAT`, `HIDDEN`, `PREMIUM`, and `GENERIC` respectively

#### Scenario: Each row renders its type icon container

- **GIVEN** a loaded inbox with a `post_liked` row and a `followed` row
- **WHEN** the screen renders
- **THEN** a node tagged `"$NOTIFICATION_TYPE_ICON_TAG:LIKE"` and a node tagged `"$NOTIFICATION_TYPE_ICON_TAG:FOLLOW"` exist

#### Scenario: A row from the previous calendar day shows Kemarin

- **GIVEN** a row whose `created_at` is one day before the injected clock's `now`
- **WHEN** the screen renders
- **THEN** the row shows "Kemarin"

#### Scenario: The projection carries the row's created_at

- **WHEN** an item with `created_at = "2026-12-10T08:00:00Z"` is projected
- **THEN** its `NotificationRow.createdAt` is `"2026-12-10T08:00:00Z"`

#### Scenario: A recent row shows its age in minutes

- **GIVEN** a row whose `created_at` is 5 minutes before the injected clock's `now`
- **WHEN** the screen renders
- **THEN** the row shows "5 mnt" AND no clock time ("HH.mm") for that row
