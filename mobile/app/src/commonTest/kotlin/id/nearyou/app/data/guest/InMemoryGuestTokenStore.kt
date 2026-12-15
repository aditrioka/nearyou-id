package id.nearyou.app.data.guest

class InMemoryGuestTokenStore(
    var token: String? = null,
    var closed: Boolean = false,
) : GuestTokenStore {
    override suspend fun read(): String? = token

    override suspend fun write(token: String?) {
        this.token = token
    }

    override suspend fun isClosed(): Boolean = closed

    override suspend fun setClosed(closed: Boolean) {
        this.closed = closed
    }
}
