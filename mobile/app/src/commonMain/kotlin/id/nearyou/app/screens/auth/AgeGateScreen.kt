package id.nearyou.app.screens.auth

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import id.nearyou.app.auth.AuthFlow
import id.nearyou.app.auth.SignUpOutcome
import id.nearyou.app.config.PRIVACY_POLICY_URL
import id.nearyou.app.config.TERMS_URL
import id.nearyou.app.screens.routing.PendingSignupIdentity
import id.nearyou.app.ui.components.BackNavigationIcon
import id.nearyou.app.ui.components.NearYouTopBar
import id.nearyou.app.ui.components.ScrollWithFooter
import id.nearyou.app.ui.components.TopBarLogo
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.age_gate_dob_label
import id.nearyou.resources.generated.resources.age_gate_dob_picker_cta
import id.nearyou.resources.generated.resources.age_gate_explainer
import id.nearyou.resources.generated.resources.age_gate_invite_code_label
import id.nearyou.resources.generated.resources.age_gate_terms
import id.nearyou.resources.generated.resources.age_gate_title
import id.nearyou.resources.generated.resources.age_gate_under18_blocked
import id.nearyou.resources.generated.resources.cta_create_account
import id.nearyou.resources.generated.resources.cta_retry
import id.nearyou.resources.generated.resources.date_day_month_year
import id.nearyou.resources.generated.resources.ic_expand_more
import id.nearyou.resources.generated.resources.legal_privacy_policy
import id.nearyou.resources.generated.resources.legal_terms
import id.nearyou.resources.generated.resources.month_names
import id.nearyou.resources.generated.resources.signin_error_network
import id.nearyou.resources.generated.resources.signin_error_rate_limited
import id.nearyou.resources.generated.resources.signin_error_token_invalid
import id.nearyou.resources.generated.resources.signup_error_account_exists
import id.nearyou.resources.generated.resources.signup_loading
import id.nearyou.resources.theme.rowMeta
import id.nearyou.resources.theme.rowSmall
import id.nearyou.resources.theme.stateTitle
import kotlinx.datetime.LocalDate
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringArrayResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

/**
 * Mobile #4 signup-new-user surface ([AgeGateRoute][id.nearyou.app.screens.routing.AgeGateRoute]),
 * reached when sign-in reports no existing account (404 → `SignInScreen` sets [PendingSignupIdentity]
 * and appends `AgeGateRoute`). Below the bar with the back arrow and the logo: the age title, an explainer, the
 * date-of-birth row ([DobPickerDialog]) and the optional invite code; the outcome message, the sentence that accepts
 * the terms and the privacy policy, and the "Buat akun" CTA stand at the bottom (mockup frame 14).
 *
 * **Identity (design Decision 4):** the verified Google `id_token` is read from the in-memory
 * [PendingSignupIdentity] holder via a **non-clearing** [PendingSignupIdentity.peek] (so a network
 * retry can resubmit the same identity) — NOT from an `AgeGateRoute` field (which would serialize it
 * on iOS). It is reused for the `/signup` call, NEVER re-fetched on entry (no second Google sheet)
 * and NEVER rendered into any UI string.
 *
 * **Process-death guard (`mobile-age-gate` § "Restored back stack on AgeGateRoute with absent
 * identity"):** a restored back stack can land on `AgeGateRoute` with the in-memory holder empty
 * (it does not survive process death). On entry with an absent identity the screen emits a one-shot
 * re-route to `SignInRoute` (via [onExitToSignIn]) and does NOT render the signup form.
 *
 * **Holder lifecycle:** [PendingSignupIdentity.clear] is called on every **terminal** exit — Success
 * (→ consent via [onSignedUp]), AccountExists (→ SignIn via [onExitToSignIn]), and the absent-identity
 * re-route (→ SignIn); going back clears it in the `SignInRoute` entry — but NOT on a retryable in-screen error
 * (network/5xx), where the user may resubmit with the same identity.  The DOB picker is NOT constrained to 18+
 * (design D1): an under-18 date MUST be selectable and submittable so the server can populate the
 * anti-DOB-shopping blocklist; client validation is format/sanity only (not in the future), via [isDobSubmittable]
 * against the injected [today].  Every user-facing string is sourced via `stringResource(Res.string.*)` — no
 * literals.
 */
