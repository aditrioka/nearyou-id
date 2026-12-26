package id.nearyou.app.screens.profileedit

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import id.nearyou.app.auth.SelfUserIdProvider
import id.nearyou.app.data.profile.ProfileEditFlow
import id.nearyou.app.profile.ProfileFlow
import id.nearyou.app.screens.post.leaveAskingFirst
import id.nearyou.app.screens.profile.PROFILE_AVATAR_SIZE
import id.nearyou.app.ui.components.CloseNavigationIcon
import id.nearyou.app.ui.components.LetterAvatar
import id.nearyou.app.ui.components.ListErrorState
import id.nearyou.app.ui.components.NearYouTopBar
import id.nearyou.app.ui.components.PillButton
import id.nearyou.app.ui.components.TopBarTitle
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.cta_save_edit
import id.nearyou.resources.generated.resources.ic_privacy_shield
import id.nearyou.resources.generated.resources.post_edit_discard_body
import id.nearyou.resources.generated.resources.post_edit_discard_title
import id.nearyou.resources.generated.resources.profile_edit_bio_counter
import id.nearyou.resources.generated.resources.profile_edit_bio_label
import id.nearyou.resources.generated.resources.profile_edit_bio_supporting
import id.nearyou.resources.generated.resources.profile_edit_display_name_counter
import id.nearyou.resources.generated.resources.profile_edit_display_name_label
import id.nearyou.resources.generated.resources.profile_edit_error_invalid
import id.nearyou.resources.generated.resources.profile_edit_error_moderated
import id.nearyou.resources.generated.resources.profile_edit_error_name_reserved
import id.nearyou.resources.generated.resources.profile_edit_error_rate_limited
import id.nearyou.resources.generated.resources.profile_edit_privacy_note
import id.nearyou.resources.generated.resources.profile_edit_title
import id.nearyou.resources.generated.resources.signin_error_network
import id.nearyou.resources.theme.rowSmall
import id.nearyou.resources.theme.success
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

const val EDIT_PROFILE_CLOSE_TAG: String = "editProfileClose"
const val EDIT_PROFILE_SAVE_TAG: String = "editProfileSave"
const val EDIT_PROFILE_NAME_FIELD_TAG: String = "editProfileNameField"
const val EDIT_PROFILE_BIO_FIELD_TAG: String = "editProfileBioField"
const val EDIT_PROFILE_ERROR_TAG: String = "editProfileError"
const val EDIT_PROFILE_LOAD_ERROR_TAG: String = "editProfileLoadError"
const val EDIT_PROFILE_LOADING_TAG: String = "editProfileLoading"
const val EDIT_PROFILE_DISCARD_DIALOG_TAG: String = "editProfileDiscardDialog"

/**
 * The Edit Profil screen (`profile-edit`, mockup frame 8) — a full-screen dialog pushed on the root back
 * stack from the self profile's "Edit Profil" button or the Settings AKUN row. Edits the display name and
 * bio only: the username lives in Settings → Ganti username, and there is no camera badge (avatar upload is out of
 * scope), so the avatar is the plain letter avatar of the typed name.
 *
 * Navigation-free: ✕ invokes [onBack] without a request; a committed save invokes [onSaved] (the host pops,
 * and the self profile's `ON_RESUME` re-read shows the new values). Leaving with a change (✕, system back, the back
 * gesture) asks first, like the post editor ([leaveAskingFirst]). Owns its own `Scaffold` (a root-stack
 * overlay, like `EditPostScreen`). All copy via `stringResource`; renders under `NearYouTheme` light/dark.
 */
@Composable
fun EditProfileScreen(
    onBack: () -> Unit,
    onSaved: () -> Unit,
    // Whether the editor is the last entry of the root back stack: system back belongs to a screen over it first.
    isTopEntry: Boolean = true,
) {
    val flow = koinInject<ProfileEditFlow>()
    val profileFlow = koinInject<ProfileFlow>()
    val selfUserIdProvider = koinInject<SelfUserIdProvider>()
    val viewModel = viewModel { EditProfileViewModel(flow, profileFlow, selfUserIdProvider) }
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    // Success one-shot: the host pops the route, which clears the VM (no flag reset needed).
    LaunchedEffect(uiState.saved) {
        if (uiState.saved) onSaved()
    }

    val leave =
        leaveAskingFirst(
            asksFirst = uiState.hasUnsavedChange,
            isTopEntry = isTopEntry,
            title = stringResource(Res.string.post_edit_discard_title),
            body = stringResource(Res.string.post_edit_discard_body),
            dialogTag = EDIT_PROFILE_DISCARD_DIALOG_TAG,
            onLeave = onBack,
        )

    Scaffold(
        topBar = {
            Column {
                NearYouTopBar(
                    navigationIcon = { CloseNavigationIcon(onClick = leave, modifier = Modifier.testTag(EDIT_PROFILE_CLOSE_TAG)) },
                    actions = {
                        if (uiState.phase == EditProfilePhase.Editing) {
                            PillButton(
                                text = stringResource(Res.string.cta_save_edit),
                                onClick = viewModel::save,
                                modifier = Modifier.padding(end = 8.dp).testTag(EDIT_PROFILE_SAVE_TAG),
                                enabled = uiState.saveEnabled,
                                filled = true,
                            )
                        }
                    },
                ) {
                    TopBarTitle(stringResource(Res.string.profile_edit_title))
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHighest)
            }
        },
    ) { padding ->
        val contentModifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)
        when (uiState.phase) {
            EditProfilePhase.Loading ->
                Box(modifier = contentModifier.testTag(EDIT_PROFILE_LOADING_TAG), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            EditProfilePhase.LoadError ->
                ListErrorState(onRetry = viewModel::retry, testTag = EDIT_PROFILE_LOAD_ERROR_TAG, modifier = contentModifier)
            EditProfilePhase.Editing ->
                EditProfileForm(
                    uiState = uiState,
                    onDisplayNameChange = viewModel::onDisplayNameChange,
                    onBioChange = viewModel::onBioChange,
                    modifier = contentModifier,
                )
        }
    }
}

