package id.nearyou.app.admin.accountsecurity

import id.nearyou.app.admin.accountsecurity.SoftwarePasskey.Companion.b64
import id.nearyou.app.admin.auth.AesGcmCipher
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.UUID

class PasskeyCeremoniesTest : StringSpec({
    val ceremonies = PasskeyCeremonies(RelyingParty(SoftwarePasskey.ORIGIN, SoftwarePasskey.RP_ID))
    val adminId = UUID.randomUUID()

    fun register(
        passkey: SoftwarePasskey,
        synced: Boolean = false,
    ): StoredPasskey {
        val challenge = PasskeyCeremonies.newChallenge()
        val stored = ceremonies.verifyRegistration(passkey.registrationJson(challenge, synced = synced), challenge).shouldNotBeNull()
        stored.credentialId.b64() shouldBe passkey.credentialId.b64()
        return StoredPasskey(stored.credentialId, stored.publicKey, stored.signCount)
    }

    "creation options carry the relying party, the user and the required parameters" {
        val challenge = PasskeyCeremonies.newChallenge()
        val existing = byteArrayOf(1, 2, 3)
        val json = ceremonies.creationOptionsJson(adminId, "a@nearyou.id", "A \"quoted\"", challenge, listOf(existing))
        val options = Json.parseToJsonElement(json).jsonObject
        options["challenge"]!!.jsonPrimitive.content shouldBe challenge.b64()
        options["rp"]!!.jsonObject["id"]!!.jsonPrimitive.content shouldBe SoftwarePasskey.RP_ID
        options["user"]!!.jsonObject["id"]!!.jsonPrimitive.content shouldBe AesGcmCipher.adminUuidAsBytes(adminId).b64()
        options["user"]!!.jsonObject["displayName"]!!.jsonPrimitive.content shouldBe "A \"quoted\""
        options["pubKeyCredParams"]!!.jsonArray.map { it.jsonObject["alg"]!!.jsonPrimitive.content } shouldBe listOf("-7", "-257")
        options["attestation"]!!.jsonPrimitive.content shouldBe "none"
        options["authenticatorSelection"]!!.jsonObject["userVerification"]!!.jsonPrimitive.content shouldBe "required"
        options["excludeCredentials"]!!.jsonArray.single().jsonObject["id"]!!.jsonPrimitive.content shouldBe existing.b64()
    }

    "a registered passkey signs in and its counter moves" {
        val passkey = SoftwarePasskey()
        val stored = register(passkey)
        val challenge = PasskeyCeremonies.newChallenge()
        val json = passkey.assertionJson(challenge, counter = 5, userHandle = AesGcmCipher.adminUuidAsBytes(adminId))
        ceremonies.credentialIdOf(json).shouldNotBeNull().b64() shouldBe passkey.credentialId.b64()
        ceremonies.verifyAssertion(json, challenge, adminId, stored) shouldBe 5L
    }

    "a synced passkey with a counter that stays 0 signs in twice" {
        val passkey = SoftwarePasskey()
        val stored = register(passkey, synced = true)
        repeat(2) {
            val challenge = PasskeyCeremonies.newChallenge()
            ceremonies.verifyAssertion(passkey.assertionJson(challenge, synced = true, counter = 0), challenge, adminId, stored) shouldBe 0L
        }
    }

    "an RS256 passkey registers and signs in; an algorithm that was not offered is refused" {
        val rsa = SoftwarePasskey(algorithm = SoftwarePasskey.Algorithm.RS256)
        val stored = register(rsa)
        val challenge = PasskeyCeremonies.newChallenge()
        ceremonies.verifyAssertion(rsa.assertionJson(challenge), challenge, adminId, stored) shouldBe 1L

        val unoffered = SoftwarePasskey(algorithm = SoftwarePasskey.Algorithm.ES384)
        ceremonies.verifyRegistration(unoffered.registrationJson(challenge), challenge).shouldBeNull()
    }

    "a registration for another origin, RP ID or challenge, or without user verification, is refused" {
        val challenge = PasskeyCeremonies.newChallenge()
        val passkey = SoftwarePasskey()
        // The control: the same call with nothing wrong verifies.
        ceremonies.verifyRegistration(passkey.registrationJson(challenge), challenge).shouldNotBeNull()
        mapOf(
            "origin" to passkey.registrationJson(challenge, origin = "https://evil.example"),
            "rpId" to passkey.registrationJson(challenge, rpId = "evil.example"),
            "challenge" to passkey.registrationJson(PasskeyCeremonies.newChallenge()),
            "uv" to passkey.registrationJson(challenge, userVerified = false),
            "an assertion" to passkey.assertionJson(challenge),
        ).forEach { (name, json) -> withClue(name) { ceremonies.verifyRegistration(json, challenge).shouldBeNull() } }
    }

    "a forged, phished or replayed assertion is refused" {
        val passkey = SoftwarePasskey()
        val stored = register(passkey)
        val challenge = PasskeyCeremonies.newChallenge()
        val tenUses = StoredPasskey(stored.credentialId, stored.publicKey, signCount = 10)
        // The control: the same call with nothing wrong verifies.
        ceremonies.verifyAssertion(passkey.assertionJson(challenge, counter = 11), challenge, adminId, tenUses) shouldBe 11L
        mapOf(
            "origin" to passkey.assertionJson(challenge, counter = 11, origin = "https://evil.example"),
            "rpId" to passkey.assertionJson(challenge, counter = 11, rpId = "evil.example"),
            "challenge" to passkey.assertionJson(PasskeyCeremonies.newChallenge(), counter = 11),
            "uv" to passkey.assertionJson(challenge, counter = 11, userVerified = false),
            "signature" to passkey.assertionJson(challenge, counter = 11, breakSignature = true),
            "type" to passkey.assertionJson(challenge, counter = 11, type = "webauthn.create"),
            "user handle" to passkey.assertionJson(challenge, counter = 11, userHandle = AesGcmCipher.adminUuidAsBytes(UUID.randomUUID())),
            "counter equal" to passkey.assertionJson(challenge, counter = 10),
            "counter lower" to passkey.assertionJson(challenge, counter = 9),
            "counter back to 0" to passkey.assertionJson(challenge, counter = 0),
            "another key" to SoftwarePasskey(passkey.credentialId).assertionJson(challenge, counter = 11),
            "another credential" to SoftwarePasskey().assertionJson(challenge, counter = 11),
        ).forEach { (name, json) -> withClue(name) { ceremonies.verifyAssertion(json, challenge, adminId, tenUses).shouldBeNull() } }
    }

    "hostile JSON is refused, never thrown" {
        val stored = register(SoftwarePasskey())
        val challenge = PasskeyCeremonies.newChallenge()
        listOf(
            "",
            "null",
            "[]",
            "{}",
            "not json",
            """{"id":"AA","rawId":"AA","type":"public-key"}""",
            """{"id":"AA","rawId":"AA","type":"public-key","response":{}}""",
            """{"id":"AA","rawId":"AA","type":"public-key","response":{"clientDataJSON":"!","authenticatorData":"AA","signature":"AA"}}""",
        ).forEach { json ->
            withClue(json) {
                ceremonies.verifyRegistration(json, challenge).shouldBeNull()
                ceremonies.verifyAssertion(json, challenge, adminId, stored).shouldBeNull()
            }
        }
        ceremonies.credentialIdOf("not json").shouldBeNull()
        ceremonies.credentialIdOf("{}").shouldBeNull()
    }
})
