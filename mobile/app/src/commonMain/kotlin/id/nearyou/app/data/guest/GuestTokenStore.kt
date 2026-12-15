package id.nearyou.app.data.guest

/**
 * Keeps the anonymous guest token across restarts, so a relaunch neither resets the hourly cap nor spends
 * another issuance from a shared network. Plain storage is enough: the token opens only a public page.
 * Account credentials stay in `TokenStore`.
 */
interface GuestTokenStore {
    suspend fun read(): String?

    /** Stores [token]; `null` removes the stored one. */
    suspend fun write(token: String?)
}
