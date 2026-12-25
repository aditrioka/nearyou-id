package id.nearyou.app.screens.post

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import id.nearyou.app.auth.SelfUserIdProvider
import id.nearyou.app.data.profile.SelfIdentity
import id.nearyou.app.data.profile.SelfProfileCache
import id.nearyou.app.image.ImagePicker
import id.nearyou.app.image.ImageUploadOutcome
import id.nearyou.app.image.ImageUploader
import id.nearyou.app.post.CreatePostFlow
import id.nearyou.app.post.PostCreationOutcome
import id.nearyou.app.profile.ProfileFlow
import id.nearyou.app.profile.ProfileOutcome
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

/**
 * The composer's single screen state (docs/11 § 2.2: one `StateFlow` per ViewModel):
 *  - the draft [content] + the create lifecycle ([outcome] / [inFlight]); [form] is the pure
 *    [postCreationUiState] projection the counter, the CTA gate and the banner read;
 *  - [imageAttach], the image-attach two-step sub-state;
 *  - [isPremium], the on-entry self-Premium gate: `null` while the self read is in flight (the attach affordance
 *    is disabled until resolved, avoiding a wrong-gate race); a read failure degrades to `false` (Free) and the
 *    reactive upload 403 backstops;
 *  - [routeToPaywall], a one-shot raised when a Free viewer taps attach, cleared by [PostCreationViewModel.onPaywallRouted];
 *  - [selfIdentity], the viewer's own identity for the frame-6 composer avatar (`null` → no avatar).
 */
data class PostCreationScreenState(
    val content: String = "",
    val outcome: PostCreationOutcome? = null,
    val inFlight: Boolean = false,
    val imageAttach: ImageAttachUiState = ImageAttachUiState.None,
    val isPremium: Boolean? = null,
    val routeToPaywall: Boolean = false,
    val selfIdentity: SelfIdentity? = null,
) {
    val form: PostCreationUiState
        get() = postCreationUiState(content, outcome, inFlight, imageUploading = imageAttach is ImageAttachUiState.Uploading)
}

/**
 * The `PostCreationRoute`-scoped state holder (docs/11 §2.2): an androidx [ViewModel] in commonMain,
 * obtained via `viewModel { … }` scoped to the Nav3 entry (the pushed-route precedent the composer FAB
 * pushes). It owns the composer's full state so the screen stays a thin renderer, exposed as ONE
 * [uiState] ([PostCreationScreenState]): the draft + create lifecycle, the on-entry self-Premium resolution
 * (a self-profile read, mirroring [id.nearyou.app.screens.username.UsernameCustomizationViewModel]'s gate),
 * the image-attach two-step flow (pick → upload → preview / mapped error), the route-to-paywall one-shot,
 * and the frame-6 self avatar.
 *
 * The self avatar reuses the reply composer's identity source (post-detail-follow-and-self-avatar): the
 * app-wide [SelfProfileCache] entry for the signed-in user, else the identity of the on-entry self read the
 * Premium gate already makes (which `ProfileRepository` also writes through to the cache) — no extra read.
 *
 * PII / privacy discipline (design D7): this VM NEVER logs the image bytes (the picked bytes live only
 * on the stack while the upload runs) and never the coordinate (the coordinate is acquired entirely inside
 * [CreatePostFlow.submit]). The submit re-entrancy guard (`inFlight`) is claimed synchronously;
 * `CancellationException` is rethrown everywhere (structured concurrency).
 */
