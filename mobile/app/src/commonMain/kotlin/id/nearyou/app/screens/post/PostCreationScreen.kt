package id.nearyou.app.screens.post

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.compose.AsyncImage
import id.nearyou.app.auth.SelfUserIdProvider
import id.nearyou.app.data.profile.SelfProfileCache
import id.nearyou.app.image.ImagePicker
import id.nearyou.app.image.ImageUploader
import id.nearyou.app.location.LocationPermissionController
import id.nearyou.app.post.CreatePostFlow
import id.nearyou.app.post.PostCreationOutcome
import id.nearyou.app.profile.ProfileFlow
import id.nearyou.app.screens.routing.PaywallEntry
import id.nearyou.app.ui.billing.rememberPremiumActivating
import id.nearyou.app.ui.components.CloseNavigationIcon
import id.nearyou.app.ui.components.DailyCapUpsellDialog
import id.nearyou.app.ui.components.LetterAvatar
import id.nearyou.app.ui.components.PremiumActivatingDialog
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.cta_post
import id.nearyou.resources.generated.resources.cta_retry
import id.nearyou.resources.generated.resources.ic_action_clear
import id.nearyou.resources.generated.resources.ic_post_image
import id.nearyou.resources.generated.resources.ic_post_location
import id.nearyou.resources.generated.resources.ic_privacy_shield
import id.nearyou.resources.generated.resources.location_open_settings
import id.nearyou.resources.generated.resources.position_unavailable
import id.nearyou.resources.generated.resources.post_create_attach_image
import id.nearyou.resources.generated.resources.post_create_attach_image_cd
import id.nearyou.resources.generated.resources.post_create_cap_upsell
import id.nearyou.resources.generated.resources.post_create_char_counter
import id.nearyou.resources.generated.resources.post_create_content_placeholder
import id.nearyou.resources.generated.resources.post_create_error_empty
import id.nearyou.resources.generated.resources.post_create_error_location
import id.nearyou.resources.generated.resources.post_create_error_moderated
import id.nearyou.resources.generated.resources.post_create_error_too_long
import id.nearyou.resources.generated.resources.post_create_image_error_feature_disabled
import id.nearyou.resources.generated.resources.post_create_image_error_moderation_rejected
import id.nearyou.resources.generated.resources.post_create_image_error_network
import id.nearyou.resources.generated.resources.post_create_image_error_premium_required
import id.nearyou.resources.generated.resources.post_create_image_error_quota_exceeded
import id.nearyou.resources.generated.resources.post_create_image_error_throttled
import id.nearyou.resources.generated.resources.post_create_image_error_too_large
import id.nearyou.resources.generated.resources.post_create_image_error_unavailable
import id.nearyou.resources.generated.resources.post_create_image_remove_cd
import id.nearyou.resources.generated.resources.post_create_image_uploading
import id.nearyou.resources.generated.resources.post_create_loading
import id.nearyou.resources.generated.resources.post_create_location_chip
import id.nearyou.resources.generated.resources.post_create_location_unavailable
import id.nearyou.resources.generated.resources.post_create_privacy_note
import id.nearyou.resources.generated.resources.post_create_title
import id.nearyou.resources.generated.resources.post_image_alt
import id.nearyou.resources.generated.resources.signin_error_network
import id.nearyou.resources.theme.locationPin
import id.nearyou.resources.theme.locationPinContainer
import id.nearyou.resources.theme.onLocationPinContainer
import id.nearyou.resources.theme.success
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

/** Test tag on the multiline content field — lets the screen test target it for text input. */
const val POST_CONTENT_FIELD_TAG: String = "postContentField"

/** Test tag on the app bar's close ✕ (mockup frame 6 `.appbar .iconbtn.lead`). */
const val POST_CREATE_CLOSE_TAG: String = "postCreateClose"

/** Test tag on the app bar's filled "Posting" CTA (mockup frame 6 `.btn.filled.sm`). */
const val POST_SUBMIT_TAG: String = "postSubmit"

/** Test tag on the viewer's own avatar beside the field (mockup frame 6 `.composer-body .avatar`). */
const val POST_CREATE_AVATAR_TAG: String = "postCreateAvatar"

/** Test tag on the image-attach affordance (`image-attached-posts`, mockup frame 6 image button). */
const val POST_ATTACH_IMAGE_TAG: String = "postAttachImage"

