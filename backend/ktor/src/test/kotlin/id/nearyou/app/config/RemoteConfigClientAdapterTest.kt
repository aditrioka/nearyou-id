package id.nearyou.app.config

import id.nearyou.app.ads.AdsEnabledFlagGate
import id.nearyou.app.image.ImageUploadFlagGate
import id.nearyou.app.infra.redis.RedisStringCache
import id.nearyou.app.infra.remoteconfig.ConfigSource
import id.nearyou.app.infra.remoteconfig.FirebaseRemoteConfigClient
import id.nearyou.app.infra.remoteconfig.RemoteConfigClient
import id.nearyou.app.moderation.CachingLayer3ConfigLoader
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.Dispatchers
import java.time.Duration

/** A cache whose entries expire on a clock the test moves. */
private class ExpiringCache : RedisStringCache {
    var nowSeconds = 0L
    private val entries = mutableMapOf<String, Pair<String, Long>>()

    override fun get(key: String): String? = entries[key]?.takeIf { nowSeconds < it.second }?.first

    override fun set(
        key: String,
        value: String,
        ttl: Duration,
    ) {
        entries[key] = value to nowSeconds + ttl.seconds
    }
}

private class CountingClient(var int: Int? = null, var boolean: Boolean? = null, var fails: Boolean = false) : RemoteConfigClient {
    var reads = 0

    private fun <T> read(value: T): T {
        reads++
        if (fails) error("quota")
        return value
    }

    override fun fetchStringList(parameterName: String): List<String>? = read(null)

    override fun fetchInt(parameterName: String): Int? = read(int)

    override fun fetchDouble(parameterName: String): Double? = read(null)

    override fun fetchBoolean(parameterName: String): Boolean? = read(boolean)
}

/** The production flag path after [key] was read as off, its cached value expired and Google stopped answering. */
internal fun remoteConfigOffThenUnreachable(key: String): RemoteConfig {
    var answer: () -> String? = { "false" }
    val cache = ExpiringCache()
    val config = RemoteConfigClientAdapter(FirebaseRemoteConfigClient(OffSwitchMemory(ConfigSource { answer() }, cache)), cache)
    config.getBoolean(key) shouldBe false
    answer = { error("quota") }
    cache.nowSeconds = 31
    return config
}