/** Frame-8 body: the letter avatar, the two flat fields with live code-point counters, the inline save error (if any)
 *  and the location privacy note. Scrolls and pads for the IME. */
@Composable
private fun EditProfileForm(
    uiState: EditProfileUiState,
    onDisplayNameChange: (String) -> Unit,
    onBioChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.imePadding().verticalScroll(rememberScrollState())) {
        LetterAvatar(
            displayName = uiState.displayName,
            username = uiState.username,
            modifier = Modifier.padding(start = 16.dp, top = 14.dp, bottom = 10.dp).size(PROFILE_AVATAR_SIZE),
            initialsStyle = MaterialTheme.typography.headlineSmall,
        )
        FlatField(
            value = uiState.displayName,
            onValueChange = onDisplayNameChange,
            label = stringResource(Res.string.profile_edit_display_name_label),
            counter = stringResource(Res.string.profile_edit_display_name_counter, uiState.displayNameCount),
            error =
                when {
                    uiState.displayNameOverLimit -> editProfileErrorMessage(EditProfileError.INVALID)
                    uiState.error == EditProfileError.NAME_RESERVED -> editProfileErrorMessage(EditProfileError.NAME_RESERVED)
                    else -> null
                },
            enabled = !uiState.isSaving,
            singleLine = true,
            modifier = Modifier.testTag(EDIT_PROFILE_NAME_FIELD_TAG),
        )
        FlatField(
            value = uiState.bio,
            onValueChange = onBioChange,
            label = stringResource(Res.string.profile_edit_bio_label),
            counter = stringResource(Res.string.profile_edit_bio_counter, uiState.bioCount),
            error = if (uiState.bioOverLimit) editProfileErrorMessage(EditProfileError.INVALID) else null,
            enabled = !uiState.isSaving,
            hint = stringResource(Res.string.profile_edit_bio_supporting),
            minTextHeight = 66.dp,
            modifier = Modifier.testTag(EDIT_PROFILE_BIO_FIELD_TAG),
        )
        uiState.error?.let { error ->
            Text(
                text = editProfileErrorMessage(error),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp).testTag(EDIT_PROFILE_ERROR_TAG),
            )
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Icon(
                painter = painterResource(Res.drawable.ic_privacy_shield),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.success,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = stringResource(Res.string.profile_edit_privacy_note),
                style = MaterialTheme.typography.rowSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * A text field without a box (design D7): [label] and [counter] above the text, a line below that shows focus and error.
 * All of it belongs to the field, so a tap anywhere on it starts typing and a screen reader says the label. The [counter]
 * wraps below the label when they do not fit side by side. [error] is what a screen reader says about a field in error.
 */
@Composable
private fun FlatField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    counter: String,
    error: String?,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    singleLine: Boolean = false,
    hint: String? = null,
    minTextHeight: Dp = 0.dp,
) {
    val colors = MaterialTheme.colorScheme
    val textStyle = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.sp, color = colors.onSurface)
    val labelStyle = MaterialTheme.typography.rowSmall
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    val quiet = if (error != null) colors.error else colors.onSurfaceVariant
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth().semantics { if (error != null) error(error) },
        enabled = enabled,
        textStyle = textStyle,
        singleLine = singleLine,
        interactionSource = interactionSource,
        cursorBrush = SolidColor(if (error != null) colors.error else colors.primary),
    ) { field ->
        Column {
            Column(modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 8.dp)) {
                FlowRow(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(text = label, style = labelStyle, color = quiet)
                    Text(text = counter, style = labelStyle, color = quiet)
                }
                Box(modifier = Modifier.fillMaxWidth().heightIn(min = minTextHeight)) {
                    if (hint != null && value.isEmpty()) Text(text = hint, style = textStyle, color = colors.onSurfaceVariant)
                    field()
                }
            }
            HorizontalDivider(
                color =
                    when {
                        error != null -> colors.error
                        focused -> colors.primary
                        else -> colors.surfaceContainerHighest
                    },
            )
        }
    }
}

@Composable
private fun editProfileErrorMessage(error: EditProfileError): String =
    when (error) {
        EditProfileError.MODERATED -> stringResource(Res.string.profile_edit_error_moderated)
        EditProfileError.NAME_RESERVED -> stringResource(Res.string.profile_edit_error_name_reserved)
        EditProfileError.INVALID -> stringResource(Res.string.profile_edit_error_invalid)
        EditProfileError.RATE_LIMITED -> stringResource(Res.string.profile_edit_error_rate_limited)
        EditProfileError.NETWORK -> stringResource(Res.string.signin_error_network)
    }
