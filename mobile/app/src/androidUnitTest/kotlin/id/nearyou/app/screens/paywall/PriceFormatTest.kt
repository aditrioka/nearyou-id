package id.nearyou.app.screens.paywall

import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The decimals follow the store's currency, not the currency of the phone's language. Japanese stands in for
 * Indonesian: some phones (Samsung A17) give the rupiah no decimals, like the yen; the JVM gives it two.
 */
class PriceFormatTest {
    private val original = Locale.getDefault()

    @AfterTest
    fun restoreLocale() = Locale.setDefault(original)

    @Test
    fun aDollarPriceKeepsItsCentsWhereTheLocalCurrencyHasNone() {
        Locale.setDefault(Locale.JAPAN)
        assertEquals("$0.14", formatPriceMicros(990_000L / 7, "USD"))
        assertEquals("$3.96", formatPriceMicros(3_960_000L, "USD"))
    }

    @Test
    fun aWholeAmountHasNoDecimals() {
        Locale.setDefault(Locale.JAPAN)
        assertEquals("$5", formatPriceMicros(5_000_000L, "USD"))
    }
}