@Composable
fun AgeGateScreen(
    onSignedUp: () -> Unit,
    onExitToSignIn: () -> Unit,
    onBack: () -> Unit,
    today: LocalDate = systemToday(),
) {
    val authFlow = koinInject<AuthFlow>()
    val pendingSignupIdentity = koinInject<PendingSignupIdentity>()

    // Entry-scoped state holder (docs/11 §2.2): the picked DOB / picker visibility / outcome / in-flight
    // flag now live in the ViewModel, so the picked DOB survives a configuration change and the signup
    // call (on viewModelScope) is not cancelled by recomposition. The absent-identity process-death guard
    // is resolved synchronously in the VM's initial state (it reads the Koin-single holder before the first
    // composition), surfaced as `identityAbsent` + a SignIn re-route one-shot — so the form never renders.
    val viewModel = viewModel { AgeGateViewModel(authFlow, pendingSignupIdentity, today) }
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    // Consume the one-shot navigation (never mutate the back stack during composition). Covers BOTH the
    // terminal signup outcomes (Home/SignIn, via the reused handleAgeGateTerminalOutcome seam) and the
    // absent-identity re-route (SignIn) raised in the VM's initial state.
    LaunchedEffect(uiState.navigation) {
        when (uiState.navigation) {
            AgeGateNavTarget.Home -> onSignedUp()
            AgeGateNavTarget.SignIn -> onExitToSignIn()
            null -> Unit
        }
        if (uiState.navigation != null) viewModel.onNavigationHandled()
    }

    // Absent identity (process death / restored back stack): the VM has already cleared the holder and
    // raised the SignIn re-route above — render no signup form (gated on uiState, never a LaunchedEffect).
    if (uiState.identityAbsent) return

    val ctaText =
        when (uiState.ctaLabel) {
            AgeGateCtaLabel.CREATE -> stringResource(Res.string.cta_create_account)
            AgeGateCtaLabel.RETRY -> stringResource(Res.string.cta_retry)
            AgeGateCtaLabel.LOADING -> stringResource(Res.string.signup_loading)
        }

    val bannerText: String? =
        uiState.banner?.let { banner ->
            when (banner) {
                AgeGateBanner.BLOCKED -> stringResource(Res.string.age_gate_under18_blocked)
                AgeGateBanner.ACCOUNT_EXISTS -> stringResource(Res.string.signup_error_account_exists)
                AgeGateBanner.TOKEN_INVALID -> stringResource(Res.string.signin_error_token_invalid)
                AgeGateBanner.NETWORK -> stringResource(Res.string.signin_error_network)
                AgeGateBanner.RATE_LIMITED -> stringResource(Res.string.signin_error_rate_limited)
            }
        }

    // Leaving while the account is being made could leave one behind that never saw consent and onboarding, so back
    // waits for the answer. What going back clears is in the SignInRoute entry, for the arrow and system back alike.
    val signingUp = uiState.ctaLabel == AgeGateCtaLabel.LOADING
    NavigationBackHandler(
        state = rememberNavigationEventState(NavigationEventInfo.None),
        isBackEnabled = signingUp,
        onBackCompleted = {},
    )

    Scaffold(
        topBar = {
            NearYouTopBar(
                centered = true,
                navigationIcon = { BackNavigationIcon(onBack = onBack, enabled = !signingUp) },
                title = { TopBarLogo() },
            )
        },
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        ScrollWithFooter(
            modifier = Modifier.padding(padding),
            footer = {
                if (bannerText != null) {
                    Text(
                        text = bannerText,
                        style = MaterialTheme.typography.rowMeta,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(bottom = 12.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                Text(
                    text = termsText(),
                    style = MaterialTheme.typography.rowSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(bottom = 12.dp),
                )
                Button(
                    onClick = {
                        // Defense-in-depth: reject taps when the CTA is logically disabled (no
                        // submittable DOB / in-flight), even if a synthetic click slips past `enabled`.
                        if (!uiState.ctaEnabled) return@Button
                        viewModel.onCreateAccountClick()
                    },
                    enabled = uiState.ctaEnabled,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) {
                    Text(text = ctaText, fontWeight = FontWeight.Bold)
                }
            },
        ) {
            Text(
                text = stringResource(Res.string.age_gate_title),
                style = MaterialTheme.typography.stateTitle,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(start = 16.dp, top = 16.dp, end = 16.dp).semantics { heading() },
            )
            Text(
                text = stringResource(Res.string.age_gate_explainer),
                style = MaterialTheme.typography.rowMeta,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 12.dp),
            )
            DobRow(dob = uiState.selectedDob, onClick = { viewModel.onShowPicker(true) })
            // Optional referral code (mobile-referral). Empty/blank is allowed and NEVER blocks the CTA —
            // the value is forwarded to signup as the optional `invite_code` (omitted when blank).
            TextField(
                value = uiState.inviteCode,
                onValueChange = viewModel::onInviteCodeChange,
                label = { Text(text = stringResource(Res.string.age_gate_invite_code_label)) },
                singleLine = true,
                colors =
                    TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent,
                        unfocusedIndicatorColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    ),
                modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp),
            )
        }
    }

    if (uiState.showPicker) {
        DobPickerDialog(
            initialMillis = uiState.selectedDobMillis,
            today = today,
            onConfirm = { picked -> viewModel.onDobPicked(picked) },
            onDismiss = { viewModel.onShowPicker(false) },
        )
    }
}