class RemoteConfigClientAdapterTest : StringSpec({

    "repeated reads of one flag reach Google once per 30 seconds" {
        val client = CountingClient(int = 15, boolean = false)
        val cache = ExpiringCache()
        val config = RemoteConfigClientAdapter(client, cache)
        repeat(3) { config.getLong("premium_like_cap_override") shouldBe 15L }
        client.reads shouldBe 1
        repeat(3) { config.getBoolean("search_enabled") shouldBe false }
        client.reads shouldBe 2

        client.boolean = true
        cache.nowSeconds = 29
        config.getBoolean("search_enabled") shouldBe false
        cache.nowSeconds = 30
        config.getBoolean("search_enabled") shouldBe true
        client.reads shouldBe 3
    }

    "an unset flag and a failed read stay null and are cached too" {
        listOf(CountingClient(), CountingClient(int = 15, boolean = true, fails = true)).forEach { client ->
            val config = RemoteConfigClientAdapter(client, ExpiringCache())
            repeat(3) { config.getLong("premium_like_cap_override").shouldBeNull() }
            repeat(3) { config.getBoolean("search_enabled").shouldBeNull() }
            client.reads shouldBe 2
        }
    }

    "a kill switch behind its own gate still flips within 30 seconds" {
        val gates =
            listOf<(RedisStringCache, RemoteConfig) -> suspend () -> Boolean>(
                { cache, config -> ImageUploadFlagGate(cache, config, dbDispatcher = Dispatchers.Unconfined)::isEnabled },
                { cache, config -> AdsEnabledFlagGate(cache, config, dbDispatcher = Dispatchers.Unconfined)::isEnabled },
            )
        gates.forEach { gate ->
            val client = CountingClient(boolean = true)
            val cache = ExpiringCache()
            val isEnabled = gate(cache, RemoteConfigClientAdapter(client, cache))
            isEnabled() shouldBe true
            client.boolean = false
            cache.nowSeconds = 30
            isEnabled() shouldBe false
        }
    }

    "a gate and the adapter read each other's cached value correctly" {
        RemoteConfigClientAdapter.cacheKey(ImageUploadFlagGate.FLAG_KEY) shouldBe ImageUploadFlagGate.CACHE_KEY
        RemoteConfigClientAdapter.cacheKey(AdsEnabledFlagGate.FLAG_KEY) shouldBe AdsEnabledFlagGate.CACHE_KEY
        val answers =
            listOf(
                CountingClient(),
                CountingClient(boolean = true, fails = true),
                CountingClient(boolean = true),
                CountingClient(boolean = false),
            )
        val gates =
            listOf<Pair<String, (RedisStringCache, RemoteConfig) -> suspend () -> Boolean>>(
                ImageUploadFlagGate.FLAG_KEY to { c, rc -> ImageUploadFlagGate(c, rc, dbDispatcher = Dispatchers.Unconfined)::isEnabled },
                AdsEnabledFlagGate.FLAG_KEY to { c, rc -> AdsEnabledFlagGate(c, rc, dbDispatcher = Dispatchers.Unconfined)::isEnabled },
            )
        for ((flag, gate) in gates) {
            for (gateFirst in listOf(true, false)) {
                for (answer in answers) {
                    val client = CountingClient(boolean = answer.boolean, fails = answer.fails)
                    val expected = client.boolean == true && !client.fails
                    val cache = ExpiringCache()
                    val config = RemoteConfigClientAdapter(client, cache)
                    val isEnabled = gate(cache, config)
                    if (gateFirst) isEnabled() shouldBe expected
                    (config.getBoolean(flag) ?: false) shouldBe expected
                    isEnabled() shouldBe expected
                    (config.getBoolean(flag) ?: false) shouldBe expected
                    // One request to Google: each of them understood what the other had stored.
                    client.reads shouldBe 1
                }
            }
        }
    }

    "a switched-off feature stays off while Google gives no answer, for every reader" {
        var answer: () -> String? = { "FALSE" }
        val cache = ExpiringCache()
        val client = FirebaseRemoteConfigClient(OffSwitchMemory(ConfigSource { answer() }, cache))
        val config = RemoteConfigClientAdapter(client, cache)
        val layer3 = CachingLayer3ConfigLoader(cache, client)
        config.getBoolean("search_enabled") shouldBe false
        layer3.isEnabled() shouldBe false

        answer = { error("quota") }
        repeat(3) {
            // Past the 30-second cache and the 5-minute one of Layer 3.
            cache.nowSeconds += 301
            config.getBoolean("search_enabled") shouldBe false
            layer3.isEnabled() shouldBe false
        }

        answer = { "true" }
        cache.nowSeconds += 301
        config.getBoolean("search_enabled") shouldBe true
        layer3.isEnabled() shouldBe true
    }

    "without an answer, a flag that was not off falls to its default" {
        listOf<String?>("true", null, "3", "[]").forEach { last ->
            var answer: () -> String? = { "false" }
            val cache = ExpiringCache()
            val client = FirebaseRemoteConfigClient(OffSwitchMemory(ConfigSource { answer() }, cache))
            client.fetchBoolean("f") shouldBe false
            // This answer replaces the remembered "false".
            answer = { last }
            client.fetchBoolean("f") shouldBe last?.toBooleanStrictOrNull()
            answer = { error("quota") }
            client.fetchBoolean("f").shouldBeNull()
            client.fetchInt("f").shouldBeNull()
            client.fetchStringList("f").shouldBeNull()
        }
        // Never read before: nothing is known, so the default applies.
        val client = FirebaseRemoteConfigClient(OffSwitchMemory(ConfigSource { error("quota") }, ExpiringCache()))
        client.fetchBoolean("f").shouldBeNull()
    }

    "a switched-off feature stays off while Redis is down too, in the process that read it" {
        val down =
            object : RedisStringCache {
                override fun get(key: String): String? = null

                override fun set(
                    key: String,
                    value: String,
                    ttl: Duration,
                ) = Unit
            }
        var answer: () -> String? = { "false" }
        val source = ConfigSource { answer() }
        val client = FirebaseRemoteConfigClient(OffSwitchMemory(source, down))
        client.fetchBoolean("search_enabled") shouldBe false
        answer = { error("quota") }
        client.fetchBoolean("search_enabled") shouldBe false
        // A new process knows nothing, so the default applies.
        FirebaseRemoteConfigClient(OffSwitchMemory(source, down)).fetchBoolean("search_enabled").shouldBeNull()
    }

    "a flag that fails closed still closes when Google gives no answer" {
        var answer: () -> String? = { "true" }
        val cache = ExpiringCache()
        val client = FirebaseRemoteConfigClient(OffSwitchMemory(ConfigSource { answer() }, cache))
        val gate = ImageUploadFlagGate(cache, RemoteConfigClientAdapter(client, cache), dbDispatcher = Dispatchers.Unconfined)
        gate.isEnabled() shouldBe true
        answer = { error("quota") }
        cache.nowSeconds = 30
        gate.isEnabled() shouldBe false
    }
})