class PostCreationViewModel(
    private val flow: CreatePostFlow,
    private val imagePicker: ImagePicker,
    private val imageUploader: ImageUploader,
    private val profileFlow: ProfileFlow,
    private val selfUserIdProvider: SelfUserIdProvider,
    selfProfileCache: SelfProfileCache,
) : ViewModel() {
    private val state = MutableStateFlow(PostCreationScreenState())

    /** The one screen state. It is the VM's state itself (nothing to derive), so it is exposed directly — the
     *  content field reads its value with no extra async hop between a keystroke and the field. */
    val uiState: StateFlow<PostCreationScreenState> = state.asStateFlow()

    /** Called for every post that arrives. [uiState] cannot say it: the screen stops reading it as soon as it starts to
     *  close. The screen keeps this on the callback of its current composition, also after a rotation. */
    var onPosted: () -> Unit = {}

    private var imageJob: Job? = null

    init {
        resolveSelfOnEntry(selfProfileCache)
    }

    /** On-entry: resolve the self profile → seed the Premium gate + the avatar identity. A missing id or a read
     *  failure degrades to Free with no avatar (the reactive upload 403 then governs — never an error wall,
     *  mirroring the username gate). The avatar follows the cache entry for THIS user id (instant when another
     *  surface already read the self profile; a later edit updates it), else the read's own identity. */
    private fun resolveSelfOnEntry(selfProfileCache: SelfProfileCache) {
        viewModelScope.launch {
            val id = selfUserIdProvider.selfUserId()
            if (id == null) {
                state.update { it.copy(isPremium = false) }
                return@launch
            }
            launch {
                selfProfileCache.identity.collect { cached ->
                    if (cached?.userId == id) state.update { it.copy(selfIdentity = cached) }
                }
            }
            // NotFound / NetworkError on the self read → Free (reactive 403 backstops correctness), no avatar.
            val profile = (profileFlow.loadProfile(id) as? ProfileOutcome.Loaded)?.profile
            val readIdentity =
                profile?.takeIf { it.isSelf && it.userId == id }?.let { SelfIdentity(it.userId, it.username, it.displayName) }
            state.update { it.copy(isPremium = profile?.isPremium ?: false, selfIdentity = it.selfIdentity ?: readIdentity) }
        }
    }

    /** The content field's change handler. */
    fun onContentChange(raw: String) {
        state.update { it.copy(content = raw) }
    }

    /**
     * The attach affordance tap. A Premium viewer → open the OS picker, then upload the chosen image
     * (two-step flow). A Free viewer → raise the paywall one-shot WITHOUT invoking the picker (the spec's
     * "Free viewer is upsold, not given the picker"). The screen keeps the affordance disabled until Premium
     * has resolved. Re-entrancy is blocked while a pick/upload job is already in flight.
     */
    fun onAttachClick() {
        if (state.value.isPremium != true) {
            // Free (or a failed/absent self-read → Free): upsell, never the picker.
            state.update { it.copy(routeToPaywall = true) }
            return
        }
        if (imageJob?.isActive == true) return
        imageJob =
            viewModelScope.launch {
                // 1. OS picker (no runtime permission). A cancelled selection (null) leaves the state at
                //    its current value and attempts no upload.
                val picked =
                    try {
                        imagePicker.pick()
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (_: Throwable) {
                        // A picker failure is treated as "no image" (never crashes the composer).
                        null
                    }
                if (picked == null) return@launch

                // 2. Upload (the bytes are NEVER logged). Show the in-progress state first.
                state.update { it.copy(imageAttach = ImageAttachUiState.Uploading) }
                val outcome =
                    try {
                        imageUploader.upload(bytes = picked.bytes, mime = picked.mime)
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (_: Throwable) {
                        // The repository maps transport failures to ImageUploadOutcome.Network already; this
                        // is the last-resort guard so an unexpected throw still resolves to a terminal state.
                        ImageUploadOutcome.Network
                    }
                // 3. Map every outcome → a distinct terminal sub-state (Attached preview / Failed message).
                state.update { it.copy(imageAttach = outcome.toAttachState()) }
            }
    }

    /** Remove the previewed/failed image: clear the attachment so the next post is text-only. Cancels any
     *  in-flight pick/upload too (the user explicitly abandoned the attachment). */
    fun onRemoveImage() {
        imageJob?.cancel()
        state.update { it.copy(imageAttach = ImageAttachUiState.None) }
    }

    /**
     * Submit the post (the CTA + the network-error retry both call this). Re-entrancy is blocked while a
     * submit is in flight; the in-flight slot is claimed SYNCHRONOUSLY (a same-frame double-tap must not
     * double-POST the non-idempotent create, 2026-06-10 audit 05-#10). The attached image id (only present
     * on [ImageAttachUiState.Attached]) is threaded into the create request; a failed/missing upload
     * carries no id, so a post can never reference a dangling image.
     *
     * Must-complete (docs/11 §2.2): closing the composer clears this ViewModel, but not the post on its way.
     */
    fun onSubmit() {
        val current = state.value
        if (current.inFlight) return
        val attachedImageId = (current.imageAttach as? ImageAttachUiState.Attached)?.imageId
        state.update { it.copy(inFlight = true) }
        viewModelScope.launch {
            try {
                val outcome =
                    withContext(NonCancellable) {
                        flow.submit(content = current.content, imageId = attachedImageId).also {
                            if (it is PostCreationOutcome.Success) onPosted()
                        }
                    }
                state.update { it.copy(outcome = outcome) }
            } finally {
                state.update { it.copy(inFlight = false) }
            }
        }
    }

    /** The paywall one-shot consumer: clears `routeToPaywall` after the screen routes to the paywall. */
    fun onPaywallRouted() {
        state.update { it.copy(routeToPaywall = false) }
    }

    /** The post-cap dialog consumer (cap-upsell-parity): clears a `RateLimited` outcome when the dialog is
     *  dismissed or its CTA routes to the paywall. The typed content is untouched. */
    fun onCapDialogDismissed() {
        state.update { if (it.outcome is PostCreationOutcome.RateLimited) it.copy(outcome = null) else it }
    }
}
