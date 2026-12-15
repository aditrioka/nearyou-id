package id.nearyou.app.admin.accountsecurity

import id.nearyou.app.LOCAL_KTOR_ENVIRONMENTS
import org.slf4j.LoggerFactory
import java.net.URI
import java.net.URISyntaxException

/**
 * Whether an admin needs a passkey to use the panel (`admin-account-security` "A
 * passkey is required outside local and staging environments"). An allowlist, so
 * the config default `production` — or a misnamed environment — requires one.
 */
fun passkeyRequired(environmentName: String): Boolean = environmentName !in LOCAL_KTOR_ENVIRONMENTS + "staging"

/**
 * The WebAuthn relying party of the admin panel: the one origin passkeys are
 * bound to, and its exact host as RP ID (never a parent domain, which would let
 * sibling subdomains request admin passkeys).
 */
data class RelyingParty(
    val origin: String,
    val rpId: String,
) {
    companion object {
        private const val LOCAL_DEFAULT_ORIGIN = "http://localhost:8080"
        private val log = LoggerFactory.getLogger(RelyingParty::class.java)

        /**
         * Resolve `ADMIN_WEBAUTHN_ORIGIN` (`admin-account-security` "The relying
         * party comes from one setting and fails closed"). Null = passkeys are
         * unavailable: the app still boots, because the same process serves the
         * public API, but no ceremony runs.
         */
        fun resolve(
            environmentName: String,
            configuredOrigin: String?,
        ): RelyingParty? {
            val isLocal = environmentName in LOCAL_KTOR_ENVIRONMENTS
            val value = configuredOrigin?.takeIf { it.isNotBlank() } ?: LOCAL_DEFAULT_ORIGIN.takeIf { isLocal }
            val relyingParty = value?.let { parse(it, allowHttp = isLocal) }
            if (relyingParty == null) {
                log.error(
                    "event=admin_webauthn_unavailable reason={} " +
                        "detail=\"ADMIN_WEBAUTHN_ORIGIN must be the https origin of the admin panel\"",
                    if (value == null) "unset" else "invalid",
                )
            }
            return relyingParty
        }

        private fun parse(
            value: String,
            allowHttp: Boolean,
        ): RelyingParty? {
            val uri =
                try {
                    URI(value)
                } catch (_: URISyntaxException) {
                    return null
                }
            val host = uri.host?.lowercase() ?: return null
            val schemeAllowed = uri.scheme == "https" || (allowHttp && uri.scheme == "http")
            val port = if (uri.port == -1) "" else ":${uri.port}"
            // Rebuilding the origin rejects a path, query, user info or upper case.
            return RelyingParty(origin = value, rpId = host).takeIf { schemeAllowed && value == "${uri.scheme}://$host$port" }
        }
    }
}
