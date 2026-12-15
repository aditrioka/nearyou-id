package id.nearyou.app.admin.accountsecurity

import com.webauthn4j.WebAuthnManager
import com.webauthn4j.converter.util.ObjectConverter
import com.webauthn4j.credential.CredentialRecordImpl
import com.webauthn4j.data.AuthenticationParameters
import com.webauthn4j.data.PublicKeyCredentialParameters
import com.webauthn4j.data.PublicKeyCredentialType
import com.webauthn4j.data.RegistrationParameters
import com.webauthn4j.data.attestation.authenticator.AAGUID
import com.webauthn4j.data.attestation.authenticator.AttestedCredentialData
import com.webauthn4j.data.attestation.authenticator.COSEKey
import com.webauthn4j.data.attestation.statement.COSEAlgorithmIdentifier
import com.webauthn4j.data.client.Origin
import com.webauthn4j.data.client.challenge.DefaultChallenge
import com.webauthn4j.server.ServerProperty
import com.webauthn4j.verifier.exception.MaliciousCounterValueException
import id.nearyou.app.admin.auth.AesGcmCipher
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.slf4j.LoggerFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID

/** A verified new passkey, ready to store. [publicKey] is the COSE key as CBOR. */
class NewPasskey(
    val credentialId: ByteArray,
    val publicKey: ByteArray,
    val signCount: Long,
)

/** The stored fields an assertion is verified against. */
class StoredPasskey(
    val credentialId: ByteArray,
    val publicKey: ByteArray,
    val signCount: Long,
)

/**
 * The two WebAuthn ceremonies of the admin panel (`admin-account-security`,
 * `admin-login` "The passkey step completes the sign-in"): option JSON for the
 * browser's `parse…OptionsFromJSON`, and verification of its `toJSON()` answers.
 *
 * webauthn4j checks type, challenge, origin, RP ID hash, user presence, user
 * verification, signature and counter. The caller owns the rest: claiming the
 * challenge, and that the credential belongs to the admin of that challenge.
 */
