package id.nearyou.app.ui.components

import androidx.compose.ui.platform.UriHandler

/** Opens [uri] in the app the device has for it. Without one (Android without a browser) nothing happens. */
internal fun UriHandler.openOrIgnore(uri: String) {
    try {
        openUri(uri)
    } catch (_: IllegalArgumentException) {
        // Android throws this when no app can open the address; uncaught it would close the app.
    }
}
