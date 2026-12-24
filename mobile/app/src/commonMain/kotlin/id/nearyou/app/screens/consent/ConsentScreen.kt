package id.nearyou.app.screens.consent

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import id.nearyou.app.consent.ConsentFlow
import id.nearyou.app.consent.ConsentOutcome
import id.nearyou.app.data.consent.ConsentSnapshotStore
import id.nearyou.app.diagnostics.CrashReportingController
import id.nearyou.app.screens.settings.SettingsRow
import id.nearyou.app.screens.settings.SettingsRowTrailing
import id.nearyou.app.ui.components.NearYouTopBar
import id.nearyou.app.ui.components.TopBarLogo
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.consent_ads_desc
import id.nearyou.resources.generated.resources.consent_ads_label
import id.nearyou.resources.generated.resources.consent_analytics_desc
import id.nearyou.resources.generated.resources.consent_analytics_label
import id.nearyou.resources.generated.resources.consent_crash_desc
import id.nearyou.resources.generated.resources.consent_crash_label
import id.nearyou.resources.generated.resources.consent_cta_continue
import id.nearyou.resources.generated.resources.consent_error_retryable
import id.nearyou.resources.generated.resources.consent_explainer
import id.nearyou.resources.generated.resources.consent_skip
import id.nearyou.resources.generated.resources.consent_title
import id.nearyou.resources.generated.resources.cta_retry
import id.nearyou.resources.generated.resources.loading
import id.nearyou.resources.generated.resources.signin_error_token_invalid
import id.nearyou.resources.theme.rowMeta
import id.nearyou.resources.theme.stateTitle
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.getKoin
import org.koin.compose.koinInject

/**
 * The UU-PDP Analytics & Tracking Consent onboarding surface (the `mobile-analytics-consent`
 * capability), reached after age-gate signup success ([ConsentRoute][id.nearyou.app.screens.routing.ConsentRoute],
 * which REPLACES `AgeGateRoute` so back-press cannot re-enter the age gate). Below the bar with the logo:
 * the title, [ConsentChoices], and a "Simpan & lanjutkan" CTA at the bottom (mockup frame 15).
 *
 * **Defaults (design D3):** the toggles start at the V2 column default the just-created account
 * already holds — analytics OFF, crash ON, ads OFF — hardcoded via the [initialAnalytics] /
 * [initialCrash] / [initialAdsPersonalization] params (injectable for testability). The ViewModel then
 * shows the server's stored consent until the user acts (`consent-read-reconcile`; display only, never
 * written to the snapshot — a no-op at signup, the account's real choices at a RootRouter re-gate).
 *
 * **Non-trapping failure (design D4):** on a [ConsentOutcome.RetryableError] the screen shows a
 * retryable banner + the `consent_skip` proceed affordance; on the happy path (before any
 * failed submit) the skip is NOT shown, so consent does not read as optional.
 *
 * **PII discipline:** every string flows through `stringResource(Res.string.*)`; the screen never
 * logs or renders any token / identity payload.
 */
