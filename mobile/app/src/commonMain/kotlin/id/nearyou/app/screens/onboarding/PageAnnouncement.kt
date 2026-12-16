package id.nearyou.app.screens.onboarding

/**
 * Has the screen reader say the [title] of the page that was just opened. Only iOS needs it: Android announces a
 * changed `paneTitle` itself, which Compose does not pass on to VoiceOver.
 */
internal expect fun announcePage(title: String)
