package id.nearyou.app.di

import id.nearyou.app.appeal.AppealSession
import id.nearyou.app.auth.InMemoryTokenStore
import id.nearyou.app.auth.SignInOutcome
import id.nearyou.app.auth.TokenPair
import id.nearyou.app.auth.TokenRefresher
import id.nearyou.app.auth.TokenStore
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.koin.mp.KoinPlatformTools
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The ban of a refused refresh must land in the [AppealSession] that the sign-in screen reads. `TokenRefresher` has a
 * default for it, so a [mobileModule] that forgets to pass the shared one still compiles and only loses the ban screen.
 */
class BannedSessionKoinResolutionTest {
    @BeforeTest
    fun ensureNoLeakedKoinState() {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
    }

    @AfterTest
    fun tearDown() = stopKoin()

    @Test
    fun mobileModule_givesTheRefresherTheSharedAppealSession() =
        runTest {
            val platform = module { single<TokenStore> { InMemoryTokenStore(TokenPair("at", "rt", 0L)) } }
            val koin = startKoin { modules(mobileModule, platform) }.koin
            val client =
                HttpClient(
                    MockEngine {
                        respond(
                            """{"error":{"code":"account_banned"},"appeal_token":"appeal-1"}""",
                            HttpStatusCode.Forbidden,
                            headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                    },
                ) { install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) } }

            koin.get<TokenRefresher>().refresh(client)

            assertEquals(SignInOutcome.Banned(null), koin.get<AppealSession>().ban)
        }
}
