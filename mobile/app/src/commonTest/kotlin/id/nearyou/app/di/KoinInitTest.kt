package id.nearyou.app.di

import id.nearyou.app.screens.routing.PendingReturnDestination
import id.nearyou.app.screens.routing.PendingSignupIdentity
import id.nearyou.app.share.TextSharer
import org.koin.core.context.stopKoin
import org.koin.mp.KoinPlatformTools
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertSame

class KoinInitTest {
    @BeforeTest
    fun ensureNoLeakedKoinState() {
        // Other test classes in the same test target may have started Koin. Reset to a
        // clean slate so each idempotency assertion below starts from "Koin not running".
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
    }

    @AfterTest
    fun tearDown() {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
    }

    @Test
    fun initKoin_startsKoinOnFirstCall() {
        initKoin()
        assertNotNull(
            KoinPlatformTools.defaultContext().getOrNull(),
            "First initKoin() call should start Koin",
        )
    }

    @Test
    fun initKoin_isIdempotent_secondCallIsNoop() {
        initKoin()
        val first = KoinPlatformTools.defaultContext().get()
        initKoin()
        val second = KoinPlatformTools.defaultContext().get()
        // The guard `if (defaultContext().getOrNull() == null) startKoin { ... }` means
        // the second call MUST NOT replace the existing Koin application. Same instance
        // reference before and after the second invocation.
        assertSame(first, second, "Second initKoin() call must be a no-op (same Koin instance)")
    }

    @Test
    fun pendingSignupIdentity_resolvesFromTheRealGraph() {
        // 6.2 — the nav-swap's new binding resolves from the production graph (mobileModule). It has
        // no dependencies, so Koin constructs it without needing any platform binding; this guards
        // against a missing `single { PendingSignupIdentity() }` registration.
        initKoin()
        val koin = KoinPlatformTools.defaultContext().get()
        assertNotNull(
            koin.getOrNull<PendingSignupIdentity>(),
            "PendingSignupIdentity must resolve from the real mobileModule",
        )
    }

    @Test
    fun pendingReturnDestination_resolvesAsAnInMemorySingle() {
        // 9.8 — the involuntary-entry / return-destination holder (D5) resolves from the production
        // graph as a single (one shared instance), mirroring PendingSignupIdentity. In-memory only: it
        // has no dependencies, so Koin constructs it without any platform binding.
        initKoin()
        val koin = KoinPlatformTools.defaultContext().get()
        val holder = koin.getOrNull<PendingReturnDestination>()
        assertNotNull(holder, "PendingReturnDestination must resolve from the real mobileModule")
        assertSame(holder, koin.get<PendingReturnDestination>(), "it must be a shared single instance")
    }

    @Test
    fun textSharer_resolvesFromThePlatformModule() {
        // Runs on Android and iOS, so it covers the binding in both platform modules.
        initKoin()
        val koin = KoinPlatformTools.defaultContext().get()
        assertNotNull(koin.getOrNull<TextSharer>(), "TextSharer must be bound in this platform's module")
    }

    @Test
    fun doInitKoin_swiftShim_delegatesToInitKoin() {
        // The Swift-callable shim should behave identically to initKoin().
        doInitKoin()
        assertNotNull(
            KoinPlatformTools.defaultContext().getOrNull(),
            "doInitKoin() should start Koin",
        )
        val first = KoinPlatformTools.defaultContext().get()
        doInitKoin()
        assertSame(
            first,
            KoinPlatformTools.defaultContext().get(),
            "doInitKoin() must also be idempotent",
        )
    }
}
