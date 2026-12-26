package id.nearyou.app.ui.components

import androidx.compose.runtime.Composable

/** Whether TalkBack or VoiceOver is on now; follows a change while the app is open. */
@Composable
internal expect fun rememberScreenReaderOn(): Boolean
