## Context

Three classes read Remote Config through `RemoteConfigClient`: `RemoteConfigClientAdapter` (every flag on a request path), `Layer3ConfigLoader` and `ModerationListLoader`. The last two have a 5-minute Redis cache. The adapter had none, and two of its flags (`image_upload_enabled`, `ads_enabled`) had a 30-second cache in a gate of their own.

`RemoteConfigClient` answers `null` both when a flag is not set and when Google gives no answer.

## Goals / Non-Goals

**Goals**
- One flag costs Google about one read per 30 seconds, however many requests need it.
- A disabled feature never switches itself on.
- A change in the panel takes effect within 30 seconds.

**Non-Goals**
- Keeping the last value of every flag. Specs define the default of each one for a failed read, and the flags that fail closed depend on it.
- Changing the 5-minute caches of Layer 3 and the word lists.
- A streaming flag platform (`docs/11` § 3.3).

## Decisions

### D1: The cache sits in the adapter, at 30 seconds for every flag

All direct readers already pass `RemoteConfigClientAdapter`, so one cache there covers them. 30 seconds is the value `docs/11` § 3.3 asks for emergency switches. A second, longer time for other flags would save few reads and need a list of which flag is which.

The key is the one the two gates already use, so their time and the adapter's do not add up.

An unset flag and a failed read are cached as an empty string. Otherwise an unset flag would reach Google on every request, and a used-up quota would not recover.

*Alternative:* cache the whole template once. It saves more reads, but every flag read would then load the word lists from Redis too.

### D2: Only "off" is remembered for a failed read

`OffSwitchMemory` wraps the Firebase source, below `RemoteConfigClient`, so all three readers pass it. It stores whether the last answer was `false`. When Google gives no answer it returns `false` for such a flag and passes the failure on for any other.

This needs no decision per flag:

| Last value read | Default ON (`search_enabled`) | Default OFF (`image_upload_enabled`) |
|---|---|---|
| `false` | stays off | off |
| `true` or not set | on | off |

To tell "not set" from "no answer", `ConfigSource` now throws when it cannot read. `RemoteConfigClient` still returns `null` for both, so its callers do not change.

The memory lasts 30 days in Redis and every answer renews it. A copy in the process serves while Redis is down: without the cache every read goes to Google, so the two failures come together. Only a process that starts while both are down knows nothing; then the default applies.

*Alternative:* keep the last value of every flag. A launch flag would then stay ON through an outage, against its fail-closed requirement.

### D3: Flag reads run on the bounded dispatcher

The adapter now talks to Redis with a blocking client. The services call it inside `withContext(dbDispatcher)`, as they already do for the rate limiter.

### D4: The panel does not clear the cache after a publish

A change takes effect within 30 seconds through the normal expiry. Clearing the key would make it immediate, but the word lists and Layer 3 keep other keys, and 30 seconds is within the budget.

### D5: The panel separates "cannot read" from "cannot write"

Both had the message for missing credentials, which sent the reader to the wrong cause. The read failure is a state of its own in both services and both pages.

## Risks / Trade-offs

- **A change needs one answer from Google to take effect.** If Google fails right after a publish, the previous state holds until it answers. The publish itself has just had an answer.
- **No lock on a cache miss.** Parallel requests may each read once when the entry expires. A comment in the adapter names this limit.
- **The publish permission of the staging service account is not proven yet.** The first publish after the release shows it.
