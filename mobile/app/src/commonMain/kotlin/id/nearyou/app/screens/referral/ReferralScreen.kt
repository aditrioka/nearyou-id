package id.nearyou.app.screens.referral

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import id.nearyou.app.referral.ReferralRepository
import id.nearyou.app.screens.settings.SettingsPillButton
import id.nearyou.app.screens.settings.SettingsSectionLine
import id.nearyou.app.screens.settings.SettingsTopBar
import id.nearyou.app.share.TextSharer
import id.nearyou.app.ui.components.ListCenteredMessageState
import id.nearyou.app.ui.components.ListLoadingState
import id.nearyou.app.ui.components.ListStateButton
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.cta_retry
import id.nearyou.resources.generated.resources.error_generic
import id.nearyou.resources.generated.resources.ic_cloud_off
import id.nearyou.resources.generated.resources.loading
import id.nearyou.resources.generated.resources.referral_code_copied
import id.nearyou.resources.generated.resources.referral_code_heading
import id.nearyou.resources.generated.resources.referral_copy_action
import id.nearyou.resources.generated.resources.referral_explainer
import id.nearyou.resources.generated.resources.referral_progress
import id.nearyou.resources.generated.resources.referral_progress_heading
import id.nearyou.resources.generated.resources.referral_reward_unlocked
import id.nearyou.resources.generated.resources.referral_share_action
import id.nearyou.resources.generated.resources.referral_share_message
import id.nearyou.resources.generated.resources.referral_title
import id.nearyou.resources.theme.rowMeta
import id.nearyou.resources.theme.rowSmall
import id.nearyou.resources.theme.rowText
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

/** Test tag on the loading and error states. */
const val REFERRAL_STATE_TAG: String = "referralState"

/**
 * The Settings › "Undang teman" referral sub-surface (`mobile-referral`). A pushed root-stack overlay
 * owning its own Scaffold + back bar (the `ConsentSettingsScreen` / `BlockedUsersScreen` Settings
 * sub-surface idiom, built from the `mobile-design-system` substrate; mockup frame 20 "Undang teman"
 * of `dev/mockups/nearyou-screens-mockup.html` mirrors it). Displays the user's shareable invite code with a copy-to-clipboard action
 * ([LocalClipboardManager]) and a share action (the phone's own share menu, [TextSharer]), the "X dari 5"
 * inviter-reward progress, a distinct reward-unlocked state, and explanatory copy. All copy via
 * `:shared:resources`, under `NearYouTheme`.
 *
 * The surface is **open to all tiers** (design D3) — it carries no paywall/upsell. The displayed values
 * are the read endpoint's reported server state; the screen computes no reward and grants nothing.
 */
@Composable
fun ReferralScreen(onBack: () -> Unit) {
    val repository = koinInject<ReferralRepository>()
    val textSharer = koinInject<TextSharer>()
    val viewModel = viewModel { ReferralViewModel(repository) }
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val clipboardManager = LocalClipboardManager.current
    val codeCopiedText = stringResource(Res.string.referral_code_copied)

    Scaffold(
        topBar = { SettingsTopBar(title = stringResource(Res.string.referral_title), onBack = onBack) },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            when (val state = uiState) {
                ReferralUiState.Loading ->
                    ListLoadingState(message = stringResource(Res.string.loading), testTag = REFERRAL_STATE_TAG)
                // The repository does not say whether the network failed, so the general text.
                ReferralUiState.Error ->
                    ListCenteredMessageState(
                        message = stringResource(Res.string.error_generic),
                        testTag = REFERRAL_STATE_TAG,
                        icon = Res.drawable.ic_cloud_off,
                    ) {
                        ListStateButton(text = stringResource(Res.string.cta_retry), onClick = viewModel::retry)
                    }
                is ReferralUiState.Loaded -> {
                    val shareMessage = stringResource(Res.string.referral_share_message, state.inviteCode)
                    ReferralLoadedContent(
                        state = state,
                        onCopy = {
                            clipboardManager.setText(AnnotatedString(state.inviteCode))
                            scope.launch { snackbarHostState.showSnackbar(codeCopiedText) }
                        },
                        onShare = { textSharer.share(shareMessage) },
                    )
                }
            }
        }
    }
}

/** The loaded body: explainer, the code with its copy action, the progress, the claimed reward, and the share action. */
@Composable
private fun ReferralLoadedContent(
    state: ReferralUiState.Loaded,
    onCopy: () -> Unit,
    onShare: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Text(
            text = stringResource(Res.string.referral_explainer),
            style = MaterialTheme.typography.rowMeta,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 8.dp),
        )
        SettingsSectionLine()
        EndAlignedPair(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            // One stop for a screen reader: "Kode undanganmu", then the code.
            Column(modifier = Modifier.semantics(mergeDescendants = true) {}) {
                Text(
                    text = stringResource(Res.string.referral_code_heading),
                    style = MaterialTheme.typography.rowSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = state.inviteCode,
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold, letterSpacing = 1.sp),
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            SettingsPillButton(text = stringResource(Res.string.referral_copy_action), onClick = onCopy)
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHighest)
        EndAlignedPair(
            modifier = Modifier.semantics(mergeDescendants = true) {}.padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            Text(
                text = stringResource(Res.string.referral_progress_heading),
                style = MaterialTheme.typography.rowText.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(Res.string.referral_progress, state.grantedReferrals, state.milestone),
                style = MaterialTheme.typography.rowText.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHighest)
        if (state.inviterRewardClaimed) {
            Surface(
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, top = 12.dp, end = 16.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = MaterialTheme.shapes.medium,
            ) {
                Text(
                    text = stringResource(Res.string.referral_reward_unlocked),
                    style = MaterialTheme.typography.rowMeta,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
        ListStateButton(
            text = stringResource(Res.string.referral_share_action),
            onClick = onShare,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        )
    }
}

/** Two children at the two ends of a row; the second one moves below the first when large text needs the width. */
@Composable
private fun EndAlignedPair(
    modifier: Modifier,
    content: @Composable () -> Unit,
) {
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) { content() }
}
