package id.nearyou.app.share

/**
 * Opens the phone's own share menu with a text (`mobile-referral`). One implementation per platform,
 * bound in `platformModule` (docs/11 § 2.5). What the user picks, or whether they pick anything, is
 * not reported back.
 */
interface TextSharer {
    fun share(text: String)
}
