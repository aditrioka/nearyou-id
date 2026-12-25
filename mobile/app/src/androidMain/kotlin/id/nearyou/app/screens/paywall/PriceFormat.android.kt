package id.nearyou.app.screens.paywall

import java.text.NumberFormat
import java.util.Currency

internal actual fun formatPriceMicros(
    amountMicros: Long,
    currencyCode: String,
): String {
    val amount = amountMicros.toDouble() / MICROS_PER_UNIT
    val format = NumberFormat.getCurrencyInstance()
    runCatching {
        val currency = Currency.getInstance(currencyCode)
        format.currency = currency
        // A new currency keeps the decimals of the old one, the phone language's: a Samsung in Indonesian showed $3.96 as US$4.
        format.minimumFractionDigits = currency.defaultFractionDigits
        format.maximumFractionDigits = currency.defaultFractionDigits
    }
    // Whole major-unit amounts (e.g. Rupiah) render without trailing decimals.
    if (amountMicros % MICROS_PER_UNIT == 0L) {
        format.maximumFractionDigits = 0
    }
    return format.format(amount)
}
