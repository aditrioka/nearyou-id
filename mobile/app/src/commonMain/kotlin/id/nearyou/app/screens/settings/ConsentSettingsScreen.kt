package id.nearyou.app.screens.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import id.nearyou.app.consent.ConsentFlow
import id.nearyou.app.consent.ConsentOutcome
import id.nearyou.app.consent.ConsentReconciler
import id.nearyou.app.data.consent.ConsentSnapshotStore
import id.nearyou.app.screens.consent.ConsentChoices
import id.nearyou.app.ui.components.PillButton
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.consent_error_retryable
import id.nearyou.resources.generated.resources.consent_title
import id.nearyou.resources.generated.resources.settings_consent_saved
import id.nearyou.resources.generated.resources.settings_save
import id.nearyou.resources.theme.rowMeta
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

/**
 * The Settings › Privasi › "Privasi & data" sub-surface (`mobile-settings` § "Consent settings"). A
 * pushed root-stack overlay owning its own Scaffold + back bar, with "Simpan" in the bar. Renders the three
 * analytics-consent toggles ([ConsentChoices], shared with the sign-up page) seeded by a `ConsentSettingsRoute`-scoped
 * [ConsentSettingsViewModel] (the device-local snapshot or the V2 defaults, then the server's stored
 * consent while the user has not acted) and submits via the
 * reused [ConsentFlow] (`PATCH /api/v1/user/consent`). A `200` shows a snackbar; a terminal `401` routes to sign-in via
 * [onTokenInvalid]; a `5xx`/IO/`400` shows a retryable in-screen banner. No token/sub/body is logged
 * (PII discipline, reusing the `mobile-analytics-consent` posture). All copy via `:shared:resources`.
 */
@Composable
fun ConsentSettingsScreen(
    onBack: () -> Unit,
    onTokenInvalid: () -> Unit,
) {
    val flow = koinInject<ConsentFlow>()
    val snapshotStore = koinInject<ConsentSnapshotStore>()
    val reconciler = koinInject<ConsentReconciler>()
    val viewModel = viewModel { ConsentSettingsViewModel(flow, snapshotStore, reconciler) }

    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val outcome = state.outcome
    val inFlight = state.inFlight

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val savedText = stringResource(Res.string.settings_consent_saved)

    LaunchedEffect(outcome) {
        // Terminal 401 → route to sign-in (the just-verified token failed; rare).
        if (outcome == ConsentOutcome.TokenInvalid) onTokenInvalid()
        if (outcome == ConsentOutcome.Success) {
            // Cleared before the snackbar, not after it: a rotation in its four seconds must not show it again. In
            // `scope`, because clearing restarts this effect.
            viewModel.onSuccessShown()
            scope.launch { snackbarHostState.showSnackbar(savedText) }
        }
    }

    Scaffold(
        topBar = {
            SettingsTopBar(title = stringResource(Res.string.consent_title), onBack = onBack) {
                PillButton(
                    text = stringResource(Res.string.settings_save),
                    onClick = {
                        if (!inFlight) {
                            // The last save's message must not stand beside this one's error.
                            snackbarHostState.currentSnackbarData?.dismiss()
                            viewModel.save()
                        }
                    },
                    enabled = !inFlight,
                    filled = true,
                    modifier = Modifier.padding(end = 8.dp),
                )
            }
        },
        snackbarHost = {
            SnackbarHost(snackbarHostState) { data ->
                // The live region stands on the text itself: VoiceOver does not announce the one that Material puts on the
                // box around it.
                Snackbar(modifier = Modifier.padding(12.dp)) {
                    Text(data.visuals.message, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                }
            }
        },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            // Outside the scrolling part, so it is visible wherever the page is scrolled. Gone while saving, so a second
            // failure is announced again.
            if (outcome == ConsentOutcome.RetryableError && !inFlight) {
                Text(
                    text = stringResource(Res.string.consent_error_retryable),
                    style = MaterialTheme.typography.rowMeta,
                    color = MaterialTheme.colorScheme.error,
                    modifier =
                        Modifier
                            .padding(start = 16.dp, top = 12.dp, end = 16.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            Column(modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
                ConsentChoices(
                    analytics = state.analytics,
                    crash = state.crash,
                    ads = state.ads,
                    onAnalyticsChange = viewModel::setAnalytics,
                    onCrashChange = viewModel::setCrash,
                    onAdsChange = viewModel::setAds,
                    enabled = !inFlight,
                )
            }
        }
    }
}
