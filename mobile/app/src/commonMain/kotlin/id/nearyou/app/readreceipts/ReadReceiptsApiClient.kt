package id.nearyou.app.readreceipts

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.patch
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.serialization.Serializable
import kotlin.coroutines.cancellation.CancellationException

/** `GET` / `PATCH /api/v1/user/read-receipts` body (bare camelCase, matching the backend DTO). */
@Serializable
data class ReadReceiptsBody(
    val readReceipts: Boolean,
)

/**
 * Thin wrapper over the shared (bearer-authed) [HttpClient] for the read-receipts switch, mirroring
 * `HideDistanceApiClient`. The switch is free for everyone, so there is no Premium field.
 */
class ReadReceiptsApiClient(private val client: HttpClient) {
    /** The stored switch, or `null` on a non-200, a transport failure or a parse failure. */
    suspend fun fetch(): Boolean? =
        try {
            val response: HttpResponse = client.get("/api/v1/user/read-receipts")
            if (response.status == HttpStatusCode.OK) response.body<ReadReceiptsBody>().readReceipts else null
        } catch (cause: CancellationException) {
            throw cause
        } catch (cause: Throwable) {
            null
        }

    /** `true` when the server answered `200`; `false` on anything else. */
    suspend fun set(value: Boolean): Boolean =
        try {
            client.patch("/api/v1/user/read-receipts") {
                contentType(ContentType.Application.Json)
                setBody(ReadReceiptsBody(readReceipts = value))
            }.status == HttpStatusCode.OK
        } catch (cause: CancellationException) {
            throw cause
        } catch (cause: Throwable) {
            false
        }
}
