package id.nearyou.app.screens.post

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import id.nearyou.app.post.PostEditFlow
import id.nearyou.app.screens.routing.EditPostRoute
import id.nearyou.app.ui.billing.rememberPremiumActivating
import id.nearyou.app.ui.components.CloseNavigationIcon
import id.nearyou.app.ui.components.NearYouTopBar
import id.nearyou.app.ui.components.PillButton
import id.nearyou.app.ui.components.PremiumActivatingDialog
import id.nearyou.app.ui.components.TopBarTitle
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.cta_activate_premium
import id.nearyou.resources.generated.resources.cta_cancel
import id.nearyou.resources.generated.resources.cta_save_edit
import id.nearyou.resources.generated.resources.post_edit_content_placeholder
import id.nearyou.resources.generated.resources.post_edit_discard_body
import id.nearyou.resources.generated.resources.post_edit_discard_title
import id.nearyou.resources.generated.resources.post_edit_error_conflict
import id.nearyou.resources.generated.resources.post_edit_error_moderated
import id.nearyou.resources.generated.resources.post_edit_error_no_changes
import id.nearyou.resources.generated.resources.post_edit_error_not_found
import id.nearyou.resources.generated.resources.post_edit_error_rate_limited
import id.nearyou.resources.generated.resources.post_edit_error_window
import id.nearyou.resources.generated.resources.post_edit_premium_body
import id.nearyou.resources.generated.resources.post_edit_premium_title
import id.nearyou.resources.generated.resources.post_edit_title
import id.nearyou.resources.generated.resources.signin_error_network
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

/** Test tag on the edit content field. */
const val EDIT_POST_FIELD_TAG: String = "editPostField"

/** Test tag on the "Simpan" save action. */
const val EDIT_POST_SAVE_TAG: String = "editPostSave"

/** Test tag on the back/close affordance. */
const val EDIT_POST_BACK_TAG: String = "editPostBack"

/** Test tag on the question before a changed text is lost. */
const val EDIT_POST_DISCARD_DIALOG_TAG: String = "editPostDiscardDialog"

/** Test tag on the inline error banner. */
const val EDIT_POST_ERROR_TAG: String = "editPostError"

/** Test tag on the "Aktifkan Premium" upsell CTA (the reactive 403 gate). */
const val EDIT_POST_PREMIUM_CTA_TAG: String = "editPostPremiumCta"

/**
 * The edit-post surface ([EditPostRoute], the `mobile-post-editing` editor) — opened from the post-detail
 * Edit affordance, pushed onto the ROOT back stack (overlaying the tab bar, like `PostDetailRoute`). A
 * prefilled content-only editor (NO location control) that looks like the composer: the text without a box, a live
 * `N/280` Unicode-code-point counter in the bar above the keyboard, and "Simpan" in the top bar; on a `200` it invokes [onPostEdited] with the updated content (the caller pops to detail
 * + refreshes). Reactive premium gate (design D2): a `403 premium_required` raises the "Aktifkan Premium"
 * upsell — no client premium flag is read; its CTA dismisses AND invokes the hoisted [onActivatePremium]
 * (the host pushes `PaywallRoute(EDIT_GATE)`, cap-upsell-parity). Every other failure ([EditPostError]) shows an inline banner with
 * the editor text preserved.
 *
 * Leaving with a changed text (✕, system back, the back gesture) asks first ([leaveAskingFirst]). A text that differs
 * only by the spaces around it is not a change: the server trims it. A save on its way does not ask, because the server
 * may already have the text.
 *
 * All copy via `stringResource` (zero literals); no PII rendered or logged.
 */
