package id.nearyou.app.share

import android.content.Intent
import id.nearyou.app.auth.CurrentActivityHolder

/**
 * Android [TextSharer]: `ACTION_SEND` through the system chooser, which also handles a phone with no
 * app that accepts text. Started from the foreground Activity so the menu opens in the app's own task
 * and Back returns to the screen. No Activity in the foreground means nobody tapped: nothing happens.
 */
class AndroidTextSharer(private val activityHolder: CurrentActivityHolder) : TextSharer {
    override fun share(text: String) {
        val send =
            Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, text)
        activityHolder.activity?.startActivity(Intent.createChooser(send, null))
    }
}
