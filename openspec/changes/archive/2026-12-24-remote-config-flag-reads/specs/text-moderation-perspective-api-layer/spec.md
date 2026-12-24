## MODIFIED Requirements

### Requirement: `Layer3ConfigLoader` caches kill-switch + thresholds in `:backend:ktor`

A `Layer3ConfigLoader` SHALL live in `:backend:ktor` (under `id.nearyou.app.moderation`, sibling of `Layer3Moderator`) and own the cache layer for the kill-switch and threshold flags. The loader SHALL NOT live inside `:infra:remote-config` — that infra module is stateless (no Redis dependency) per its module contract.

The loader exposes (suspending where applicable):

```
suspend fun isEnabled(): Boolean        // perspective_api_enabled
suspend fun highScoreThreshold(): Double // perspective_api_high_score_threshold
suspend fun flagThreshold(): Double     // perspective_api_flag_threshold
```

For each flag, the loader applies a 3-tier resolution ladder (mirroring `ModerationListLoader`):

1. **Tier 1 — Redis 5-min cache.** Read JSON-serialized value from key `{scope:layer3_config}:{flag:<flag-name>}` (where `<flag-name>` is one of `perspective_api_enabled`, `perspective_api_high_score_threshold`, `perspective_api_flag_threshold` — operator-facing flag names retain the historical `perspective_api_*` prefix per the vendor-swap carve-out). Hit: return the parsed value (subject to the clamp + cross-flag-misconfig checks per the orchestrator's contract). Miss: proceed to Tier 2.
2. **Tier 2 — Firebase Remote Config.** Fetch via `RemoteConfigClient.fetchBoolean(...)` (kill-switch) or `RemoteConfigClient.fetchDouble(...)` (thresholds; the new method per design.md Decision 6b). On success: cache to Tier 1 with 5-min TTL via Lettuce `SETEX` and return. On network error / parse error: emit Sentry WARN with `event = "layer3_threshold_fallback"`, `tier = "remote_config"`, `to = "default"`, `key = "<flag-name>"` and proceed to Tier 3.
3. **Tier 3 — Static default.** Return the hardcoded default (`perspective_api_enabled = true`, `high_score_threshold = 0.8`, `flag_threshold = 0.6`). Cache to Tier 1 with 5-min TTL.

Tier 2 answers `perspective_api_enabled = false` from memory while Remote Config cannot be read, if `false` was the last value read (`remote-config-flag-reads`). That is a clean false-return, so the operator's disable survives an outage.

For the kill-switch SPECIFICALLY: if Tiers 1 + 2 both fail (Tier 2 throws, NOT a clean false-return), the loader emits a Sentry **ERROR** with `event = "layer3_kill_switch_unavailable"` and falls OPEN to `enabled = true` (per design.md Decision 12 — ERROR rather than WARN because the state of the switch is unknown; operator wants to be paged).

The Redis cache key SHALL match the pattern `{scope:layer3_config}:{flag:<flag-name>}` exactly (cluster-safe via the hash-tag braces, mirroring `RedisHashTagRule`). The scope token `layer3_config` is vendor-neutral; the `<flag-name>` retains the operator-facing `perspective_api_*` prefix.

Cross-flag misconfiguration (`flag_threshold > high_score_threshold`) is detected at threshold-load time (per design.md Decision 11): the loader returns the resolved values to the orchestrator unchanged; the orchestrator checks the cross-flag invariant and falls back to BOTH defaults if violated, emitting the Sentry ERROR.

#### Scenario: Tier 1 cache hit short-circuits
- **GIVEN** Redis key `{scope:layer3_config}:{flag:perspective_api_high_score_threshold}` holds the value `"0.85"`
- **WHEN** `loader.highScoreThreshold()` is invoked
- **THEN** the result equals `0.85` AND no Remote Config fetch is made AND no Sentry event is emitted

#### Scenario: Tier 1 cache miss, Tier 2 Remote Config success
- **GIVEN** Redis key `{scope:layer3_config}:{flag:perspective_api_enabled}` does NOT exist AND Firebase Remote Config returns `perspective_api_enabled = false`
- **WHEN** `loader.isEnabled()` is invoked
- **THEN** the result equals `false` AND the Redis key is populated with TTL 300s AND no Sentry event is emitted

#### Scenario: A disabled Layer 3 stays disabled while Remote Config gives no answer
- **GIVEN** the last value read from Remote Config is `perspective_api_enabled = false` AND the Tier 1 entry has expired
- **WHEN** Remote Config cannot be read AND `loader.isEnabled()` is invoked
- **THEN** the result equals `false`

#### Scenario: Cache key uses canonical hash-tag format with vendor-neutral scope
- **WHEN** the loader writes to Redis after a successful Tier 2 resolution for the kill-switch
- **THEN** the Redis key written equals exactly `"{scope:layer3_config}:{flag:perspective_api_enabled}"` (vendor-neutral `layer3_config` scope; flag name retains operator-facing `perspective_api_enabled`; matches the `RedisHashTagRule` Detekt expectation)