/** Test tag on the in-composer image preview thumbnail (present only on a successful upload). */
const val POST_IMAGE_PREVIEW_TAG: String = "postImagePreview"

/** Test tag on the remove-image affordance (present only while an image is previewed). */
const val POST_IMAGE_REMOVE_TAG: String = "postImageRemove"

/**
 * The first content-creation surface — the post composer
 * ([PostCreationRoute][id.nearyou.app.screens.routing.PostCreationRoute]), appended to the back stack
 * by the home-surface FAB. Mockup frame 6 is a full-screen dialog (#574): an M3 `TopAppBar` with the shared
 * [CloseNavigationIcon] ✕ ([onClose]), the title, and the filled "Posting" CTA; below it the viewer's own
 * [LetterAvatar] beside a borderless multiline content field, the coral location chip (static label — no
 * city/coordinate) + the UU-PDP privacy note (mobile-mockup-visual-conformance), a **Premium image-attach
 * affordance** (image-attached-posts, the activated mockup frame 6 image button) with its two-step
 * upload → preview/remove sub-UI, and an outcome-driven error banner; the live Unicode-code-point `N/280`
 * counter sits right-aligned in the bottom composer bar. Everything renders under `NearYouTheme` (applied by
 * the host) with every string via `stringResource` (zero literals). The composer is a root-stack overlay, so
 * it owns its `Scaffold`; the bottom bar keeps itself above the navigation bar and the IME.
 *
 * Layering (design D2): observes a route-scoped [PostCreationViewModel] (production deps: [CreatePostFlow],
 * [ImagePicker], [ImageUploader], [ProfileFlow], [SelfUserIdProvider], [SelfProfileCache]) through its one
 * `uiState`; the VM owns content / the create lifecycle / the on-entry self-Premium gate / the image-attach
 * two-step flow / the self avatar identity. The coordinate is acquired and the POST issued entirely inside
 * `flow.submit(...)` — this screen never sees the `LatLng` (PII discipline, design D7): no coordinate is
 * rendered and the success path pops without echoing the actual location. The image bytes never reach this
 * screen (the VM uploads them; only the opaque delivery URL reaches the thumbnail). Automatic-location-only —
 * there is deliberately NO map, draggable pin, manual coordinate-entry field, or place search (design D1 / #144).
 *
 * Gating (mobile-image-attachment): the attach affordance routes a Premium viewer to the OS picker and a
 * Free viewer to the shared paywall (the hoisted [onActivatePremium] with `IMAGE_ATTACH`; `appEntryProvider`
 * pushes `PaywallRoute(entry)`) — the picker is NEVER invoked for a Free viewer. The Free 10/day post cap
 * (a `429`) shows the shared frame-18 cap dialog with a live countdown, the draft kept; its CTA invokes
 * [onActivatePremium] with `POST_CAP` (cap-upsell-parity). No Firebase Remote Config
 * client is introduced; the backend stays the authority on the `image_upload_enabled` flag (a
 * `FeatureDisabled` upload outcome renders the "not available yet" state).
 *
 * On `Success` the composer invokes [onPostCreated], wired by
 * [appEntryProvider][id.nearyou.app.screens.routing.appEntryProvider] to raise the feed-reload signal and
 * `backStack.removeLastOrNull()` (the Nav3 equivalent of pop) to return to the home surface. [onClose] (the ✕)
 * is wired to the same pop WITHOUT the signal — leaving without a post never reloads the feeds.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PostCreationScreen(
    onClose: () -> Unit,
    onPostCreated: () -> Unit,
    onActivatePremium: (PaywallEntry) -> Unit = {},
) {
    val flow = koinInject<CreatePostFlow>()
    val imagePicker = koinInject<ImagePicker>()
    val imageUploader = koinInject<ImageUploader>()
    val profileFlow = koinInject<ProfileFlow>()
    val selfUserIdProvider = koinInject<SelfUserIdProvider>()
    val selfProfileCache = koinInject<SelfProfileCache>()
    val permissionController = koinInject<LocationPermissionController>()

    val viewModel =
        viewModel {
            PostCreationViewModel(flow, imagePicker, imageUploader, profileFlow, selfUserIdProvider, selfProfileCache)
        }
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val uiState = state.form

    // Navigate from an effect (never mutate the back stack during composition). On Success the
    // composer pops back to the home surface (via onPostCreated → backStack.removeLastOrNull()). The host
    // (appEntryProvider) raises the feed-reload signal so Nearby + Global show the new post (#173); the composer
    // itself stays feed-agnostic and emits no feed signal.
    LaunchedEffect(state.outcome) {
        if (state.outcome is PostCreationOutcome.Success) {
            onPostCreated()
        }
    }
    // The Free-viewer upsell one-shot (mobile-image-attachment): when the VM raises routeToPaywall (a Free
    // viewer tapped attach — the picker was NOT invoked), route to the shared paywall via the host, then
    // clear the flag. Mirrors the timeline cap dialog's onActivatePremium hand-off. After a confirmed
    // purchase the Free read is the server tier lagging the webhook (#517): the same one-shot shows the
    // activating notice instead, so a buyer is never sent to buy again; dismissing clears it.
    val premiumActivating = rememberPremiumActivating()
    LaunchedEffect(state.routeToPaywall, premiumActivating) {
        if (state.routeToPaywall && !premiumActivating) {
            onActivatePremium(PaywallEntry.IMAGE_ATTACH)
            viewModel.onPaywallRouted()
        }
    }
    if (state.routeToPaywall && premiumActivating) {
        PremiumActivatingDialog(onDismiss = viewModel::onPaywallRouted)
    }

    // The Free 10/day post cap (cap-upsell-parity, frame 18): shown while the VM's outcome is RateLimited;
    // every dismissal path clears it (onCapDialogDismissed). The content field is untouched.
    (state.outcome as? PostCreationOutcome.RateLimited)?.let { rateLimited ->
        DailyCapUpsellDialog(
            retryAfterSeconds = rateLimited.retryAfterSeconds,
            body = { countdown -> stringResource(Res.string.post_create_cap_upsell, countdown) },
            onDismiss = viewModel::onCapDialogDismissed,
            onActivatePremium = {
                viewModel.onCapDialogDismissed()
                onActivatePremium(PaywallEntry.POST_CAP)
            },
        )
    }

    val ctaText =
        if (uiState.loading) {
            stringResource(Res.string.post_create_loading)
        } else {
            stringResource(Res.string.cta_post)
        }

    val bannerText: String? =
        uiState.banner?.let { banner ->
            when (banner) {
                PostCreationBanner.CONTENT_EMPTY -> stringResource(Res.string.post_create_error_empty)
                PostCreationBanner.CONTENT_TOO_LONG -> stringResource(Res.string.post_create_error_too_long)
                PostCreationBanner.LOCATION_OUT_OF_BOUNDS -> stringResource(Res.string.post_create_error_location)
                PostCreationBanner.CONTENT_REJECTED -> stringResource(Res.string.post_create_error_moderated)
                PostCreationBanner.LOCATION_UNAVAILABLE -> stringResource(Res.string.post_create_location_unavailable)
                PostCreationBanner.POSITION_UNAVAILABLE -> stringResource(Res.string.position_unavailable)
                PostCreationBanner.NETWORK -> stringResource(Res.string.signin_error_network)
            }
        }

    Scaffold(
        topBar = {
            // Frame 6 .appbar: ✕ · title (spec-pinned post_create_title) · the filled "Posting" CTA, which keeps
            // the projection's enable gate (blank / over-limit / in-flight / image uploading) and loading copy.
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(Res.string.post_create_title),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    CloseNavigationIcon(onClick = onClose, modifier = Modifier.testTag(POST_CREATE_CLOSE_TAG))
                },
                actions = {
                    Button(
                        onClick = viewModel::onSubmit,
                        enabled = uiState.submitEnabled,
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        modifier = Modifier.padding(end = 8.dp).testTag(POST_SUBMIT_TAG),
                    ) {
                        Text(text = ctaText)
                    }
                },
            )
        },
        bottomBar = {
            // Frame 6 .composer-bar: the outline-variant top rule + the right-aligned live counter, kept above
            // the navigation bar and the IME.
            Column(modifier = Modifier.fillMaxWidth().navigationBarsPadding().imePadding()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Text(
                    text = stringResource(Res.string.post_create_char_counter, uiState.charCount),
                    style = MaterialTheme.typography.labelMedium,
                    color =
                        if (uiState.overLimit) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    textAlign = TextAlign.End,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
        },
    ) { padding ->
        // The content scrolls when the banner + retry control + IME leave too little room.
        Column(
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .consumeWindowInsets(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
        ) {
            // Frame 6 .composer-body: the viewer's own 40 dp avatar (decorative — no semantics beyond its tag)
            // beside the borderless multiline field. While the on-entry self read is pending (isPremium == null)
            // its slot is held, so the field does not jump under the cursor when the avatar lands.
            Row(verticalAlignment = Alignment.Top) {
                val self = state.selfIdentity
                if (self != null) {
                    LetterAvatar(
                        displayName = self.displayName,
                        username = self.username,
                        modifier = Modifier.clearAndSetSemantics { testTag = POST_CREATE_AVATAR_TAG },
                    )
                } else if (state.isPremium == null) {
                    Spacer(Modifier.size(40.dp))
                }
                TextField(
                    value = state.content,
                    onValueChange = viewModel::onContentChange,
                    placeholder = { Text(text = stringResource(Res.string.post_create_content_placeholder)) },
                    enabled = !uiState.loading,
                    minLines = 4,
                    textStyle = MaterialTheme.typography.bodyLarge,
                    colors =
                        TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            disabledContainerColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                            disabledIndicatorColor = Color.Transparent,
                        ),
                    modifier = Modifier.weight(1f).testTag(POST_CONTENT_FIELD_TAG),
                )
            }
            // Frame 6 .chip.loc — the coral location chip (32dp / radius 8 / 12dp pad / 6dp gap per
            // the measurement annex). STATIC label only: no reverse-geocoding is shipped and the PII
            // discipline (D7) forbids rendering the coordinate, so no city/coordinate appears here.
            Surface(
                color = MaterialTheme.colorScheme.locationPinContainer,
                contentColor = MaterialTheme.colorScheme.onLocationPinContainer,
                shape = RoundedCornerShape(8.dp),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.height(32.dp).padding(horizontal = 12.dp),
                ) {
                    Icon(
                        painter = painterResource(Res.drawable.ic_post_location),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.locationPin,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = stringResource(Res.string.post_create_location_chip),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
            // Frame 6 .privacy-note — the UU-PDP fuzzing-transparency note (15dp success-tinted
            // verified_user shield + 12sp onSurfaceVariant text, 8dp gap per the annex).
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    painter = painterResource(Res.drawable.ic_privacy_shield),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.success,
                    modifier = Modifier.size(15.dp),
                )
                Text(
                    text = stringResource(Res.string.post_create_privacy_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            // image-attached-posts (mockup frame 6 image button, now activated): the Premium image-attach
            // affordance + its two-step sub-UI. The affordance renders once the on-entry Premium status is
            // resolved (isPremium != null — a sub-second window; the rest of the composer is usable
            // immediately). The Free/Premium decision lives in the VM's onAttachClick — Premium opens the
            // picker, Free routes to the paywall and never opens the picker. Below the affordance, the picked
            // image's lifecycle: in-progress → thumbnail preview + remove → or a mapped error message.
            ImageAttachSection(
                state = state.imageAttach,
                isPremiumResolved = state.isPremium != null,
                onAttach = viewModel::onAttachClick,
                onRemove = viewModel::onRemoveImage,
            )
            if (bannerText != null) {
                Text(
                    text = bannerText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.fillMaxWidth(),
                )
                // The LocationUnavailable banner offers the OS-settings deep link (the terminal-denial
                // path forward); PositionUnavailable/NetworkError/Error offer a retry that re-submits. The other banners
                // (content_empty / too_long / out_of_bounds / moderated) are resolved by re-editing +
                // re-tapping the CTA, so they carry no extra control.
                when (uiState.banner) {
                    PostCreationBanner.LOCATION_UNAVAILABLE ->
                        OutlinedButton(
                            onClick = { permissionController.openAppSettings() },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(text = stringResource(Res.string.location_open_settings))
                        }
                    PostCreationBanner.POSITION_UNAVAILABLE, PostCreationBanner.NETWORK ->
                        OutlinedButton(
                            onClick = viewModel::onSubmit,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(text = stringResource(Res.string.cta_retry))
                        }
                    else -> Unit
                }
            }
        }
    }
}

/**
 * The image-attach affordance + its two-step sub-UI (mobile-image-attachment). The attach button is always
 * shown; the [state] drives what renders beneath it:
 *  - [ImageAttachUiState.None] — just the attach affordance.
 *  - [ImageAttachUiState.Uploading] — a spinner + the uploading label; the CTA is disabled upstream.
 *  - [ImageAttachUiState.Attached] — a Coil thumbnail preview + a remove affordance.
 *  - [ImageAttachUiState.Failed] — the mapped error message (the attachment is cleared, so a post can never
 *    reference a failed image) + the attach affordance to retry.
 * Every string is `stringResource` (no literals).
 */
