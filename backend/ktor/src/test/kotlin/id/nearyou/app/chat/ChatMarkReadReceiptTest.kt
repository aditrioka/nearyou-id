package id.nearyou.app.chat

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import id.nearyou.app.TestDb
import id.nearyou.app.core.domain.chat.ReadReceiptBroadcast
import io.kotest.assertions.withClue
import io.kotest.core.annotation.Tags
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.slf4j.LoggerFactory
import java.sql.Connection
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import ch.qos.logback.classic.Logger as LogbackLogger

/**
 * Mark-read and the shared cursor (`chat-read-receipts` design D4, D5), one test per scenario:
 *  - `chat-read-receipts` § "The shared read cursor moves only while the reader shares receipts" and § no push;
 *  - `chat-conversations` § Mark-conversation-read (the publish conditions) and § not rate-limited;
 *  - `chat-realtime-broadcast` § Read-receipt event (the failure WARN and cancellation).
 */
@Tags("database")
class ChatMarkReadReceiptTest : StringSpec({

    val h = ReadReceiptsHarness("test-chat-mark-read-receipt")
    autoClose(h.dataSource)

    /** "The first publish scenario": B sent M1 at t+1, A's shared cursor is before it, both switches on, no block. */
    fun publishScenario(): Fixture {
        val (a, tokA) = h.seedUser()
        val (b, tokB) = h.seedUser()
        val x = h.conv(a, b)
        val m1 = h.message(x, b, h.at(1))
        h.setCursor(x, a, h.at(0))
        return Fixture(a, tokA, b, tokB, x, m1, m1)
    }

    fun FakeChatRealtimeClient.receiptsFor(x: UUID): List<ReadReceiptBroadcast> =
        receiptInvocations.filter { it.first == x }.map { it.second }

    suspend fun captureRoutesWarn(block: suspend (ListAppender<ILoggingEvent>) -> Unit) {
        val logger = LoggerFactory.getLogger("id.nearyou.app.chat.ChatRoutes") as LogbackLogger
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        logger.addAppender(appender)
        try {
            block(appender)
        } finally {
            logger.detachAppender(appender)
            appender.stop()
        }
    }

    fun ListAppender<ILoggingEvent>.receiptFailedLines(): List<ILoggingEvent> =
        list.filter { it.level == Level.WARN && it.formattedMessage.contains("event=chat_read_receipt_publish_failed") }

    // ---- chat-read-receipts § The shared read cursor ------------------------------------------------------------

    "Reads made while the switch is off never show later" {
        val (a, tokA) = h.seedUser()
        val (b, tokB) = h.seedUser()
        try {
            val x = h.conv(a, b)
            h.message(x, a, h.at(1))
            h.setSwitch(b, false)
            h.withChat {
                with(h) {
                    markRead(tokB, x)
                    h.setSwitch(b, true)
                    h.cursor(x, b) shouldBe null
                    readThrough(tokA, x) shouldBe null
                }
            }
        } finally {
            h.cleanup(a, b)
        }
    }

    "A reader with the switch on moves the shared cursor" {
        val (a, _) = h.seedUser()
        val (b, tokB) = h.seedUser()
        try {
            val x = h.conv(a, b)
            h.withChat { with(h) { markRead(tokB, x) } }
            val receipt = h.cursor(x, b)
            receipt shouldNotBe null
            receipt shouldBe h.cursor(x, b, "last_read_at")
        } finally {
            h.cleanup(a, b)
        }
    }

    "A block stops the cursor in either direction" {
        for (aBlocksB in listOf(true, false)) {
            val (a, _) = h.seedUser()
            val (b, tokB) = h.seedUser()
            try {
                val x = h.conv(a, b)
                h.setCursor(x, b, h.at(1))
                h.setCursor(x, b, h.at(1), "last_read_at")
                if (aBlocksB) h.block(a, b) else h.block(b, a)
                val realtime = FakeChatRealtimeClient()
                h.withChat(realtime) { with(h) { markRead(tokB, x) } }
                withClue("aBlocksB=$aBlocksB") {
                    h.cursor(x, b, "last_read_at")!! shouldBeGreaterThan h.at(1)
                    h.cursor(x, b) shouldBe h.at(1)
                    realtime.receiptsFor(x).shouldBeEmpty()
                }
            } finally {
                h.cleanup(a, b)
            }
        }
    }

    "After an unblock the next read moves the cursor again" {
        val (a, _) = h.seedUser()
        val (b, tokB) = h.seedUser()
        try {
            val x = h.conv(a, b)
            h.setCursor(x, b, h.at(1))
            h.block(a, b)
            h.withChat {
                with(h) {
                    markRead(tokB, x)
                    h.cursor(x, b) shouldBe h.at(1)
                    h.unblock(a, b)
                    markRead(tokB, x)
                    h.cursor(x, b)!! shouldBeGreaterThan h.at(1)
                    h.cursor(x, b) shouldBe h.cursor(x, b, "last_read_at")
                }
            }
        } finally {
            h.cleanup(a, b)
        }
    }

    "Reads before V51 show no tick" {
        val (a, tokA) = h.seedUser()
        val (b, _) = h.seedUser()
        try {
            val x = h.conv(a, b)
            h.message(x, a, h.at(1))
            // The pre-V51 state: last_read_at covers everything, the shared cursor was never written.
            h.setCursor(x, b, h.at(5), "last_read_at")
            h.withChat { with(h) { readThrough(tokA, x) shouldBe null } }
        } finally {
            h.cleanup(a, b)
        }
    }

    // ---- chat-conversations § Mark-conversation-read: the publish -----------------------------------------------

    "Reading a new partner message publishes once" {
        val f = publishScenario()
        try {
            // After-commit check: a separate connection already sees A's moved cursor when the publish runs.
            var seenAtPublish: Instant? = null
            val realtime = FakeChatRealtimeClient(onReceipt = { _, _ -> seenAtPublish = h.cursor(f.x, f.a) })
            h.withChat(realtime) { with(h) { markRead(f.tokA, f.x) } }
            val sent = realtime.receiptsFor(f.x)
            sent shouldHaveSize 1
            sent.single() shouldBe ReadReceiptBroadcast(f.x, readerId = f.a, readThrough = h.at(1))
            seenAtPublish shouldNotBe null
            seenAtPublish shouldBe h.cursor(f.x, f.a)
            seenAtPublish!! shouldBeGreaterThan h.at(0)
        } finally {
            h.cleanup(f.a, f.b)
        }
    }

    "A mark that moves nothing publishes nothing" {
        val f = publishScenario()
        try {
            val realtime = FakeChatRealtimeClient()
            h.withChat(realtime) {
                with(h) {
                    markRead(f.tokA, f.x)
                    markRead(f.tokA, f.x)
                }
            }
            realtime.receiptsFor(f.x) shouldHaveSize 1
        } finally {
            h.cleanup(f.a, f.b)
        }
    }

    "No publish when the partner has receipts off" {
        val f = publishScenario()
        try {
            h.setSwitch(f.b, false)
            val realtime = FakeChatRealtimeClient()
            h.withChat(realtime) { with(h) { markRead(f.tokA, f.x) } }
            h.cursor(f.x, f.a)!! shouldBeGreaterThan h.at(0)
            realtime.receiptsFor(f.x).shouldBeEmpty()
        } finally {
            h.cleanup(f.a, f.b)
        }
    }

    "No publish and no shared move when the reader has receipts off" {
        val f = publishScenario()
        try {
            h.setSwitch(f.a, false)
            val realtime = FakeChatRealtimeClient()
            h.withChat(realtime) { with(h) { markRead(f.tokA, f.x) } }
            h.cursor(f.x, f.a, "last_read_at") shouldNotBe null
            h.cursor(f.x, f.a) shouldBe h.at(0)
            realtime.receiptsFor(f.x).shouldBeEmpty()
        } finally {
            h.cleanup(f.a, f.b)
        }
    }

    "No publish for a shadow-banned reader" {
        val f = publishScenario()
        try {
            h.setShadowBanned(f.a, true)
            val realtime = FakeChatRealtimeClient()
            h.withChat(realtime) { with(h) { markRead(f.tokA, f.x) } }
            // The cursor still moves (the reads show once the ban is lifted); only the live event is withheld.
            h.cursor(f.x, f.a)!! shouldBeGreaterThan h.at(0)
            realtime.receiptsFor(f.x).shouldBeEmpty()
        } finally {
            h.cleanup(f.a, f.b)
        }
    }

    "The publish check counts a message exactly on a cursor once" {
        val f = publishScenario()
        try {
            h.dataSource.connection.use { conn ->
                // M1 (t+1) exactly on the new cursor is newly read; exactly on the old cursor it was read before.
                h.repository.partnerFacingValue(conn, f.x, f.a, h.at(0), h.at(1)) shouldBe h.at(1)
                h.repository.partnerFacingValue(conn, f.x, f.a, h.at(1), h.at(2)) shouldBe null
            }
        } finally {
            h.cleanup(f.a, f.b)
        }
    }

    "Two concurrent marks publish once" {
        val f = publishScenario()
        // Own pool: the blocker, two marks and the wait query need four connections at once.
        val pool = TestDb.runtimePool(maxPoolSize = 4)
        val threads = Executors.newFixedThreadPool(2)
        try {
            // Open all four one by one before the marks start. HikariCP can lose one of several simultaneous requests for a
            // new connection (each of its add tasks opens a single one), and nothing is returned here while both marks wait.
            List(4) { pool.connection }.forEach { it.close() }
            val repository = ChatRepository(pool)
            pool.connection.use { blocker ->
                // Hold A's row so both marks start before either commits. Without the row lock in mark-read, both would
                // read the same old cursor and both would publish.
                blocker.autoCommit = false
                blocker.prepareStatement(
                    "SELECT 1 FROM conversation_participants WHERE conversation_id = ? AND user_id = ? FOR UPDATE",
                ).use { ps ->
                    ps.setObject(1, f.x)
                    ps.setObject(2, f.a)
                    ps.executeQuery().close()
                }
                val marks = List(2) { threads.submit<MarkReadResult?> { repository.markRead(f.x, f.a) } }
                pool.connection.use { watcher ->
                    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
                    while (lockWaiters(watcher) < 2) {
                        check(System.nanoTime() < deadline) { "both marks never waited on the row" }
                        Thread.sleep(20)
                    }
                }
                blocker.commit()
                marks.mapNotNull { it.get(10, TimeUnit.SECONDS)?.readThroughToPublish } shouldBe listOf(h.at(1))
            }
        } finally {
            threads.shutdownNow()
            pool.close()
            h.cleanup(f.a, f.b)
        }
    }

    "The publish check refuses a blocked pair on its own" {
        for (aBlocksB in listOf(true, false)) {
            val f = publishScenario()
            try {
                h.dataSource.connection.use { conn ->
                    // Control: without a block the same call returns M1.
                    h.repository.partnerFacingValue(conn, f.x, f.a, h.at(0), h.at(2)) shouldBe h.at(1)
                    if (aBlocksB) h.block(f.a, f.b) else h.block(f.b, f.a)
                    withClue("aBlocksB=$aBlocksB") {
                        h.repository.partnerFacingValue(conn, f.x, f.a, h.at(0), h.at(2)) shouldBe null
                    }
                }
            } finally {
                h.cleanup(f.a, f.b)
            }
        }
    }

    "No publish when the partner has sent nothing" {
        val (a, tokA) = h.seedUser()
        val (b, _) = h.seedUser()
        try {
            val x = h.conv(a, b)
            h.message(x, a, h.at(1))
            val realtime = FakeChatRealtimeClient()
            h.withChat(realtime) { with(h) { markRead(tokA, x) } }
            h.cursor(x, a) shouldNotBe null
            realtime.receiptsFor(x).shouldBeEmpty()
        } finally {
            h.cleanup(a, b)
        }
    }

    "A switch flip with no new message publishes nothing" {
        val f = publishScenario()
        try {
            val realtime = FakeChatRealtimeClient()
            h.withChat(realtime) {
                with(h) {
                    markRead(f.tokA, f.x)
                    h.setSwitch(f.a, false)
                    h.setSwitch(f.a, true)
                    markRead(f.tokA, f.x)
                }
            }
            realtime.receiptsFor(f.x) shouldHaveSize 1
        } finally {
            h.cleanup(f.a, f.b)
        }
    }

    "The published value matches the next message list" {
        val f = publishScenario()
        try {
            val realtime = FakeChatRealtimeClient()
            h.withChat(realtime) {
                with(h) {
                    markRead(f.tokA, f.x)
                    val r = realtime.receiptsFor(f.x).single().readThrough
                    readThrough(f.tokB, f.x) shouldBe r.toString()
                }
            }
        } finally {
            h.cleanup(f.a, f.b)
        }
    }

    "No publish when the partner is shadow-banned or deleted" {
        for (deleted in listOf(false, true)) {
            val f = publishScenario()
            try {
                if (deleted) h.setDeleted(f.b) else h.setShadowBanned(f.b, true)
                val realtime = FakeChatRealtimeClient()
                h.withChat(realtime) { with(h) { markRead(f.tokA, f.x) } }
                withClue("deleted=$deleted") { realtime.receiptsFor(f.x).shouldBeEmpty() }
            } finally {
                h.cleanup(f.a, f.b)
            }
        }
    }

    "No publish when the partner has left" {
        val f = publishScenario()
        try {
            h.setLeft(f.x, f.b)
            val realtime = FakeChatRealtimeClient()
            h.withChat(realtime) { with(h) { markRead(f.tokA, f.x) } }
            realtime.receiptsFor(f.x).shouldBeEmpty()
        } finally {
            h.cleanup(f.a, f.b)
        }
    }

    "A failed publish keeps the 204 and the write" {
        for (throws in listOf(false, true)) {
            val f = publishScenario()
            try {
                val realtime =
                    if (throws) {
                        FakeChatRealtimeClient(throwOnReceipt = java.io.IOException("simulated outage"))
                    } else {
                        FakeChatRealtimeClient(receiptFailureReason = "simulated outage")
                    }
                captureRoutesWarn { appender ->
                    // markRead asserts the 204.
                    h.withChat(realtime) { with(h) { markRead(f.tokA, f.x) } }
                    withClue("throws=$throws") {
                        h.cursor(f.x, f.a, "last_read_at") shouldNotBe null
                        h.cursor(f.x, f.a)!! shouldBeGreaterThan h.at(0)
                        val line = appender.receiptFailedLines().single().formattedMessage
                        line shouldContain "conversation_id=${f.x}"
                        line shouldContain if (throws) "error_class=java.io.IOException" else "error_class=simulated outage"
                        // No content and no cursor value on the line.
                        line shouldNotContain h.cursor(f.x, f.a).toString()
                        line shouldNotContain h.at(1).toString()
                        line shouldNotContain f.a.toString()
                    }
                }
            } finally {
                h.cleanup(f.a, f.b)
            }
        }
    }

    "A failed read-receipt publish logs WARN and keeps the 204" {
        val f = publishScenario()
        try {
            h.exec("UPDATE chat_messages SET content = 'isi pesan rahasia' WHERE id = ?", f.m1)
            captureRoutesWarn { appender ->
                // markRead asserts the 204.
                h.withChat(FakeChatRealtimeClient(receiptFailureReason = "simulated outage")) { with(h) { markRead(f.tokA, f.x) } }
                val lines = appender.receiptFailedLines()
                lines shouldHaveSize 1
                val line = lines.single().formattedMessage
                line shouldContain "event=chat_read_receipt_publish_failed"
                line shouldContain "conversation_id=${f.x}"
                line shouldContain "error_class=simulated outage"
                line shouldNotContain "isi pesan rahasia"
                line shouldNotContain h.at(1).toString()
                line shouldNotContain h.cursor(f.x, f.a).toString()
            }
        } finally {
            h.cleanup(f.a, f.b)
        }
    }

    "Cancellation during the read-receipt publish is rethrown without a WARN" {
        val f = publishScenario()
        try {
            captureRoutesWarn { appender ->
                // The publish runs after the commit: by the time it is in flight, A's cursor is already stored.
                val inFlight = CompletableDeferred<Unit>()
                var publishCancelled = false
                val realtime =
                    FakeChatRealtimeClient(onReceipt = { _, _ ->
                        try {
                            inFlight.complete(Unit)
                            awaitCancellation()
                        } finally {
                            publishCancelled = true
                        }
                    })
                val movedBefore = h.cursor(f.x, f.a)
                var reachedAfter = false
                runBlocking {
                    val marked = h.repository.markRead(f.x, f.a)!!
                    val job =
                        launch {
                            publishReadReceipt(realtime, ReadReceiptBroadcast(f.x, f.a, marked.readThroughToPublish!!))
                            reachedAfter = true // only if the cancellation was swallowed
                        }
                    inFlight.await()
                    job.cancelAndJoin()
                }
                reachedAfter shouldBe false
                publishCancelled shouldBe true
                h.cursor(f.x, f.a)!! shouldBeGreaterThan movedBefore!!
                appender.receiptFailedLines().shouldBeEmpty()
            }
        } finally {
            h.cleanup(f.a, f.b)
        }
    }

    // ---- chat-conversations § not rate-limited -------------------------------------------------------------------

    "Many marks publish at most once per new partner message" {
        val (a, tokA) = h.seedUser()
        val (b, _) = h.seedUser()
        try {
            val x = h.conv(a, b)
            val realtime = FakeChatRealtimeClient()
            h.withChat(realtime) {
                with(h) {
                    h.message(x, b)
                    markRead(tokA, x)
                    h.message(x, b)
                    markRead(tokA, x)
                    repeat(10) { markRead(tokA, x) }
                }
            }
            realtime.receiptsFor(x) shouldHaveSize 2
        } finally {
            h.cleanup(a, b)
        }
    }

    // ---- chat-read-receipts § no push ----------------------------------------------------------------------------

    "A receipt creates no notification" {
        val (a, _) = h.seedUser()
        val (b, tokB) = h.seedUser()
        try {
            val x = h.conv(a, b)
            h.message(x, a, h.at(1))
            val notificationsBefore = h.notificationCount(a, b)
            val emitsBefore = NoopUnreadEmitter.emitted.get()
            val dispatchesBefore = h.dispatches.get()
            val realtime = FakeChatRealtimeClient()
            h.withChat(realtime) { with(h) { markRead(tokB, x) } }
            // The cursor moved and the event went out, and still nothing was notified or pushed.
            realtime.receiptsFor(x) shouldHaveSize 1
            h.notificationCount(a, b) shouldBe notificationsBefore
            NoopUnreadEmitter.emitted.get() shouldBe emitsBefore
            h.dispatches.get() shouldBe dispatchesBefore
        } finally {
            h.cleanup(a, b)
        }
    }
})

/** Sessions of this database waiting on a lock in a statement on `conversation_participants`. */
private fun lockWaiters(conn: Connection): Int =
    conn
        .prepareStatement(
            """
            SELECT count(*) FROM pg_stat_activity
             WHERE datname = current_database() AND wait_event_type = 'Lock' AND pid <> pg_backend_pid()
               AND query ILIKE '%conversation_participants%'
            """,
        ).use { ps -> ps.executeQuery().use { rs -> if (rs.next()) rs.getInt(1) else 0 } }
