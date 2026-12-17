package id.nearyou.app.screens.faq

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import id.nearyou.app.screens.settings.SettingsTopBar
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.account_loss_disclosure
import id.nearyou.resources.generated.resources.account_separation_disclosure
import id.nearyou.resources.generated.resources.chat_moderation_disclosure
import id.nearyou.resources.generated.resources.faq_account_loss_question
import id.nearyou.resources.generated.resources.faq_account_separation_question
import id.nearyou.resources.generated.resources.faq_chat_question
import id.nearyou.resources.generated.resources.faq_quota_reset_answer
import id.nearyou.resources.generated.resources.faq_quota_reset_question
import id.nearyou.resources.generated.resources.faq_title
import id.nearyou.resources.generated.resources.faq_username_hold_answer
import id.nearyou.resources.generated.resources.faq_username_hold_question
import org.jetbrains.compose.resources.stringResource

/** Question to answer, in display order. The first three answers are the onboarding disclosures. */
private val ENTRIES =
    listOf(
        Res.string.faq_account_loss_question to Res.string.account_loss_disclosure,
        Res.string.faq_account_separation_question to Res.string.account_separation_disclosure,
        Res.string.faq_chat_question to Res.string.chat_moderation_disclosure,
        Res.string.faq_username_hold_question to Res.string.faq_username_hold_answer,
        Res.string.faq_quota_reset_question to Res.string.faq_quota_reset_answer,
    )

/**
 * "Pertanyaan umum" (`mobile-faq`, mockup frame 24): a static page that also works without a session, opened from
 * the sign-in screen and from Pengaturan.
 */
@Composable
fun FaqScreen(onBack: () -> Unit) {
    Scaffold(topBar = { SettingsTopBar(title = stringResource(Res.string.faq_title), onBack = onBack) }) { padding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            ENTRIES.forEach { (question, answer) ->
                Text(
                    text = stringResource(question),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.padding(top = 12.dp).semantics { heading() },
                )
                Text(
                    text = stringResource(answer),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
                )
            }
        }
    }
}
