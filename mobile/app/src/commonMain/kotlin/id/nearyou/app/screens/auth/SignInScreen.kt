package id.nearyou.app.screens.auth

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import id.nearyou.app.appeal.AppealSession
import id.nearyou.app.auth.AuthFlow
import id.nearyou.app.screens.routing.PendingReturnDestination
import id.nearyou.app.screens.routing.PendingSignupIdentity
import id.nearyou.app.ui.components.BackNavigationIcon
import id.nearyou.app.ui.components.NearYouTopBar
import id.nearyou.app.ui.components.TopBarLogo
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.account_separation_disclosure
import id.nearyou.resources.generated.resources.appeal_title
import id.nearyou.resources.generated.resources.cta_retry
import id.nearyou.resources.generated.resources.cta_signin_google
import id.nearyou.resources.generated.resources.faq_title
import id.nearyou.resources.generated.resources.onboarding_nearby_title
import id.nearyou.resources.generated.resources.signin_error_banned
import id.nearyou.resources.generated.resources.signin_error_network
import id.nearyou.resources.generated.resources.signin_error_rate_limited
import id.nearyou.resources.generated.resources.signin_error_suspended
import id.nearyou.resources.generated.resources.signin_error_token_invalid
import id.nearyou.resources.generated.resources.signin_loading
import id.nearyou.resources.generated.resources.signin_session_expired
import id.nearyou.resources.theme.rowMeta
import id.nearyou.resources.theme.rowSmall
import id.nearyou.resources.theme.signInHeadline
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

/** Test tag for the banned-state "Ajukan banding" entry (content-moderation-appeal). */
const val SIGNIN_APPEAL_TAG: String = "signinAppeal"

/**
 * Unauthenticated entry surface ([SignInRoute][id.nearyou.app.screens.routing.SignInRoute], mockup frame 13): the bar
 * with the brand logo, a headline that says what the app is for, and at the bottom the "Masuk dengan Google" CTA, the
 * account-separation disclosure and the FAQ link. `signin_screen_title` stays in the catalog, unused. State lives in the
 * entry-scoped [SignInViewModel] (docs/11 §2.2): the CTA drives `viewModel.onSignInClick()`, and the
 * `SignInOutcome` it resolves flows through the pure [signInUiState] projection (inside the VM) to the
 * CTA label / enabled state / error banner per Decision 7 — surviving configuration change.
 *
 * Routing is hoisted into [onSignedIn] (Success → `backStack.replaceAll(HomeRoute)`) and
 * [onNoAccount] (404 no-account → `backStack.add(AgeGateRoute)`), wired by
 * [appEntryProvider][id.nearyou.app.screens.routing.appEntryProvider], and driven by the VM's one-shot
 * `navigation` field. On the 404 path the VM sets [PendingSignupIdentity] with the verified Google
 * `id_token` BEFORE raising the age-gate one-shot, so the signup flow reuses the identity without a
 * second Google ceremony — the token is held in-memory only, never carried on `AgeGateRoute` (Decision 4).
 *
 * Every user-facing string is sourced via `stringResource(Res.string.*)` — no literals.
 */