@Composable
fun ConsentScreen(
    onDone: () -> Unit,
    initialAnalytics: Boolean = false,
    initialCrash: Boolean = true,
    initialAdsPersonalization: Boolean = false,
) {
    val consentFlow = koinInject<ConsentFlow>()
    val snapshotStore = koinInject<ConsentSnapshotStore>()
    // Fail-safe (getOrNull) so a screen test that does not bind the controller still composes.
    val koin = getKoin()
    val crashController = remember(koin) { koin.getOrNull<CrashReportingController>() }

    // Entry-scoped state holder (docs/11 §2.2): the three toggles + outcome + in-flight flag now live in
    // the ViewModel, so the toggle selections survive a configuration change and the PATCH (on
    // viewModelScope) is not cancelled by recomposition. The submit-200 snapshot write happens in the VM
    // BEFORE the `done` one-shot (reusing the handleConsentTerminalOutcome decision).
    val viewModel =
        viewModel {
            ConsentViewModel(
                consentFlow,
                snapshotStore,
                initialAnalytics,
                initialCrash,
                initialAdsPersonalization,
                onCrashConsentChanged = { crashController?.applyConsent(it) },
            )
        }
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    val ctaText =
        when (uiState.ctaLabel) {
            ConsentCtaLabel.CONTINUE -> stringResource(Res.string.consent_cta_continue)
            ConsentCtaLabel.RETRY -> stringResource(Res.string.cta_retry)
            ConsentCtaLabel.LOADING -> stringResource(Res.string.loading)
        }

    val bannerText: String? =
        uiState.banner?.let { banner ->
            when (banner) {
                ConsentBanner.RETRYABLE -> stringResource(Res.string.consent_error_retryable)
                ConsentBanner.TOKEN_INVALID -> stringResource(Res.string.signin_error_token_invalid)
            }
        }

    // Navigate from an effect (never mutate the back stack during composition). The VM raises `done` on a
    // submit-200 (via the reused handleConsentTerminalOutcome seam); we leave (onDone) and consume the one-shot.
    LaunchedEffect(uiState.done) {
        if (uiState.done) {
            onDone()
            viewModel.onDoneHandled()
        }
    }

    Scaffold(topBar = { NearYouTopBar(centered = true, title = { TopBarLogo() }) }) { padding ->
        BoxWithConstraints(modifier = Modifier.fillMaxSize().padding(padding)) {
            // At least as high as the screen, so the button stands at its bottom; higher content scrolls.
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()).fillMaxWidth().heightIn(min = maxHeight),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Column {
                    Text(
                        text = stringResource(Res.string.consent_title),
                        style = MaterialTheme.typography.stateTitle,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(start = 16.dp, top = 16.dp, end = 16.dp).semantics { heading() },
                    )
                    // The choices are disabled while a submit is in flight: here `ctaEnabled` is exactly `!inFlight`.
                    ConsentChoices(
                        analytics = uiState.analytics,
                        crash = uiState.crash,
                        ads = uiState.ads,
                        onAnalyticsChange = viewModel::onAnalyticsChange,
                        onCrashChange = viewModel::onCrashChange,
                        onAdsChange = viewModel::onAdsChange,
                        enabled = uiState.ctaEnabled,
                    )
                }
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (bannerText != null) {
                        Text(
                            text = bannerText,
                            style = MaterialTheme.typography.rowMeta,
                            color = MaterialTheme.colorScheme.error,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(bottom = 12.dp).semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                    Button(
                        onClick = {
                            // Defense-in-depth: reject taps when the CTA is logically disabled (in-flight),
                            // even if a synthetic click slips past `enabled`.
                            if (!uiState.ctaEnabled) return@Button
                            viewModel.onContinueClick()
                        },
                        enabled = uiState.ctaEnabled,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) {
                        Text(text = ctaText, fontWeight = FontWeight.Bold)
                    }
                    // Non-trapping proceed affordance — shown ONLY after a failed submit (design D4).
                    if (uiState.showSkip) {
                        TextButton(onClick = onDone, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            Text(text = stringResource(Res.string.consent_skip), fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}

/** The explainer and the three choices, drawn like the switch rows of Pengaturan: here and in Pengaturan › Privasi & data. */
@Composable
internal fun ConsentChoices(
    analytics: Boolean,
    crash: Boolean,
    ads: Boolean,
    onAnalyticsChange: (Boolean) -> Unit,
    onCrashChange: (Boolean) -> Unit,
    onAdsChange: (Boolean) -> Unit,
    enabled: Boolean,
) {
    Text(
        text = stringResource(Res.string.consent_explainer),
        style = MaterialTheme.typography.rowMeta,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 8.dp),
    )
    SettingsRow(
        icon = null,
        title = stringResource(Res.string.consent_analytics_label),
        subtitle = stringResource(Res.string.consent_analytics_desc),
        trailing = SettingsRowTrailing.SwitchControl,
        switchChecked = analytics,
        onSwitchChange = onAnalyticsChange,
        enabled = enabled,
    )
    SettingsRow(
        icon = null,
        title = stringResource(Res.string.consent_crash_label),
        subtitle = stringResource(Res.string.consent_crash_desc),
        trailing = SettingsRowTrailing.SwitchControl,
        switchChecked = crash,
        onSwitchChange = onCrashChange,
        enabled = enabled,
    )
    SettingsRow(
        icon = null,
        title = stringResource(Res.string.consent_ads_label),
        subtitle = stringResource(Res.string.consent_ads_desc),
        trailing = SettingsRowTrailing.SwitchControl,
        switchChecked = ads,
        onSwitchChange = onAdsChange,
        enabled = enabled,
    )
}

/**
 * The terminal-exit decision for [ConsentScreen], extracted as a pure seam so the route-on-success
 * contract is unit-testable without driving the Compose tree:
 *
 *  - [ConsentOutcome.Success] → [onDone] (→ OnboardingRoute while it is pending, else HomeRoute).
 *  - [ConsentOutcome.RetryableError] / [ConsentOutcome.TokenInvalid] / [ConsentOutcome.Cancelled] /
 *    `null` → no-op: the user stays on the screen (retry / read the banner; the post-failure skip is
 *    a separate explicit user action, not an automatic navigation).
 */
internal fun handleConsentTerminalOutcome(
    outcome: ConsentOutcome?,
    onDone: () -> Unit,
) {
    when (outcome) {
        ConsentOutcome.Success -> onDone()
        else -> Unit
    }
}
