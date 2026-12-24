package id.nearyou.app.config

import id.nearyou.app.infra.redis.RedisStringCache
import id.nearyou.app.infra.remoteconfig.ConfigSource
import id.nearyou.app.infra.remoteconfig.RemoteConfigClient
import org.slf4j.LoggerFactory
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

/**
 * Minimal Firebase Remote Config abstraction.
 *
 * The first consumer is the `premium_like_cap_override` integer flag read on every
 * `POST /api/v1/posts/{post_id}/like` Free-tier request (see
 * `openspec/changes/like-rate-limit/specs/post-likes/spec.md` § "Requirement:
 * `premium_like_cap_override` Firebase Remote Config flag"). Flag semantics are
 * deliberately conservative — any failure mode (unset / malformed / SDK error /
 * network timeout) MUST fall through to the canonical default at the call site.
 *
 * The interface returns a typed [Long] (rather than the raw `String` Firebase
 * SDKs use natively) so call sites don't each re-implement string parsing. A
 * non-integer-parseable value at the SDK side surfaces here as `null`, identical
 * to the unset case — coercion of `0` / negative integers to a default is a
 * call-site decision (the override semantics are scope-specific).
 *
 * Production wires this against the Firebase Remote Config Admin SDK once the
 * Phase 1 rollout adds the dependency. The current binding is [StubRemoteConfig]:
 * always returns `null` (use the default), which is the safe fallback path until
 * the Firebase SDK lands.
 */
interface RemoteConfig {
    /**
     * Returns the integer value of [key], or `null` if:
     *  - the flag is unset;
     *  - the flag is set but does not parse as a `Long` (malformed string);
     *  - the SDK throws an `IOException` / `RuntimeException` (network failure,
     *    auth failure, etc.) — implementations MUST catch and return `null`,
     *    NOT propagate the throwable; user-facing 5xx from a Remote Config error
     *    is a worse failure mode than falling back to the conservative default.
     */
    fun getLong(key: String): Long?

    /**
     * Returns the boolean value of [key], or `null` if:
     *  - the flag is unset;
     *  - the flag is set but does not parse as a `Boolean` (malformed string);
     *  - the SDK throws — same null-fallback rule as [getLong].
     *
     * Used for kill-switch flags like `search_enabled` (default TRUE), where
     * a `false` value flips the feature OFF without a code deploy. Call sites
     * MUST coerce `null` to the documented default — never to the safe-mode
     * value, since the unset case is the steady-state norm.
     */
    fun getBoolean(key: String): Boolean?
}

/**
 * Default no-op binding: always returns `null` so every call site falls through
 * to its scope-specific default. This is the production binding until the
 * Firebase Remote Config Admin SDK is integrated.
 *
 * Tests that need a non-null value inject a fake [RemoteConfig] directly into
 * the service under test (mirroring the V9 `ReportRateLimiter` test-double
 * precedent — Koin-aware tests override the binding via a test module).
 */
class StubRemoteConfig : RemoteConfig {
    override fun getLong(key: String): Long? = null

    override fun getBoolean(key: String): Boolean? = null
}

/**
 * Bridges the `:infra:remote-config` Firebase Admin SDK client onto the backend
 * [RemoteConfig] port. Wired for non-test environments by `Application.kt`.
 * (2026-06-10 audit: [StubRemoteConfig] had stayed bound in production after the
 * Firebase client landed in-process for the moderation pipeline, leaving the
 * `search_enabled` kill switch + `premium_*_cap_override` flags permanently inert.)
 *
 * Failure semantics per the [RemoteConfig] contract: any client throwable maps
 * to `null` (call sites fall through to their documented defaults), never
 * propagates to the request.
 *
 * Every read goes through Redis for [TTL] (docs/11 § 3.3). Google allows 60 template
 * reads a minute for the whole project, and one uncached flag read is one of them. An
 * unset or failed read is cached too, as an empty string: otherwise an unset flag would
 * reach Google on every request, and a used-up quota would never recover.
 *
 * [cacheKey] is also the key of `ImageUploadFlagGate` and `AdsEnabledFlagGate`, so their
 * 30-second promise holds: a miss there is a miss here, and the two TTLs never add up.
 */
class RemoteConfigClientAdapter(
    private val client: RemoteConfigClient,
    private val cache: RedisStringCache,
) : RemoteConfig {
    override fun getLong(key: String): Long? = cached(key) { client.fetchInt(key)?.toString() }?.toLongOrNull()

    override fun getBoolean(key: String): Boolean? = cached(key) { client.fetchBoolean(key)?.toString() }?.toBooleanStrictOrNull()

    // ponytail: no lock on a miss, so parallel requests may each read once per TTL; add one if the quota runs out again.
    private fun cached(
        key: String,
        read: () -> String?,
    ): String? {
        val value =
            cache.get(cacheKey(key))
                ?: runCatching(read).getOrNull().orEmpty().also { cache.set(cacheKey(key), it, TTL) }
        return value.ifEmpty { null }
    }

    companion object {
        /** Short enough for the kill switches (docs/11 § 3.3: 30–60 s), so one value serves every flag. */
        val TTL: Duration = Duration.ofSeconds(30)

        fun cacheKey(key: String): String = "{scope:remote_config}:{flag:$key}"
    }
}

/**
 * Keeps a switched-off feature off while Google cannot be read. Without it, a kill switch whose
 * default is ON (`search_enabled`, `premium_username_customization_enabled`,
 * `perspective_api_enabled`) would switch itself on again as soon as its cached value expired.
 *
 * It sits under [RemoteConfigClient], so every reader passes it. Only an explicit `false` is
 * remembered. After a failed read every other flag still falls to its documented default, so the
 * flags that fail closed (`image_upload_enabled`, `ads_enabled`) keep doing so.
 *
 * Any answer from Google replaces the memory. A copy in this process serves while Redis is down:
 * without its cache every read goes to Google, which is when the quota runs out.
 */
class OffSwitchMemory(
    private val source: ConfigSource,
    private val cache: RedisStringCache,
) : ConfigSource {
    private val log = LoggerFactory.getLogger(OffSwitchMemory::class.java)
    private val local = ConcurrentHashMap<String, String>()

    override fun fetchRawString(parameterName: String): String? {
        val memoryKey = "{scope:remote_config}:{last:$parameterName}"
        val value =
            try {
                source.fetchRawString(parameterName)
            } catch (t: Throwable) {
                if ((cache.get(memoryKey) ?: local[memoryKey]) != OFF) throw t
                log.warn("event=remote_config_off_switch_kept parameter={}", parameterName)
                return OFF
            }
        val last = if (value?.trim().equals(OFF, ignoreCase = true)) OFF else ""
        local[memoryKey] = last
        cache.set(memoryKey, last, MEMORY)
        return value
    }

    private companion object {
        const val OFF = "false"

        /** Renewed by every answer from Google, so it only runs out when nobody reads the flag. */
        val MEMORY: Duration = Duration.ofDays(30)
    }
}
