package id.nearyou.app.ui.components

/**
 * A count with the Indonesian `.` thousands separator: 1204 → "1.204", 1250000 → "1.250.000", 128 → "128".
 * The profile header stat row (mockup frame 3). Locale-free on purpose: the app's copy is Indonesian-only,
 * and commonMain has no locale-aware number formatter.
 */
fun groupedCount(value: Long): String {
    val digits = kotlin.math.abs(value).toString()
    val grouped = digits.reversed().chunked(3).joinToString(".").reversed()
    return if (value < 0) "-$grouped" else grouped
}
