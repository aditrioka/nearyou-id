package id.nearyou.app.ui.timeline

import id.nearyou.app.data.post.FakePostDeleteBackend
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** `mobile-post-deletion`: the ONE feed delete lifecycle Nearby + Global share. */
class TimelineDeleteControllerTest {
    @Test
    fun dismiss_issuesNoRequest() =
        runTest {
            val backend = FakePostDeleteBackend()
            val controller = TimelineDeleteController(backend.repository, backgroundScope)
            controller.onDeleteClicked("p1")
            assertEquals("p1", controller.deleteTarget.value)
            controller.onDialogDismissed()
            controller.onConfirmed()
            testScheduler.runCurrent()
            assertNull(controller.deleteTarget.value)
            assertEquals(emptyList(), backend.requests)
        }

    @Test
    fun confirm_closesTheDialog_andCallsTheRepositoryOnce() =
        runTest {
            val backend = FakePostDeleteBackend()
            val controller = TimelineDeleteController(backend.repository, backgroundScope)
            controller.onDeleteClicked("p1")
            controller.onConfirmed()
            controller.onConfirmed()
            testScheduler.runCurrent()
            assertNull(controller.deleteTarget.value, "confirming closes the dialog")
            assertEquals(listOf("p1"), backend.requests, "a second confirm without a target is a no-op")
            assertFalse(controller.deleteFailed.value)
            assertTrue("p1" in backend.repository.deletedPostIds.value)
        }

    @Test
    fun onDeleted_runsOnlyOnceTheServerConfirms() =
        runTest {
            var confirmed = 0
            val ok = TimelineDeleteController(FakePostDeleteBackend().repository, backgroundScope, onDeleted = { confirmed++ })
            ok.onDeleteClicked("p1")
            ok.onConfirmed()
            testScheduler.runCurrent()
            assertEquals(1, confirmed, "a confirmed delete reports once")

            val failing =
                TimelineDeleteController(
                    FakePostDeleteBackend(HttpStatusCode.InternalServerError).repository,
                    backgroundScope,
                    onDeleted = { confirmed++ },
                )
            failing.onDeleteClicked("p2")
            failing.onConfirmed()
            testScheduler.runCurrent()
            assertEquals(1, confirmed, "a failed delete never reports")
        }

    @Test
    fun networkError_raisesTheOneShot_andMessageShownClearsIt() =
        runTest {
            val backend = FakePostDeleteBackend(HttpStatusCode.InternalServerError)
            val controller = TimelineDeleteController(backend.repository, backgroundScope)
            controller.onDeleteClicked("p1")
            controller.onConfirmed()
            testScheduler.runCurrent()
            assertTrue(controller.deleteFailed.value)
            controller.onMessageShown()
            assertFalse(controller.deleteFailed.value)
        }
}
