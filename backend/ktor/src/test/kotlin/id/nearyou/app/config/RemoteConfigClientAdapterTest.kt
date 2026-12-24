package id.nearyou.app.config

import id.nearyou.app.ads.AdsEnabledFlagGate
import id.nearyou.app.image.ImageUploadFlagGate
import id.nearyou.app.infra.redis.RedisStringCache
import id.nearyou.app.infra.remoteconfig.RemoteConfigClient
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
})
