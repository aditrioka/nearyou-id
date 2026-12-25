package id.nearyou.app.infra.revenuecat

import com.revenuecat.purchases.kmp.models.PurchasesErrorCode
import kotlin.test.Test
import kotlin.test.assertEquals

/** paywall-restore-purchases: the restore answer and failure → [RestoreResult] (the SDK itself is manual-verify only). */
class RestoreResultTest {
    @Test
    fun anActiveEntitlementIsRestoredAndAMissingOneIsNothing() {
        assertEquals(RestoreResult.RESTORED, restoreAnswerResult(entitlementActive = true))
        assertEquals(RestoreResult.NOTHING_TO_RESTORE, restoreAnswerResult(entitlementActive = false))
    }

    @Test
    fun aReceiptOfSomeoneElseIsTheOtherAccount() {
        assertEquals(RestoreResult.OTHER_ACCOUNT, restoreFailureResult(PurchasesErrorCode.ReceiptAlreadyInUseError))
        assertEquals(RestoreResult.OTHER_ACCOUNT, restoreFailureResult(PurchasesErrorCode.ReceiptInUseByOtherSubscriberError))
    }

    @Test
    fun aClosedStoreSheetIsCancelledNotFailed() {
        assertEquals(RestoreResult.CANCELLED, restoreFailureResult(PurchasesErrorCode.PurchaseCancelledError))
    }

    @Test
    fun anyOtherErrorIsAFailure() {
        for (code in listOf(PurchasesErrorCode.NetworkError, PurchasesErrorCode.StoreProblemError, PurchasesErrorCode.UnknownError)) {
            assertEquals(RestoreResult.FAILED, restoreFailureResult(code), code.name)
        }
    }
}
