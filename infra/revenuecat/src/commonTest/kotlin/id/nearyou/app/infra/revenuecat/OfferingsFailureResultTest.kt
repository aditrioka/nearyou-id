package id.nearyou.app.infra.revenuecat

import com.revenuecat.purchases.kmp.models.PurchasesErrorCode
import kotlin.test.Test
import kotlin.test.assertEquals

/** mobile-paywall § "Prices that failed to load offer a retry": which failed fetch is worth another try. */
class OfferingsFailureResultTest {
    @Test
    fun aMissingSetupIsUnavailable() {
        listOf(
            PurchasesErrorCode.ConfigurationError,
            PurchasesErrorCode.InvalidCredentialsError,
            PurchasesErrorCode.PurchaseNotAllowedError,
        ).forEach { assertEquals(OfferingsResult.Unavailable, offeringsFailureResult(it), it.name) }
    }

    @Test
    fun aNetworkStoreOrServerProblemIsFailed() {
        listOf(
            PurchasesErrorCode.NetworkError,
            PurchasesErrorCode.StoreProblemError,
            PurchasesErrorCode.UnknownBackendError,
            PurchasesErrorCode.UnknownError,
        ).forEach { assertEquals(OfferingsResult.Failed, offeringsFailureResult(it), it.name) }
    }
}
