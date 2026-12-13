package id.nearyou.app.data.profile

import id.nearyou.app.profile.FakeProfileFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SelfProfileCacheTest {
    private val self = FakeProfileFlow.sampleProfile(userId = "self-1", isSelf = true)

    @Test
    fun emptyUntilASelfProfileIsRemembered() {
        val cache = SelfProfileCache()
        assertNull(cache.identityFor("self-1"))
        cache.remember(self)
        assertEquals(SelfIdentity("self-1", "raka.jkt", "Raka Pratama"), cache.identityFor("self-1"))
    }

    @Test
    fun anotherUsersProfileIsNeverRemembered() {
        val cache = SelfProfileCache().apply { remember(self) }
        cache.remember(FakeProfileFlow.sampleProfile(userId = "u2", isSelf = false))
        assertEquals("self-1", cache.identityFor("self-1")?.userId)
        assertNull(cache.identityFor("u2"))
    }

    @Test
    fun answersOnlyForTheUserItWasWrittenFor() {
        // A sign-out + sign-in as another account must never surface the previous account's identity.
        val cache = SelfProfileCache().apply { remember(self) }
        assertNull(cache.identityFor("self-2"))
    }

    @Test
    fun aNewerSelfReadReplacesTheIdentity() {
        val cache = SelfProfileCache().apply { remember(self) }
        cache.remember(self.copy(displayName = "Raka Baru", username = "raka.baru"))
        assertEquals(SelfIdentity("self-1", "raka.baru", "Raka Baru"), cache.identityFor("self-1"))
    }

    @Test
    fun identityIsObservable() {
        val cache = SelfProfileCache()
        assertNull(cache.identity.value)
        cache.remember(self)
        assertEquals("self-1", cache.identity.value?.userId)
    }
}
