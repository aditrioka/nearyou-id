package id.nearyou.app.guest

import id.nearyou.app.infra.repo.GuestPostRow
import id.nearyou.app.infra.repo.PostsGuestRepository
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

/** The shared 5-second page (`guest-global-feed` § "Guest Global feed endpoint returns one page"). */
class GuestTimelineServiceTest : StringSpec({
    val rows = listOf(guestRow())

    /** Blocks its first call until [release] so other readers can pile up behind it. */
    class GatedRepository(private val firstCall: () -> List<GuestPostRow>) : PostsGuestRepository {
        val calls = AtomicInteger()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)

        override fun newest(limit: Int): List<GuestPostRow> =
            if (calls.incrementAndGet() == 1) {
                started.countDown()
                release.await()
                firstCall()
            } else {
                rows
            }
    }

    "asks for ten posts and reuses them for five seconds" {
        val clock = TestTimeSource()
        val limits = mutableListOf<Int>()
        val service =
            GuestTimelineService(
                posts = {
                    limits += it
                    rows
                },
                timeSource = clock,
            )
        repeat(3) { service.page() shouldBe rows }
        clock += 5.seconds - 1.milliseconds
        service.page()
        limits shouldBe listOf(10)

        clock += 1.milliseconds
        service.page()
        limits shouldBe listOf(10, 10)
    }

    "the five seconds count from the start of the query" {
        val clock = TestTimeSource()
        var calls = 0
        val service =
            GuestTimelineService(
                posts = {
                    calls++
                    clock += 4.seconds
                    rows
                },
                timeSource = clock,
            )
        service.page()
        clock += 1.seconds
        service.page()
        calls shouldBe 2
    }

    "concurrent readers share one query" {
        val repository = GatedRepository { rows }
        val service = GuestTimelineService(repository)
        val readers = List(20) { async(Dispatchers.Default) { service.page() } }
        runInterruptible(Dispatchers.IO) { repository.started.await() }
        repository.release.countDown()
        withTimeout(10.seconds) { readers.awaitAll() } shouldBe List(20) { rows }
        repository.calls.get() shouldBe 1
    }

    "a cancelled first reader leaves the waiting readers with a page" {
        val repository = GatedRepository { rows }
        val service = GuestTimelineService(repository)
        val first = launch(Dispatchers.Default) { service.page() }
        runInterruptible(Dispatchers.IO) { repository.started.await() }
        val waiting = List(5) { async(Dispatchers.Default) { service.page() } }
        first.cancel(CancellationException("client went away"))
        repository.release.countDown()
        withTimeout(10.seconds) { waiting.awaitAll() } shouldBe List(5) { rows }
        first.cancelAndJoin()
        repository.calls.get() shouldBe 2
    }

    "a failed load is not kept and leaves the waiting readers with a page" {
        val repository = GatedRepository { error("database down") }
        val service = GuestTimelineService(repository)
        val first = async(Dispatchers.Default) { runCatching { service.page() } }
        runInterruptible(Dispatchers.IO) { repository.started.await() }
        val waiting = List(5) { async(Dispatchers.Default) { service.page() } }
        repository.release.countDown()
        withTimeout(10.seconds) { waiting.awaitAll() } shouldBe List(5) { rows }
        first.await().isFailure shouldBe true
        repository.calls.get() shouldBe 2
    }
})
