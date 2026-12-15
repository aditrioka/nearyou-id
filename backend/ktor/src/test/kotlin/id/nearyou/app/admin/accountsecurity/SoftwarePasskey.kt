package id.nearyou.app.admin.accountsecurity

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.math.BigInteger
import java.nio.ByteBuffer
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.AlgorithmParameterSpec
import java.security.spec.ECGenParameterSpec
import java.security.spec.RSAKeyGenParameterSpec
import java.util.Base64

/**
 * A JDK-only authenticator plus browser: it answers the two WebAuthn
 * ceremonies with the JSON `PublicKeyCredential.toJSON()` would produce. It is
 * written against the WebAuthn byte layout rather than webauthn4j's own
 * emulator, so a test failure means the two disagree. Every switch that a
 * forged or phished response would change is a parameter.
 */
class SoftwarePasskey(
    val credentialId: ByteArray = ByteArray(32).also { SecureRandom().nextBytes(it) },
    private val algorithm: Algorithm = Algorithm.ES256,
) {
    /** [cose] is the CBOR of the COSE algorithm number; ES384 is one the panel does not offer. */
    enum class Algorithm(
        val keyType: String,
        val keySpec: AlgorithmParameterSpec,
        val signature: String,
        val cose: ByteArray,
    ) {
        ES256("EC", ECGenParameterSpec("secp256r1"), "SHA256withECDSA", byteArrayOf(0x26)),
        RS256("RSA", RSAKeyGenParameterSpec(2048, RSAKeyGenParameterSpec.F4), "SHA256withRSA", byteArrayOf(0x39, 0x01, 0x00)),
        ES384("EC", ECGenParameterSpec("secp384r1"), "SHA384withECDSA", byteArrayOf(0x38, 0x22)),
    }

    private val keyPair = KeyPairGenerator.getInstance(algorithm.keyType).also { it.initialize(algorithm.keySpec) }.generateKeyPair()

    fun registrationJson(
        challenge: ByteArray,
        origin: String = ORIGIN,
        rpId: String = RP_ID,
        userVerified: Boolean = true,
        synced: Boolean = false,
        counter: Int = 0,
    ): String {
        val authenticatorData =
            authenticatorData(rpId, flags(userVerified, synced) or FLAG_ATTESTED, counter) +
                ByteArray(16) + // AAGUID: zero under attestation "none"
                ByteBuffer.allocate(2).putShort(credentialId.size.toShort()).array() +
                credentialId +
                coseKey()
        // CBOR map(3): fmt = "none", attStmt = {}, authData = bytes (two-byte length)
        val attestationObject =
            byteArrayOf(0xA3.toByte()) + cborText("fmt") + cborText("none") +
                cborText("attStmt") + byteArrayOf(0xA0.toByte()) +
                cborText("authData") + byteArrayOf(0x59) +
                ByteBuffer.allocate(2).putShort(authenticatorData.size.toShort()).array() + authenticatorData
        return credentialJson {
            put("clientDataJSON", clientData("webauthn.create", challenge, origin).b64())
            put("attestationObject", attestationObject.b64())
        }
    }

    fun assertionJson(
        challenge: ByteArray,
        origin: String = ORIGIN,
        rpId: String = RP_ID,
        userVerified: Boolean = true,
        synced: Boolean = false,
        counter: Int = 1,
        userHandle: ByteArray? = null,
        breakSignature: Boolean = false,
        type: String = "webauthn.get",
    ): String {
        val authenticatorData = authenticatorData(rpId, flags(userVerified, synced), counter)
        val clientData = clientData(type, challenge, origin)
        val signed = authenticatorData + sha256(clientData) + (if (breakSignature) byteArrayOf(0) else byteArrayOf())
        val signature =
            Signature.getInstance(algorithm.signature).run {
                initSign(keyPair.private)
                update(signed)
                sign()
            }
        return credentialJson {
            put("clientDataJSON", clientData.b64())
            put("authenticatorData", authenticatorData.b64())
            put("signature", signature.b64())
            userHandle?.let { put("userHandle", it.b64()) }
        }
    }

    private fun credentialJson(response: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): String =
        buildJsonObject {
            put("id", credentialId.b64())
            put("rawId", credentialId.b64())
            put("type", "public-key")
            put("authenticatorAttachment", "platform")
            putJsonObject("response", response)
            putJsonObject("clientExtensionResults") {}
        }.toString()

    private fun clientData(
        type: String,
        challenge: ByteArray,
        origin: String,
    ): ByteArray = """{"type":"$type","challenge":"${challenge.b64()}","origin":"$origin","crossOrigin":false}""".toByteArray()

    private fun authenticatorData(
        rpId: String,
        flags: Int,
        counter: Int,
    ): ByteArray = sha256(rpId.toByteArray()) + byteArrayOf(flags.toByte()) + ByteBuffer.allocate(4).putInt(counter).array()

    /** The public key as COSE CBOR, the form `admin_webauthn_credentials.public_key` stores. */
    fun coseKey(): ByteArray =
        when (val key = keyPair.public) {
            // map(4): kty RSA, alg, n (256 bytes), e (65537)
            is RSAPublicKey ->
                byteArrayOf(0xA4.toByte(), 0x01, 0x03, 0x03) + algorithm.cose +
                    byteArrayOf(0x20, 0x59, 0x01, 0x00) + key.modulus.toFixedBytes(256) +
                    byteArrayOf(0x21, 0x43, 0x01, 0x00, 0x01)
            // map(5): kty EC2, alg, crv (P-256 = 1, P-384 = 2), x, y
            is ECPublicKey -> {
                val size = if (algorithm == Algorithm.ES384) 48 else 32
                val curve: Byte = if (algorithm == Algorithm.ES384) 2 else 1
                byteArrayOf(0xA5.toByte(), 0x01, 0x02, 0x03) + algorithm.cose + byteArrayOf(0x20, curve) +
                    byteArrayOf(0x21, 0x58, size.toByte()) + key.w.affineX.toFixedBytes(size) +
                    byteArrayOf(0x22, 0x58, size.toByte()) + key.w.affineY.toFixedBytes(size)
            }
            else -> error("unexpected key type")
        }

    companion object {
        const val ORIGIN = "http://localhost:8080"
        const val RP_ID = "localhost"
        private const val FLAG_PRESENT = 0x01
        private const val FLAG_VERIFIED = 0x04
        private const val FLAG_BACKUP_ELIGIBLE_AND_STATE = 0x18
        private const val FLAG_ATTESTED = 0x40

        private fun flags(
            userVerified: Boolean,
            synced: Boolean,
        ): Int =
            FLAG_PRESENT or (if (userVerified) FLAG_VERIFIED else 0) or (if (synced) FLAG_BACKUP_ELIGIBLE_AND_STATE else 0)

        private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)

        private fun cborText(text: String) = byteArrayOf((0x60 + text.length).toByte()) + text.toByteArray()

        private fun BigInteger.toFixedBytes(size: Int): ByteArray {
            val raw = toByteArray().takeLast(size).toByteArray()
            return ByteArray(size - raw.size) + raw
        }

        fun ByteArray.b64(): String = Base64.getUrlEncoder().withoutPadding().encodeToString(this)
    }
}
