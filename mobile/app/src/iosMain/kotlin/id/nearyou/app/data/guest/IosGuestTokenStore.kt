package id.nearyou.app.data.guest

import platform.Foundation.NSUserDefaults

/** iOS [GuestTokenStore]: standard `NSUserDefaults`. */
class IosGuestTokenStore : GuestTokenStore {
    private val defaults = NSUserDefaults.standardUserDefaults

    override suspend fun read(): String? = defaults.stringForKey(KEY_TOKEN)

    override suspend fun write(token: String?) {
        if (token == null) defaults.removeObjectForKey(KEY_TOKEN) else defaults.setObject(token, forKey = KEY_TOKEN)
    }

    private companion object {
        const val KEY_TOKEN = "nearyou_guest_token"
    }
}
