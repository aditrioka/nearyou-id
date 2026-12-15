package id.nearyou.app.data.guest

import platform.Foundation.NSUserDefaults

/** iOS [GuestTokenStore]: standard `NSUserDefaults`. */
class IosGuestTokenStore : GuestTokenStore {
    private val defaults = NSUserDefaults.standardUserDefaults

    override suspend fun read(): String? = defaults.stringForKey(KEY_TOKEN)

    override suspend fun write(token: String?) {
        if (token == null) defaults.removeObjectForKey(KEY_TOKEN) else defaults.setObject(token, forKey = KEY_TOKEN)
    }

    override suspend fun isClosed(): Boolean = defaults.boolForKey(KEY_CLOSED)

    override suspend fun setClosed(closed: Boolean) = defaults.setBool(closed, forKey = KEY_CLOSED)

    private companion object {
        const val KEY_TOKEN = "nearyou_guest_token"
        const val KEY_CLOSED = "nearyou_guest_closed"
    }
}
