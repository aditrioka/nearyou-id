package id.nearyou.app.share

import id.nearyou.app.auth.CurrentActivityHolder

class AndroidTextSharer(private val activityHolder: CurrentActivityHolder) : TextSharer {
    override fun share(text: String) = Unit
}
