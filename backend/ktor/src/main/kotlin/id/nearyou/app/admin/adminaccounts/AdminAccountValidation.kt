package id.nearyou.app.admin.adminaccounts

import id.nearyou.app.admin.auth.AdminLoginRoutes

/**
 * Server-side input rules for `admin-account-management` (design D12). Every
 * function returns the normalized value, or null when the input is refused.
 */
object AdminAccountValidation {
    const val EMAIL_MAX = 320
    const val DISPLAY_NAME_MAX = 100
    const val PASSWORD_MIN = 12
    const val PASSWORD_MAX = AdminLoginRoutes.MAX_FIELD_LENGTH

    /** The V16 `admin_users.role` CHECK values, in display order. */
    val ROLES: List<String> = listOf("owner", "admin", "moderator", "read_only")

    /** Trimmed + lowercased; one `@` with non-empty sides; no whitespace/control chars. */
    fun normalizeEmail(raw: String?): String? {
        val email = raw?.trim()?.lowercase() ?: return null
        if (email.isEmpty() || email.codePointCount(0, email.length) > EMAIL_MAX) return null
        if (email.any { it.isWhitespace() || it.isISOControl() }) return null
        val at = email.indexOf('@')
        if (at <= 0 || at != email.lastIndexOf('@') || at == email.length - 1) return null
        return email
    }

    /** Trimmed, 1–100 code points (VARCHAR(100)), no control characters. */
    fun normalizeDisplayName(raw: String?): String? {
        val name = raw?.trim() ?: return null
        if (name.isEmpty() || name.codePointCount(0, name.length) > DISPLAY_NAME_MAX) return null
        if (name.any { it.isISOControl() }) return null
        return name
    }

    fun validRole(raw: String?): String? = raw?.takeIf { it in ROLES }

    /** 12–1024 characters and equal to its confirmation. */
    fun passwordAcceptable(
        password: String,
        confirmation: String,
    ): Boolean = password.length in PASSWORD_MIN..PASSWORD_MAX && password == confirmation
}
