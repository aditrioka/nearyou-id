package id.nearyou.app.screens.post

import androidx.lifecycle.ViewModelStore
import id.nearyou.app.data.profile.SelfIdentity
import id.nearyou.app.data.profile.SelfProfileCache
import id.nearyou.app.image.FakeImagePicker
import id.nearyou.app.image.FakeImageUploadRepository
import id.nearyou.app.image.ImageUploadOutcome
import id.nearyou.app.post.FakeCreatePostFlow
import id.nearyou.app.post.PostCreationOutcome
import id.nearyou.app.profile.FakeProfileFlow
import id.nearyou.app.profile.ProfileOutcome
import id.nearyou.app.screens.username.FakeSelfUserIdProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * commonTest coverage of [PostCreationViewModel] (task 7.1) — the composer's gating + two-step submit +
 * outcome→state logic, drivable without a device/emulator via fakes for every seam:
 *  - the Premium gate (Premium tap opens the picker; Free tap routes to the paywall and does NOT open the
 *    picker; a self-read failure degrades to Free);
 *  - the upload lifecycle (a Success → Attached preview; a cancelled pick → no upload; a failure → Failed;
 *    remove clears the attachment);
 *  - the create submit attaches the uploaded id ONLY when an image is attached (a text-only post / a failed
 *    upload carry no id);
 *  - the "Posting" CTA gating while an upload is in flight (asserted via the pure projection the screen uses).
 *
 * A `StandardTestDispatcher` is set as Dispatchers.Main so `viewModelScope` (Main.immediate) runs on the
 * test scheduler — `advanceUntilIdle()` then drains the on-entry resolution + the launched pick/upload/submit
 * jobs deterministically. The [FakeImageUploadRepository] runs the upload on the test scheduler (no real HTTP
 * that would resume off-scheduler and race the assertions).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PostCreationViewModelTest {
    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel(
        createFlow: FakeCreatePostFlow = FakeCreatePostFlow(),
        imagePicker: FakeImagePicker = FakeImagePicker(),
        uploader: FakeImageUploadRepository = FakeImageUploadRepository(),
        profileOutcome: ProfileOutcome = profileOutcome(isPremium = true),
        selfUserId: String? = "self-id",
        selfProfileCache: SelfProfileCache = SelfProfileCache(),
    ): PostCreationViewModel =
        PostCreationViewModel(
            flow = createFlow,
            imagePicker = imagePicker,
            imageUploader = uploader,
            profileFlow = FakeProfileFlow(profileOutcome = profileOutcome),
            selfUserIdProvider = FakeSelfUserIdProvider(selfUserId),
            selfProfileCache = selfProfileCache,
        )

    private val PostCreationViewModel.ui: PostCreationScreenState get() = uiState.value

    private fun profileOutcome(isPremium: Boolean): ProfileOutcome =
        ProfileOutcome.Loaded(FakeProfileFlow.sampleProfile(userId = "self-id", isSelf = true).copy(isPremium = isPremium))

    // ---- The Premium gate ----

    @Test
    fun `premium viewer attach opens the picker`() =
        runTest {
            val picker = FakeImagePicker()
            val vm = viewModel(imagePicker = picker)
            advanceUntilIdle() // resolve isPremium = true
            assertEquals(true, vm.ui.isPremium)

            vm.onAttachClick()
            advanceUntilIdle()
            assertEquals(1, picker.pickInvocationCount, "a Premium attach invokes the OS picker")
            assertFalse(vm.ui.routeToPaywall, "a Premium attach does NOT route to the paywall")
        }

    @Test
    fun `free viewer attach routes to the paywall and does NOT open the picker`() =
        runTest {
            val picker = FakeImagePicker()
            val vm = viewModel(imagePicker = picker, profileOutcome = profileOutcome(isPremium = false))
            advanceUntilIdle() // resolve isPremium = false
            assertEquals(false, vm.ui.isPremium)

            vm.onAttachClick()
            advanceUntilIdle()
            assertEquals(0, picker.pickInvocationCount, "a Free attach must NOT invoke the picker")
            assertTrue(vm.ui.routeToPaywall, "a Free attach raises the paywall one-shot")

            vm.onPaywallRouted()
            assertFalse(vm.ui.routeToPaywall, "the one-shot clears after routing")
        }

    @Test
    fun `a self-read failure degrades to Free - no picker and upsell instead`() =
        runTest {
            val picker = FakeImagePicker()
            val vm = viewModel(imagePicker = picker, profileOutcome = ProfileOutcome.NetworkError)
            advanceUntilIdle()
            assertEquals(false, vm.ui.isPremium, "a failed self-read degrades to Free")
            vm.onAttachClick()
            advanceUntilIdle()
            assertEquals(0, picker.pickInvocationCount)
            assertTrue(vm.ui.routeToPaywall)
        }

    // ---- The two-step upload lifecycle ----

    @Test
    fun `a successful upload yields an Attached preview carrying the image id and delivery url`() =
        runTest {
            val vm = viewModel()
            advanceUntilIdle()
            vm.onAttachClick()
            advanceUntilIdle()
            val attached = assertIs<ImageAttachUiState.Attached>(vm.ui.imageAttach)
            assertEquals("img-abc", attached.imageId)
            assertEquals("https://img/abc/public", attached.deliveryUrl)
        }

    @Test
    fun `a cancelled selection attempts no upload and leaves the attachment None`() =
        runTest {
            val uploader = FakeImageUploadRepository()
            // picked = null simulates the user dismissing the OS picker.
            val vm = viewModel(imagePicker = FakeImagePicker(picked = null), uploader = uploader)
            advanceUntilIdle()
            vm.onAttachClick()
            advanceUntilIdle()
            assertEquals(ImageAttachUiState.None, vm.ui.imageAttach, "a cancelled pick leaves None")
            assertEquals(0, uploader.uploadInvocationCount, "a cancelled pick attempts no upload")
        }

    @Test
    fun `a moderation-rejected upload yields a Failed state`() =
        runTest {
            val vm = viewModel(uploader = FakeImageUploadRepository(outcome = ImageUploadOutcome.ModerationRejected))
            advanceUntilIdle()
            vm.onAttachClick()
            advanceUntilIdle()
            val failed = assertIs<ImageAttachUiState.Failed>(vm.ui.imageAttach)
            assertEquals(ImageUploadError.MODERATION_REJECTED, failed.error)
        }

    @Test
    fun `remove clears an attached image so the next post is text-only`() =
        runTest {
            val createFlow = FakeCreatePostFlow()
            val vm = viewModel(createFlow = createFlow)
            advanceUntilIdle()
            vm.onContentChange("halo")
            vm.onAttachClick()
            advanceUntilIdle()
            assertIs<ImageAttachUiState.Attached>(vm.ui.imageAttach)

            vm.onRemoveImage()
            assertEquals(ImageAttachUiState.None, vm.ui.imageAttach)

            vm.onSubmit()
            advanceUntilIdle()
            assertNull(createFlow.lastSubmittedImageId, "after remove, the create carries no image id (text-only)")
        }

    // ---- The post-cap dialog (cap-upsell-parity) ----

    @Test
    fun `a 429 holds RateLimited until the cap dialog is dismissed and keeps the draft`() =
        runTest {
            val vm = viewModel(createFlow = FakeCreatePostFlow(outcome = PostCreationOutcome.RateLimited(retryAfterSeconds = 1_140)))
            advanceUntilIdle()
            vm.onContentChange("halo")

            vm.onSubmit()
            advanceUntilIdle()
            assertEquals(PostCreationOutcome.RateLimited(retryAfterSeconds = 1_140), vm.ui.outcome)

            vm.onCapDialogDismissed()
            assertNull(vm.ui.outcome, "dismissing the cap dialog clears the outcome")
            assertEquals("halo", vm.ui.content, "the draft survives the cap dialog")
        }

    // ---- The two-step submit: image_id present ONLY when attached ----

    @Test
    fun `posting with an attached image threads the uploaded id into the create request`() =
        runTest {
            val createFlow = FakeCreatePostFlow()
            val vm = viewModel(createFlow = createFlow)
            advanceUntilIdle()
            vm.onContentChange("halo")
            vm.onAttachClick()
            advanceUntilIdle()

            vm.onSubmit()
            advanceUntilIdle()
            assertEquals("img-abc", createFlow.lastSubmittedImageId, "the create body carries the uploaded image id")
            assertEquals("halo", createFlow.lastSubmittedContent)
        }

    @Test
    fun `posting a text-only post carries no image id`() =
        runTest {
            val createFlow = FakeCreatePostFlow()
            val vm = viewModel(createFlow = createFlow)
            advanceUntilIdle()
            vm.onContentChange("halo")

            vm.onSubmit()
            advanceUntilIdle()
            assertNull(createFlow.lastSubmittedImageId, "a text-only post carries no image id")
        }

    @Test
    fun `a failed upload never lets a post reference the image`() =
        runTest {
            val createFlow = FakeCreatePostFlow()
            val vm =
                viewModel(
                    createFlow = createFlow,
                    uploader = FakeImageUploadRepository(outcome = ImageUploadOutcome.ModerationRejected),
                )
            advanceUntilIdle()
            vm.onContentChange("halo")
            vm.onAttachClick()
            advanceUntilIdle()
            assertIs<ImageAttachUiState.Failed>(vm.ui.imageAttach)

            vm.onSubmit()
            advanceUntilIdle()
            assertNull(createFlow.lastSubmittedImageId, "a failed upload must never submit a post referencing the image")
        }

    // ---- The frame-6 self avatar (#574): the reply composer's identity source, no extra read ----

    @Test
    fun `the self avatar identity comes from the on-entry self read`() =
        runTest {
            val vm = viewModel()
            advanceUntilIdle()
            assertEquals(SelfIdentity("self-id", "raka.jkt", "Raka Pratama"), vm.ui.selfIdentity)
        }

    @Test
    fun `a cached self identity wins over the read and follows cache updates`() =
        runTest {
            val cached = FakeProfileFlow.sampleProfile(userId = "self-id", isSelf = true).copy(displayName = "Raka Baru")
            val cache = SelfProfileCache().apply { remember(cached) }
            val vm = viewModel(selfProfileCache = cache)
            advanceUntilIdle()
            assertEquals("Raka Baru", vm.ui.selfIdentity?.displayName, "the app-wide cache entry is preferred")

            cache.remember(cached.copy(displayName = "Raka Lagi"))
            advanceUntilIdle()
            assertEquals("Raka Lagi", vm.ui.selfIdentity?.displayName, "a later self read (e.g. an edit) updates the avatar")
        }

    @Test
    fun `no avatar when the self read fails or returns someone else or another account is cached`() =
        runTest {
            assertNull(viewModel(profileOutcome = ProfileOutcome.NetworkError).also { advanceUntilIdle() }.ui.selfIdentity)
            val other = ProfileOutcome.Loaded(FakeProfileFlow.sampleProfile(userId = "someone", isSelf = false))
            assertNull(
                viewModel(profileOutcome = other).also { advanceUntilIdle() }.ui.selfIdentity,
                "a non-self profile is never the avatar",
            )
            val previousAccount = SelfProfileCache().apply { remember(FakeProfileFlow.sampleProfile(userId = "old-id", isSelf = true)) }
            val vm = viewModel(profileOutcome = ProfileOutcome.NetworkError, selfProfileCache = previousAccount)
            advanceUntilIdle()
            assertNull(vm.ui.selfIdentity, "a cached identity of another user id never shows")
        }

    @Test
    fun `no avatar without a signed-in user id`() =
        runTest {
            val vm = viewModel(selfUserId = null)
            advanceUntilIdle()
            assertNull(vm.ui.selfIdentity)
            assertEquals(false, vm.ui.isPremium, "no id still degrades the gate to Free")
        }

    // ---- The single screen state carries the CTA gate (docs/11 § 2.2 consolidation) ----

    @Test
    fun `the screen state form projects the draft and the in-flight submit`() =
        runTest {
            val createFlow = FakeCreatePostFlow(suspendForever = true)
            val vm = viewModel(createFlow = createFlow)
            advanceUntilIdle()
            assertFalse(vm.ui.form.submitEnabled, "a blank draft cannot be posted")
            vm.onContentChange("halo")
            advanceUntilIdle()
            assertTrue(vm.ui.form.submitEnabled)
            assertEquals(4, vm.ui.form.charCount)

            vm.onSubmit()
            vm.onSubmit() // a same-frame double tap must not double-POST
            advanceUntilIdle()
            assertTrue(vm.ui.form.loading, "the parked submit shows the loading state")
            assertFalse(vm.ui.form.submitEnabled, "the CTA is disabled while the submit is in flight")
            assertEquals(1, createFlow.submitInvocationCount, "the in-flight claim is synchronous")
        }

    // mobile-post-creation § "A post on its way survives closing the composer".
    @Test
    fun `a post on its way is sent when the composer closes and only a success says so`() =
        runTest {
            for ((outcome, told) in listOf(PostCreationOutcome.Success("p1") to 1, PostCreationOutcome.NetworkError to 0)) {
                val gate = CompletableDeferred<Unit>()
                val createFlow = FakeCreatePostFlow(outcome, gate = gate)
                val vm = viewModel(createFlow = createFlow)
                val store = ViewModelStore().apply { put("composer", vm) }
                var arrived = 0
                vm.onPosted = { arrived++ }
                vm.onContentChange("halo")
                vm.onSubmit()
                advanceUntilIdle()
                store.clear()
                gate.complete(Unit)
                advanceUntilIdle()
                assertEquals(1, createFlow.submitsCompleted, "$outcome: the post was not cancelled")
                assertEquals(told, arrived, "$outcome")
            }
        }

    // mobile-post-creation § "A post that arrives after a rotation reaches the current screen".
    @Test
    fun `a post that arrives after a rotation is told to the new screen`() =
        runTest {
            val gate = CompletableDeferred<Unit>()
            val vm = viewModel(createFlow = FakeCreatePostFlow(gate = gate))
            val told = mutableListOf<String>()
            vm.onPosted = { told += "old" }
            vm.onContentChange("halo")
            vm.onSubmit()
            advanceUntilIdle()
            vm.onPosted = { told += "new" }
            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(PostCreationOutcome.Success("p1"), vm.ui.outcome)
            assertEquals(listOf("new"), told)
        }

    // mobile-post-creation § "An image upload stops with the composer".
    @Test
    fun `an image upload stops when the composer closes`() =
        runTest {
            val uploader = FakeImageUploadRepository(suspendForever = true)
            val vm = viewModel(uploader = uploader)
            val store = ViewModelStore().apply { put("composer", vm) }
            advanceUntilIdle()
            vm.onAttachClick()
            advanceUntilIdle()
            assertEquals(1 to 0, uploader.uploadInvocationCount to uploader.uploadsCancelled)
            store.clear()
            advanceUntilIdle()
            assertEquals(1, uploader.uploadsCancelled)
        }

    // ---- The "Posting" CTA gating while an upload is in flight ----

    @Test
    fun `the attach state is Uploading while the upload is in flight`() =
        runTest {
            // suspendForever uploader → the upload job parks in the Uploading phase; assert the VM reflects it
            // (the screen then disables the CTA via the imageUploading projection input).
            val vm = viewModel(uploader = FakeImageUploadRepository(suspendForever = true))
            advanceUntilIdle()
            vm.onAttachClick()
            advanceUntilIdle()
            assertEquals(ImageAttachUiState.Uploading, vm.ui.imageAttach, "the upload parks in the Uploading phase")
        }

    @Test
    fun `the CTA projection is disabled while an image upload is in flight`() {
        // The pure projection the screen feeds into the CTA-enable gate (no coroutines needed).
        val uploading =
            postCreationUiState(content = "halo", outcome = null, inFlight = false, imageUploading = true)
        assertFalse(uploading.submitEnabled, "the Posting CTA must be disabled while an image upload is in flight")
        val resolved =
            postCreationUiState(content = "halo", outcome = null, inFlight = false, imageUploading = false)
        assertTrue(resolved.submitEnabled, "a valid post with no in-flight upload is submittable")
    }
}