class PasskeyCeremonies(
    val relyingParty: RelyingParty,
) {
    private val converter = ObjectConverter()
    private val manager = WebAuthnManager.createNonStrictWebAuthnManager(converter)

    fun creationOptionsJson(
        adminId: UUID,
        email: String,
        displayName: String,
        challenge: ByteArray,
        existingCredentialIds: List<ByteArray>,
    ): String =
        buildJsonObject {
            put("challenge", challenge.base64Url())
            putJsonObject("rp") {
                put("id", relyingParty.rpId)
                put("name", RP_NAME)
            }
            putJsonObject("user") {
                put("id", AesGcmCipher.adminUuidAsBytes(adminId).base64Url())
                put("name", email)
                put("displayName", displayName)
            }
            putJsonArray("pubKeyCredParams") {
                ALGORITHMS.forEach {
                    addJsonObject {
                        put("type", PUBLIC_KEY)
                        put("alg", it.value)
                    }
                }
            }
            put("timeout", CEREMONY_TIMEOUT_MS)
            put("attestation", "none")
            putJsonObject("authenticatorSelection") {
                put("residentKey", "preferred")
                put("userVerification", "required")
            }
            putCredentials("excludeCredentials", existingCredentialIds)
        }.toString()

    fun requestOptionsJson(
        challenge: ByteArray,
        credentialIds: List<ByteArray>,
    ): String =
        buildJsonObject {
            put("challenge", challenge.base64Url())
            put("rpId", relyingParty.rpId)
            put("timeout", CEREMONY_TIMEOUT_MS)
            put("userVerification", "required")
            putCredentials("allowCredentials", credentialIds)
        }.toString()

    /** Null when [credentialJson] is malformed or does not verify against [challenge]. */
    fun verifyRegistration(
        credentialJson: String,
        challenge: ByteArray,
    ): NewPasskey? =
        rejectInvalid {
            val parameters = RegistrationParameters(serverProperty(challenge), CREDENTIAL_PARAMETERS, true)
            val authenticatorData =
                manager.verifyRegistrationResponseJSON(credentialJson, parameters).attestationObject?.authenticatorData
            val credential = authenticatorData?.attestedCredentialData ?: return null
            NewPasskey(
                credentialId = credential.credentialId,
                publicKey = converter.cborConverter.writeValueAsBytes(credential.coseKey),
                signCount = authenticatorData.signCount,
            )
        }

    /** The raw credential id an assertion claims to use, or null when [credentialJson] is malformed. */
    fun credentialIdOf(credentialJson: String): ByteArray? =
        rejectInvalid { manager.parseAuthenticationResponseJSON(credentialJson).credentialId }

    /**
     * The new signature counter, or null when the assertion does not verify
     * against [passkey] and [challenge], or names a user other than [adminId].
     */
    fun verifyAssertion(
        credentialJson: String,
        challenge: ByteArray,
        adminId: UUID,
        passkey: StoredPasskey,
    ): Long? =
        rejectInvalid {
            val coseKey = converter.cborConverter.readValue(passkey.publicKey, COSEKey::class.java) ?: return null
            // V16 stores neither the AAGUID nor the backup / user-verification
            // history; the library skips the checks whose stored value is null.
            val record =
                CredentialRecordImpl(
                    null,
                    null,
                    null,
                    null,
                    passkey.signCount,
                    AttestedCredentialData(AAGUID.ZERO, passkey.credentialId, coseKey),
                    null,
                    null,
                    null,
                    null,
                )
            val parameters =
                AuthenticationParameters(serverProperty(challenge), record, listOf(passkey.credentialId), true)
            val result =
                try {
                    manager.verifyAuthenticationResponseJSON(credentialJson, parameters)
                } catch (_: MaliciousCounterValueException) {
                    // Raised after the signature checked out: the sign of a cloned authenticator.
                    log.warn("event=admin_passkey_counter_regression admin_id={}", adminId)
                    return null
                }
            val handle = result.userHandle
            // Security keys that store no account return no handle; one that is present must match.
            if (handle != null && handle.isNotEmpty() && !MessageDigest.isEqual(handle, AesGcmCipher.adminUuidAsBytes(adminId))) return null
            result.authenticatorData?.signCount
        }

    private fun serverProperty(challenge: ByteArray): ServerProperty =
        ServerProperty
            .builder()
            .origin(Origin(relyingParty.origin))
            .rpId(relyingParty.rpId)
            .challenge(DefaultChallenge(challenge))
            .build()

    private fun JsonObjectBuilder.putCredentials(
        name: String,
        ids: List<ByteArray>,
    ) {
        putJsonArray(name) {
            ids.forEach {
                addJsonObject {
                    put("type", PUBLIC_KEY)
                    put("id", it.base64Url())
                }
            }
        }
    }

    /**
     * Untrusted browser JSON: every way it can be wrong is the same answer, null.
     * Deliberately broad: besides its own exceptions the library lets raw Jackson
     * errors and null dereferences out for hostile input, which would be a 500.
     * Only the exception class is logged; messages can quote the posted JSON.
     */
    private inline fun <T> rejectInvalid(block: () -> T?): T? =
        try {
            block()
        } catch (ex: RuntimeException) {
            log.info("event=admin_passkey_rejected cause={}", ex::class.simpleName)
            null
        }

    companion object {
        const val CHALLENGE_BYTES = 32
        private const val CEREMONY_TIMEOUT_MS = 300_000
        private const val PUBLIC_KEY = "public-key"
        private const val RP_NAME = "NearYou Admin"

        // ES256 covers every current authenticator; RS256 is for older Windows Hello.
        private val ALGORITHMS = listOf(COSEAlgorithmIdentifier.ES256, COSEAlgorithmIdentifier.RS256)
        private val CREDENTIAL_PARAMETERS =
            ALGORITHMS.map { PublicKeyCredentialParameters(PublicKeyCredentialType.PUBLIC_KEY, it) }
        private val random = SecureRandom()
        private val log = LoggerFactory.getLogger(PasskeyCeremonies::class.java)

        fun newChallenge(): ByteArray = ByteArray(CHALLENGE_BYTES).also(random::nextBytes)

        private fun ByteArray.base64Url(): String = Base64.getUrlEncoder().withoutPadding().encodeToString(this)
    }
}