@Composable
fun EditPostScreen(
    route: EditPostRoute,
    onBack: () -> Unit,
    onPostEdited: (newContent: String) -> Unit,
    onActivatePremium: () -> Unit = {},
    // Whether the editor is the last entry of the root back stack: system back belongs to the paywall over it first.
    isTopEntry: Boolean = true,
) {
    val flow = koinInject<PostEditFlow>()
    val viewModel = viewModel { EditPostViewModel(flow, route.postId, route.initialContent) }
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    // Success → return to detail carrying the new content (one-shot; the screen pops, so no explicit clear).
    LaunchedEffect(uiState.editedContent) {
        uiState.editedContent?.let(onPostEdited)
    }

    if (uiState.showPremiumUpsell) {
        EditPremiumUpsellDialog(
            onDismiss = viewModel::onPremiumUpsellDismissed,
            onActivatePremium = {
                viewModel.onPremiumUpsellDismissed()
                onActivatePremium()
            },
        )
    }

    val leave =
        leaveAskingFirst(
            asksFirst =
                uiState.content.trim() != route.initialContent.trim() && !uiState.isSubmitting && uiState.editedContent == null,
            isTopEntry = isTopEntry,
            title = stringResource(Res.string.post_edit_discard_title),
            body = stringResource(Res.string.post_edit_discard_body),
            dialogTag = EDIT_POST_DISCARD_DIALOG_TAG,
            onLeave = onBack,
        )

    val title = stringResource(Res.string.post_edit_title)
    val focusRequester = rememberWritingFocus(title)

    Scaffold(
        modifier = Modifier.semantics { paneTitle = title },
        topBar = {
            NearYouTopBar(
                navigationIcon = { CloseNavigationIcon(onClick = leave, modifier = Modifier.testTag(EDIT_POST_BACK_TAG)) },
                actions = {
                    PillButton(
                        text = stringResource(Res.string.cta_save_edit),
                        onClick = viewModel::submit,
                        modifier = Modifier.padding(end = 8.dp).testTag(EDIT_POST_SAVE_TAG),
                        enabled = uiState.submitEnabled,
                        filled = true,
                    )
                },
            ) {
                TopBarTitle(title)
            }
        },
        bottomBar = {
            KeyboardBar {
                CharCounter(
                    count = uiState.charCount,
                    overLimit = uiState.overLimit,
                    modifier = Modifier.align(Alignment.End).padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        },
    ) { padding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .consumeWindowInsets(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            PlainTextField(
                value = uiState.content,
                onValueChange = viewModel::onContentChange,
                placeholder = stringResource(Res.string.post_edit_content_placeholder),
                enabled = !uiState.isSubmitting,
                minLines = 4,
                modifier = Modifier.fillMaxWidth().focusRequester(focusRequester).testTag(EDIT_POST_FIELD_TAG),
            )
            uiState.error?.let { WritingError(message = editErrorMessage(it), modifier = Modifier.testTag(EDIT_POST_ERROR_TAG)) }
        }
    }
}

/** The reactive `403 premium_required` upsell — an "Aktifkan Premium" CTA (reuses the shared
 *  `cta_activate_premium` string) that routes to the paywall via the host; the cancel button only dismisses.
 *  After a confirmed purchase the 403 can only be the server tier lagging the webhook, so it shows the shared
 *  activating notice instead, with no paywall CTA (#517). The signal picks the rendering only; the edit
 *  attempt itself never reads a premium flag. */
@Composable
private fun EditPremiumUpsellDialog(
    onDismiss: () -> Unit,
    onActivatePremium: () -> Unit,
) {
    if (rememberPremiumActivating()) {
        PremiumActivatingDialog(onDismiss = onDismiss)
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(Res.string.post_edit_premium_title)) },
        text = { Text(text = stringResource(Res.string.post_edit_premium_body)) },
        confirmButton = {
            TextButton(onClick = onActivatePremium, modifier = Modifier.testTag(EDIT_POST_PREMIUM_CTA_TAG)) {
                Text(text = stringResource(Res.string.cta_activate_premium))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(Res.string.cta_cancel))
            }
        },
    )
}

/** Maps each [EditPostError] to its inline Bahasa Indonesia message (network reuses the shared copy). */
@Composable
private fun editErrorMessage(error: EditPostError): String =
    when (error) {
        EditPostError.WINDOW_EXPIRED -> stringResource(Res.string.post_edit_error_window)
        EditPostError.NO_CHANGES -> stringResource(Res.string.post_edit_error_no_changes)
        EditPostError.CONTENT_MODERATED -> stringResource(Res.string.post_edit_error_moderated)
        EditPostError.CONFLICT -> stringResource(Res.string.post_edit_error_conflict)
        EditPostError.RATE_LIMITED -> stringResource(Res.string.post_edit_error_rate_limited)
        EditPostError.NOT_FOUND -> stringResource(Res.string.post_edit_error_not_found)
        EditPostError.NETWORK -> stringResource(Res.string.signin_error_network)
    }
