## Why

The admin panel's flag and word-list editors do not work on a server with real Remote Config credentials, and request paths read flags from Google without a cache.

- **Editors.** Google sends the template's `ETag` only on a gzip response. The panel did not ask for gzip, so it had no version to publish against. It then showed every flag as OFF and every list as empty.
- **Flag reads.** Google allows 60 template reads per minute for the whole project. Likes, replies, chat, search, post edits and username changes each used one per request. `docs/11` § 3.3 already asks for our Redis cache here.
- **Switches.** A switched-off feature must stay off when a read fails.

## What Changes

- **The editors work.** The panel asks for gzip and unpacks the answer. A failed read has its own message, separate from missing credentials, and an unknown value is shown as unknown, never as OFF or 0. Only roles that can publish see write controls.
- **Flag reads are cached for 30 seconds** in Redis, in the one adapter that every request-path reader passes. A change made in the panel takes effect within 30 seconds.
- **A switched-off feature stays off** while Google gives no answer. Every other flag keeps its documented default in that case.
- **`premium_like_cap_override` is a number in the panel.** `post-likes` has always read it as a number; the panel showed a toggle.
- **The flag page says when a change takes effect**: 30 seconds, and up to 5 minutes for Layer 3, the match threshold and the word lists.
- **Docs.** `docs/05` (cache times and keys; submitted reports stay after a hard delete), `docs/07` (integer flags, write role), `docs/08` (the same reports rule in the pre-launch test list), `docs/10` (the RevenueCat key must be created for API V1), `docs/11` § 3.3.

## Capabilities

### New Capabilities

- `remote-config-flag-reads`: how the backend reads flags: the shared cache, and what happens when Google gives no answer.

### Modified Capabilities

- `admin-feature-flags`: the catalog (the like cap is an integer, an unset flag shows neither ON nor OFF), value validation, and the read-only state.
- `admin-moderation-wordlist-editor`: the read-only state.
- `premium-search`, `premium-username-customization`, `text-moderation-perspective-api-layer`: a switched-off feature stays off while Remote Config cannot be read.
- `content-moderation-keyword-lists`: the default match threshold is cached like a real value.
- `ads-config`: the cache key as the code has always written it.
- `post-likes`, `post-replies`, `chat-conversations`: a changed cap override binds within 30 seconds instead of at once.

## Impact

- **Backend**: `:infra:remote-config` (publisher transport, `ConfigSource` contract), `RemoteConfigClientAdapter`, a new `OffSwitchMemory`, the two admin services and routes, `ModerationListLoader`, and the services that read a flag (the read moves to the bounded dispatcher).
- **Admin**: the flag page and the word-list editor. The audit-log IP column and the text on the hard-delete page are fixed in the same PR; neither changes a requirement.
- **Mobile**: none. No route, status code or wire format changes (`docs/12`: no other layer is affected).
- **Schema**: none.
