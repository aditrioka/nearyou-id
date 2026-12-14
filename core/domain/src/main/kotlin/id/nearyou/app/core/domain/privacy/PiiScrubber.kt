package id.nearyou.app.core.domain.privacy

/**
 * Pure PII redaction for backend telemetry text, defined once and shared by:
 *  - `:infra:sentry-jvm` `SentryBootstrap`'s `beforeSend` — the event message and every exception
 *    value. Backstop BEHIND the primary defenses (`sendDefaultPii = false`, no user, no request
 *    data, no breadcrumbs).
 *  - `:infra:otel` `ForbiddenAttributeStripper` — `exception.message` / `exception.stacktrace` on
 *    exported span events (a JDBC span records the pgJDBC exception verbatim; issue #695).
 *
 * Backend sibling of the mobile `:infra:sentry` `PiiScrubber` (same name + shape; that module is
 * KMP android/iOS-only, so this is pattern reuse, not an import — backend-error-reporting spec).
 * Superset of the mobile patterns: server exception messages can also carry emails, IPs, and
 * pgJDBC's server `Detail:` echoes — `Key (col)=(value)` and `Failing row contains (…)`, the latter
 * dumping the WHOLE row incl. post content and `actual_location` EWKB (exact, unfuzzed coordinates),
 * plus the `Where:` context line, which can quote the failing SQL with its values.
 */
object PiiScrubber {
    private const val REDACTED = "[redacted]"

    // pgJDBC unique/FK violations: "Key (email)=(a@b.co) already exists" — keep the column, drop
    // the value. ponytail: values containing ')' are only partially matched; still redacted up to it.
    private val pgKeyDetail = Regex("""Key \(([^)]*)\)=\([^)]*\)""")

    // NOT NULL / CHECK violations: "Failing row contains (<every column value>)." — greedy to the
    // last ')' on the line (row values nest parens).
    private val pgFailingRow = Regex("""Failing row contains \(.*\)""")

    // pgJDBC `Where:` context (trigger / PL/pgSQL / `SQL statement "…"` with its literals) — debugging
    // context, not the error. Postgres separates nested context entries with unindented newlines, so
    // redact up to the next pgJDBC `  Label: ` line, tab-indented stack line (`\tat`, `\t... N more`)
    // or `Caused by:`.
    private val pgWhere = Regex("""Where: [^\n]*(?:\n(?!  \S[^:\n]*: |\t|Caused by:)[^\n]*)*""")

    // WKT points: "POINT(106.8456 -6.2088)" / "SRID=4326;POINT (…)".
    private val wktPoint = Regex("""(?i)\bPOINT\s*\([^)]*\)""")

    // A single labeled coordinate: lat=-6.2088, "lng":106.8456, longitude: 106.8 — keep the label.
    private val labeledCoordinate =
        Regex("""(?i)\b(lat|lng|lon|latitude|longitude)("?\s*[:=]\s*)-?\d{1,3}\.\d+""")

    // A decimal lat,long pair (≥3 fractional digits → real coordinates, not version numbers).
    private val coordinatePair = Regex("""-?\d{1,3}\.\d{3,}\s*,\s*-?\d{1,3}\.\d{3,}""")

    private val bearer = Regex("""(?i)bearer\s+[A-Za-z0-9._~+/=\-]+""")

    private val jwt = Regex("""eyJ[A-Za-z0-9._\-]{10,}""")

    private val email = Regex("""[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}""")

    // ≥4 hex groups so HH:MM:SS timestamps survive. ponytail: compressed forms ("::1") not matched.
    private val ipv6 = Regex("""\b(?:[0-9A-Fa-f]{1,4}:){3,7}[0-9A-Fa-f]{1,4}\b""")

    private val ipv4 = Regex("""\b(?:\d{1,3}\.){3}\d{1,3}\b""")

    /** Returns [text] with every PII-shaped span replaced by `[redacted]`. */
    fun scrub(text: String): String =
        text
            .replace(pgKeyDetail, "Key ($1)=($REDACTED)")
            .replace(pgFailingRow, "Failing row contains ($REDACTED)")
            .replace(pgWhere, "Where: $REDACTED")
            .replace(wktPoint, REDACTED)
            .replace(labeledCoordinate, "$1$2$REDACTED")
            .replace(coordinatePair, REDACTED)
            .replace(bearer, REDACTED)
            .replace(jwt, REDACTED)
            .replace(email, REDACTED)
            .replace(ipv6, REDACTED)
            .replace(ipv4, REDACTED)
}