@Composable
private fun ImageAttachSection(
    state: ImageAttachUiState,
    isPremiumResolved: Boolean,
    onAttach: () -> Unit,
    onRemove: () -> Unit,
) {
    when (state) {
        is ImageAttachUiState.Attached ->
            Box(modifier = Modifier.fillMaxWidth()) {
                AsyncImage(
                    model = state.deliveryUrl,
                    contentDescription = stringResource(Res.string.post_image_alt),
                    contentScale = ContentScale.Crop,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .aspectRatio(16f / 9f)
                            .clip(MaterialTheme.shapes.medium)
                            .testTag(POST_IMAGE_PREVIEW_TAG),
                )
                IconButton(
                    onClick = onRemove,
                    modifier = Modifier.align(Alignment.TopEnd).testTag(POST_IMAGE_REMOVE_TAG),
                ) {
                    Icon(
                        painter = painterResource(Res.drawable.ic_action_clear),
                        contentDescription = stringResource(Res.string.post_create_image_remove_cd),
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        ImageAttachUiState.Uploading ->
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp))
                Text(
                    text = stringResource(Res.string.post_create_image_uploading),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        is ImageAttachUiState.Failed -> {
            Text(
                text = uploadErrorMessage(state.error),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.fillMaxWidth(),
            )
            if (isPremiumResolved) ImageAttachButton(onAttach = onAttach)
        }
        // The attach affordance appears once the on-entry Premium status resolves (isPremiumResolved) — the
        // tap can then deterministically open the picker (Premium) or route to the paywall (Free).
        ImageAttachUiState.None -> if (isPremiumResolved) ImageAttachButton(onAttach = onAttach)
    }
}

/** The tappable "Tambah gambar" affordance (icon + label). The gate (Premium → picker, Free → paywall)
 *  lives in the VM, so this is a plain trigger. */
@Composable
private fun ImageAttachButton(onAttach: () -> Unit) {
    OutlinedButton(onClick = onAttach, modifier = Modifier.testTag(POST_ATTACH_IMAGE_TAG)) {
        Icon(
            painter = painterResource(Res.drawable.ic_post_image),
            contentDescription = stringResource(Res.string.post_create_attach_image_cd),
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = stringResource(Res.string.post_create_attach_image),
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(start = 8.dp),
        )
    }
}

/** Maps each [ImageUploadError] to its distinct user-facing message (mobile-image-attachment: every
 *  `ImageUploadOutcome` renders a distinct state). Exhaustive — no `else`. */
@Composable
private fun uploadErrorMessage(error: ImageUploadError): String =
    when (error) {
        ImageUploadError.PREMIUM_REQUIRED -> stringResource(Res.string.post_create_image_error_premium_required)
        ImageUploadError.FEATURE_DISABLED -> stringResource(Res.string.post_create_image_error_feature_disabled)
        ImageUploadError.QUOTA_EXCEEDED -> stringResource(Res.string.post_create_image_error_quota_exceeded)
        ImageUploadError.THROTTLED -> stringResource(Res.string.post_create_image_error_throttled)
        ImageUploadError.MODERATION_REJECTED -> stringResource(Res.string.post_create_image_error_moderation_rejected)
        ImageUploadError.TOO_LARGE -> stringResource(Res.string.post_create_image_error_too_large)
        ImageUploadError.UNAVAILABLE -> stringResource(Res.string.post_create_image_error_unavailable)
        ImageUploadError.NETWORK -> stringResource(Res.string.post_create_image_error_network)
    }