@Composable
fun SignInScreen(
    onSignedIn: () -> Unit,
    onNoAccount: () -> Unit,
    // content-moderation-appeal: opens the appeal surface from the banned/suspended state. Defaulted so
    // existing call sites / tests are unaffected; appEntryProvider wires it to `add(AppealRoute)`.
    onOpenAppeal: () -> Unit = {},
    // mobile-faq: the link under the disclosure, for someone who can no longer sign in.
    onOpenFaq: () -> Unit = {},
    // mobile-guest-browse: non-null when an entry (the guest home) is below this screen.
    onBack: (() -> Unit)? = null,
) {
    val authFlow = koinInject<AuthFlow>()
    val pendingSignupIdentity = koinInject<PendingSignupIdentity>()
    val pendingReturnDestination = koinInject<PendingReturnDestination>()
    val appealSession = koinInject<AppealSession>()

    // Entry-scoped state holder (docs/11 §2.2): the sign-in outcome / in-flight flag / the
    // mobile-session-expiry-and-proactive-refresh (D5) involuntary notice now live in the ViewModel, so
    // they survive a configuration change and the Google ceremony (on viewModelScope) is not cancelled by
    // recomposition. The notice is captured ONCE in the VM's initial state (non-clearing read of
    // PendingReturnDestination, cleared on sign-in success by appEntryProvider).
    val viewModel = viewModel { SignInViewModel(authFlow, pendingSignupIdentity, pendingReturnDestination, appealSession) }
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    val ctaText =
        when (uiState.ctaLabel) {
            SignInCtaLabel.GOOGLE -> stringResource(Res.string.cta_signin_google)
            SignInCtaLabel.RETRY -> stringResource(Res.string.cta_retry)
            SignInCtaLabel.LOADING -> stringResource(Res.string.signin_loading)
        }

    val bannerText: String? =
        uiState.errorBanner?.let { banner ->
            when (banner) {
                SignInErrorBanner.BANNED -> stringResource(Res.string.signin_error_banned)
                SignInErrorBanner.SUSPENDED -> stringResource(Res.string.signin_error_suspended)
                SignInErrorBanner.NETWORK -> stringResource(Res.string.signin_error_network)
                SignInErrorBanner.TOKEN_INVALID -> stringResource(Res.string.signin_error_token_invalid)
                SignInErrorBanner.RATE_LIMITED -> stringResource(Res.string.signin_error_rate_limited)
            }
        }

    // Navigate from an effect (never mutate the back stack during composition). The VM owns the decision:
    //  - Home  → replaceAll(HomeRoute) (authenticated terminus, via onSignedIn).
    //  - AgeGate → the VM has already stashed the verified id_token in PendingSignupIdentity and cleared
    //    the consumed outcome; we append AgeGateRoute (via onNoAccount) so the Mobile #4 signup flow reuses
    //    the identity without a second Google ceremony (no banner shown). The token is NEVER on AgeGateRoute.
    LaunchedEffect(uiState.navigation) {
        when (uiState.navigation) {
            SignInNavTarget.Home -> onSignedIn()
            SignInNavTarget.AgeGate -> onNoAccount()
            null -> Unit
        }
        if (uiState.navigation != null) viewModel.onNavigationHandled()
    }

    Scaffold(
        topBar = {
            NearYouTopBar(
                navigationIcon = { if (onBack != null) BackNavigationIcon(onBack = onBack) },
                centered = true,
                title = { TopBarLogo() },
            )
        },
    ) { padding ->
        BoxWithConstraints(modifier = Modifier.fillMaxSize().padding(padding)) {
            // At least as high as the screen: the headline stands in the middle of the space above the buttons, which
            // stand at the bottom. Higher content scrolls. (Weights would give the headline no height in that case.)
            Column(
                modifier =
                    Modifier
                        .verticalScroll(rememberScrollState())
                        .fillMaxWidth()
                        .heightIn(min = maxHeight)
                        .padding(horizontal = 28.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Spacer(Modifier)
                Text(
                    text = stringResource(Res.string.onboarding_nearby_title),
                    style = MaterialTheme.typography.signInHeadline,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(vertical = 16.dp).semantics { heading() },
                )
                Column(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    // Involuntary-logout notice (mobile-session-expiry-and-proactive-refresh, D5). Informational tone
                    // (onSurfaceVariant, NOT the error color) and a DISTINCT string from signin_error_network — it is
                    // not a connectivity failure. Shown only on an involuntary re-route; never on a fresh launch.
                    if (uiState.sessionExpired) {
                        Text(
                            text = stringResource(Res.string.signin_session_expired),
                            style = MaterialTheme.typography.rowMeta,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(bottom = 12.dp),
                        )
                    }
                    if (bannerText != null) {
                        Text(
                            text = bannerText,
                            style = MaterialTheme.typography.rowMeta,
                            color = MaterialTheme.colorScheme.error,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(bottom = 12.dp).semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                    // content-moderation-appeal: every banned user (suspension OR permanent ban — #503) gets an "Ajukan
                    // banding" entry that opens the appeal surface (which reads the limited appeal token AuthRepository
                    // stashed from the 403 body).
                    if (uiState.showAppealEntry) {
                        TextButton(
                            onClick = { if (viewModel.onAppealOpened()) onOpenAppeal() },
                            modifier = Modifier.padding(bottom = 4.dp).testTag(SIGNIN_APPEAL_TAG),
                        ) {
                            Text(text = stringResource(Res.string.appeal_title), fontWeight = FontWeight.Bold)
                        }
                    }
                    Button(
                        onClick = {
                            // Defense-in-depth: reject taps when the CTA is logically disabled (in flight),
                            // even if a synthetic click slips past `enabled`. A banned state keeps it enabled:
                            // the tap re-checks the account (#648).
                            if (!uiState.ctaEnabled) return@Button
                            viewModel.onSignInClick()
                        },
                        enabled = uiState.ctaEnabled,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) {
                        Text(text = ctaText, fontWeight = FontWeight.Bold)
                    }
                    Text(
                        text = stringResource(Res.string.account_separation_disclosure),
                        style = MaterialTheme.typography.rowSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 16.dp, bottom = 4.dp),
                    )
                    // Disabled while a sign-in is in flight: its result navigates from this screen, which must be on top.
                    TextButton(onClick = onOpenFaq, enabled = uiState.ctaEnabled, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(text = stringResource(Res.string.faq_title), fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