/**
 * The terminal-exit decision for [AgeGateScreen], extracted as a pure seam so the holder-lifecycle
 * contract (design Decision 4 + `mobile-age-gate` § "The pending identity is cleared on every terminal
 * exit but survives a retryable error") is unit-testable without driving the Material 3 DOB picker:
 *
 *  - [SignUpOutcome.Success] → `clear()` the in-memory identity + [onSignedUp] (→ ConsentRoute).
 *  - [SignUpOutcome.AccountExists] (409) → `clear()` + [onExitToSignIn] (→ SignInRoute).
 *  - [SignUpOutcome.Blocked] / [SignUpOutcome.InvalidIdToken] / [SignUpOutcome.RetryableError] /
 *    [SignUpOutcome.RateLimited] / [SignUpOutcome.Cancelled] / `null` → no-op: the user stays on the
 *    screen to read the banner, and the holder is NOT cleared (a retryable / rate-limited error may
 *    be resubmitted with the same identity).
 */
internal fun handleAgeGateTerminalOutcome(
    outcome: SignUpOutcome?,
    pendingSignupIdentity: PendingSignupIdentity,
    onSignedUp: () -> Unit,
    onExitToSignIn: () -> Unit,
) {
    when (outcome) {
        SignUpOutcome.Success -> {
            pendingSignupIdentity.clear()
            onSignedUp()
        }
        SignUpOutcome.AccountExists -> {
            pendingSignupIdentity.clear()
            onExitToSignIn()
        }
        else -> Unit
    }
}

/** The chosen date written out ("17 Agustus 1998"), for display only: the signup call sends it as `YYYY-MM-DD`. */
@Composable
internal fun dobText(date: LocalDate): String =
    stringResource(
        Res.string.date_day_month_year,
        date.day,
        stringArrayResource(Res.array.month_names)[date.month.ordinal],
        date.year,
    )

/** What pressing "Buat akun" agrees to, with the names of the two documents as links to their pages. */
@Composable
private fun termsText(): AnnotatedString {
    val terms = stringResource(Res.string.legal_terms)
    val privacyPolicy = stringResource(Res.string.legal_privacy_policy)
    val sentence = stringResource(Res.string.age_gate_terms, terms, privacyPolicy)
    val linkStyles =
        TextLinkStyles(SpanStyle(color = MaterialTheme.colorScheme.primary, textDecoration = TextDecoration.Underline))
    return buildAnnotatedString {
        append(sentence)
        listOf(terms to TERMS_URL, privacyPolicy to PRIVACY_POLICY_URL).forEach { (name, url) ->
            val start = sentence.indexOf(name)
            addLink(LinkAnnotation.Url(url, linkStyles), start, start + name.length)
        }
    }
}

@Composable
private fun DobRow(
    dob: LocalDate?,
    onClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button, onClick = onClick)
                .heightIn(min = 60.dp)
                .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(Res.string.age_gate_dob_label),
                style = MaterialTheme.typography.rowSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (dob == null) {
                Text(
                    text = stringResource(Res.string.age_gate_dob_picker_cta),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                )
            } else {
                Text(
                    text = dobText(dob),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
        Icon(
            painter = painterResource(Res.drawable.ic_expand_more),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHighest)
}
