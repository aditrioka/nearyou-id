package id.nearyou.app.screens.post

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.unit.dp
import id.nearyou.app.data.profile.SelfIdentity
import id.nearyou.app.ui.components.LetterAvatar
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.cta_reply
import id.nearyou.resources.generated.resources.ic_send_filled
import id.nearyou.resources.generated.resources.post_detail_post_gone
import id.nearyou.resources.generated.resources.post_detail_reply_counter
import id.nearyou.resources.generated.resources.post_detail_reply_placeholder
import id.nearyou.resources.generated.resources.signin_error_network
import id.nearyou.resources.theme.rowSmall
import id.nearyou.resources.theme.rowText
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

/**
 * The reply composer — the Scaffold bottom bar, frame 7's `.dock`: under a 1 dp line one pill that holds the text (it
 * grows up to five lines) and the send icon — the "Balas" CTA, disabled while the draft is empty / over-limit /
 * in-flight (the [replyComposerUiState] gate, so the client never submits invalid content). While the draft is
 * non-empty a live `N/280` code-point counter renders above the row (error-tinted past the limit). A post-gone /
 * network [banner] renders above too; for the network case the send action itself is the retry (the draft is preserved
 * on failure). Keeps itself above the navigation bar AND the IME (06-#4). A known [selfIdentity] leads the row with the
 * viewer's own 32 dp [LetterAvatar] (post-detail-follow-and-self-avatar) — decorative, so it exposes no semantics
 * beyond its test tag.
 */
@Composable
internal fun ReplyComposer(
    content: String,
    onContentChange: (String) -> Unit,
    inFlight: Boolean,
    banner: PostDetailBanner?,
    onSubmit: () -> Unit,
    focusRequester: FocusRequester,
    selfIdentity: SelfIdentity?,
) {
    val composer = replyComposerUiState(content, inFlight)
    KeyboardBar {
        if (banner != null) {
            BannerText(banner = banner, modifier = Modifier.padding(start = 14.dp, top = 8.dp, end = 14.dp))
        }
        if (content.isNotEmpty()) {
            Text(
                text = stringResource(Res.string.post_detail_reply_counter, composer.charCount),
                style = MaterialTheme.typography.rowSmall,
                color = if (composer.overLimit) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.align(Alignment.End).padding(top = 4.dp, end = 24.dp),
            )
        }
        Row(
            modifier = Modifier.padding(start = 10.dp, top = 4.dp, end = 10.dp, bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            if (selfIdentity != null) {
                LetterAvatar(
                    displayName = selfIdentity.displayName,
                    username = selfIdentity.username,
                    // Level with the pill's last line.
                    modifier =
                        Modifier
                            .padding(bottom = 8.dp)
                            .size(32.dp)
                            .clearAndSetSemantics { testTag = POST_DETAIL_COMPOSER_AVATAR_TAG },
                )
            }
            Row(
                modifier =
                    Modifier
                        .weight(1f)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(24.dp))
                        .testTag(POST_DETAIL_REPLY_PILL_TAG),
                verticalAlignment = Alignment.Bottom,
            ) {
                PlainTextField(
                    value = content,
                    onValueChange = onContentChange,
                    placeholder = stringResource(Res.string.post_detail_reply_placeholder),
                    textStyle = MaterialTheme.typography.rowText,
                    enabled = !inFlight,
                    maxLines = 5,
                    contentPadding = PaddingValues(start = 14.dp, top = 14.dp, bottom = 14.dp),
                    modifier = Modifier.weight(1f).focusRequester(focusRequester).testTag(POST_DETAIL_REPLY_FIELD_TAG),
                )
                IconButton(
                    onClick = onSubmit,
                    enabled = composer.submitEnabled,
                    colors = IconButtonDefaults.iconButtonColors(contentColor = MaterialTheme.colorScheme.primary),
                    modifier = Modifier.size(48.dp).testTag(POST_DETAIL_REPLY_SEND_TAG),
                ) {
                    Icon(
                        painter = painterResource(Res.drawable.ic_send_filled),
                        contentDescription = stringResource(Res.string.cta_reply),
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

/** Renders a [PostDetailBanner] — the terminal post-gone copy or the generic retryable network copy (the
 *  like / reply caps are the cap dialog, not a banner). Always via `stringResource` (no literals). */
@Composable
internal fun BannerText(
    banner: PostDetailBanner,
    modifier: Modifier = Modifier,
) {
    val message =
        when (banner) {
            PostDetailBanner.PostGone -> stringResource(Res.string.post_detail_post_gone)
            PostDetailBanner.Network -> stringResource(Res.string.signin_error_network)
        }
    Text(
        text = message,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.error,
        modifier = modifier.fillMaxWidth(),
    )
}
