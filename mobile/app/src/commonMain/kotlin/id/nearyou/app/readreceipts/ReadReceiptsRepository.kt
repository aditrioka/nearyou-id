package id.nearyou.app.readreceipts

/**
 * Settings data-layer seam (docs/11 §2.6) for the read-receipts switch. The `SettingsViewModel` talks to this,
 * never to the [ReadReceiptsApiClient]; a fake implementation backs the screen tests.
 */
interface ReadReceiptsRepository {
    /** The stored switch, or `null` on load failure (the row then stays disabled). */
    suspend fun load(): Boolean?

    /** Persists the switch; `true` on success, `false` on any failure (the row reverts). */
    suspend fun set(value: Boolean): Boolean
}

class DefaultReadReceiptsRepository(
    private val apiClient: ReadReceiptsApiClient,
) : ReadReceiptsRepository {
    override suspend fun load(): Boolean? = apiClient.fetch()

    override suspend fun set(value: Boolean): Boolean = apiClient.set(value)
}
