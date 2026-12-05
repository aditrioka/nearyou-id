package id.nearyou.app.screens.profileedit

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import id.nearyou.app.auth.SelfUserIdProvider
import id.nearyou.app.data.profile.ProfileEditFlow
import id.nearyou.app.profile.ProfileFlow
import id.nearyou.app.ui.components.LetterAvatar
import id.nearyou.app.ui.components.ListErrorState
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.cta_close
import id.nearyou.resources.generated.resources.cta_save_edit
import id.nearyou.resources.generated.resources.ic_action_clear
import id.nearyou.resources.generated.resources.ic_privacy_shield
import id.nearyou.resources.generated.resources.profile_edit_bio_counter
import id.nearyou.resources.generated.resources.profile_edit_bio_label
import id.nearyou.resources.generated.resources.profile_edit_bio_supporting
import id.nearyou.resources.generated.resources.profile_edit_display_name_counter
import id.nearyou.resources.generated.resources.profile_edit_display_name_label
import id.nearyou.resources.generated.resources.profile_edit_error_invalid
import id.nearyou.resources.generated.resources.profile_edit_error_moderated
import id.nearyou.resources.generated.resources.profile_edit_error_rate_limited
import id.nearyou.resources.generated.resources.profile_edit_privacy_note
import id.nearyou.resources.generated.resources.profile_edit_title
import id.nearyou.resources.generated.resources.signin_error_network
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

/**
 * The Edit Profil screen (`profile-edit`, mockup frame 8) — a full-screen dialog pushed on the root back
 * stack from the self profile's "Edit Profil" button or the Settings AKUN row. Edits the display name and
 * bio only: the username lives in Settings → Ganti username, and the frame's camera badge is omitted (avatar
 * upload is out of scope), so the avatar is the plain letter avatar of the typed name.
 *
 * Navigation-free: ✕ invokes [onBack] without a request; a committed save invokes [onSaved] (the host pops,
 * and the self profile's `ON_RESUME` re-read shows the new values). Owns its own `Scaffold` (a root-stack
 * overlay, like `EditPostScreen`). All copy via `stringResource`; renders under `NearYouTheme` light/dark.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditProfileScreen(
    onBack: () -> Unit,
    onSaved: () -> Unit,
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

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(text = stringResource(Res.string.profile_edit_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag(EDIT_PROFILE_CLOSE_TAG)) {
                        Icon(
                            painter = painterResource(Res.drawable.ic_action_clear),
                            contentDescription = stringResource(Res.string.cta_close),
                        )
                    }
                },
                actions = {
                    if (uiState.phase == EditProfilePhase.Editing) {
                        Button(
                            onClick = viewModel::save,
                            enabled = uiState.saveEnabled,
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            modifier = Modifier.padding(end = 8.dp).testTag(EDIT_PROFILE_SAVE_TAG),
                        ) {
                            Text(text = stringResource(Res.string.cta_save_edit))
                        }
                    }
                },
            )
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

/** Frame-8 body: centered 84 dp letter avatar, the two outlined fields with live code-point counters, the
 *  inline save error (if any) and the location privacy note. Scrolls and pads for the IME. */
@Composable
private fun EditProfileForm(
    uiState: EditProfileUiState,
    onDisplayNameChange: (String) -> Unit,
    onBioChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        LetterAvatar(
            displayName = uiState.displayName,
            username = uiState.username,
            modifier = Modifier.padding(top = 22.dp, bottom = 8.dp).size(84.dp),
        )
        Spacer(modifier = Modifier.height(14.dp))
        OutlinedTextField(
            value = uiState.displayName,
            onValueChange = onDisplayNameChange,
            label = { Text(text = stringResource(Res.string.profile_edit_display_name_label)) },
            singleLine = true,
            isError = uiState.displayNameOverLimit,
            enabled = !uiState.isSaving,
            supportingText = {
                Text(
                    text = stringResource(Res.string.profile_edit_display_name_counter, uiState.displayNameCount),
                    textAlign = TextAlign.End,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            modifier = Modifier.fillMaxWidth().testTag(EDIT_PROFILE_NAME_FIELD_TAG),
        )
        Spacer(modifier = Modifier.height(18.dp))
        OutlinedTextField(
            value = uiState.bio,
            onValueChange = onBioChange,
            label = { Text(text = stringResource(Res.string.profile_edit_bio_label)) },
            minLines = 3,
            isError = uiState.bioOverLimit,
            enabled = !uiState.isSaving,
            supportingText = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(text = stringResource(Res.string.profile_edit_bio_supporting), modifier = Modifier.weight(1f))
                    Text(text = stringResource(Res.string.profile_edit_bio_counter, uiState.bioCount))
                }
            },
            modifier = Modifier.fillMaxWidth().testTag(EDIT_PROFILE_BIO_FIELD_TAG),
        )
        uiState.error?.let { error ->
            Text(
                text = editProfileErrorMessage(error),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp).testTag(EDIT_PROFILE_ERROR_TAG),
            )
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 16.dp),
        ) {
            Icon(
                painter = painterResource(Res.drawable.ic_privacy_shield),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.success,
                modifier = Modifier.size(15.dp),
            )
            Text(
                text = stringResource(Res.string.profile_edit_privacy_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun editProfileErrorMessage(error: EditProfileError): String =
    when (error) {
        EditProfileError.MODERATED -> stringResource(Res.string.profile_edit_error_moderated)
        EditProfileError.INVALID -> stringResource(Res.string.profile_edit_error_invalid)
        EditProfileError.RATE_LIMITED -> stringResource(Res.string.profile_edit_error_rate_limited)
        EditProfileError.NETWORK -> stringResource(Res.string.signin_error_network)
    }
