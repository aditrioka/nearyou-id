package id.nearyou.app.data.guest

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Android [GuestTokenStore]: private `SharedPreferences`, on IO because the first access loads the file. */
class AndroidGuestTokenStore(context: Context) : GuestTokenStore {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override suspend fun read(): String? = withContext(Dispatchers.IO) { prefs.getString(KEY_TOKEN, null) }

    override suspend fun write(token: String?) {
        // putString(null) removes the key.
        withContext(Dispatchers.IO) { prefs.edit().putString(KEY_TOKEN, token).apply() }
    }

    override suspend fun isClosed(): Boolean = withContext(Dispatchers.IO) { prefs.getBoolean(KEY_CLOSED, false) }

    override suspend fun setClosed(closed: Boolean) {
        withContext(Dispatchers.IO) { prefs.edit().putBoolean(KEY_CLOSED, closed).apply() }
    }

    private companion object {
        const val PREFS_NAME = "nearyou_guest"
        const val KEY_TOKEN = "guest_token"
        const val KEY_CLOSED = "guest_closed"
    }
}
