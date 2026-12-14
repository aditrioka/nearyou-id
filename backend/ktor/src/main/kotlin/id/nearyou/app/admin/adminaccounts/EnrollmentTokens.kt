package id.nearyou.app.admin.adminaccounts

import id.nearyou.app.admin.auth.AdminLoginRoutes
import id.nearyou.app.admin.auth.HashUtil
import java.security.SecureRandom

/** Enrollment-link token + TOTP secret minting (design D1–D3). */
object EnrollmentTokens {
    /** Lifetime of an enrollment link (`NOW() + 24 hours`, written in SQL). */
    const val TTL_HOURS = 24
    private const val TOTP_SECRET_BYTES = 20 // 160 bits → 32 base32 chars
    private val TOKEN_SHAPE = Regex("^[A-Za-z0-9_-]{43}$")
    private val secureRandom = SecureRandom()

    class Minted(val token: String, val hash: String)

    /** 32 SecureRandom bytes, base64url (43 chars); only [Minted.hash] is stored. */
    fun mint(): Minted {
        val token = AdminLoginRoutes.generateOpaqueToken()
        return Minted(token, HashUtil.sha256Hex(token))
    }

    /** SHA-256 hex of a well-shaped path token, or null for any other shape
     *  (answered with the same 404 as an unknown token). */
    fun hashOf(token: String?): String? = token?.takeIf { TOKEN_SHAPE.matches(it) }?.let(HashUtil::sha256Hex)

    fun newTotpSecret(): ByteArray = ByteArray(TOTP_SECRET_BYTES).also(secureRandom::nextBytes)
}
