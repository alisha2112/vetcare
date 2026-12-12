package com.alisha2112.vetcare.security

import java.util.Base64
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Програмний AES-ключ для JVM-тестів замість AndroidKeyStore. */
class SoftwareKeyProvider(
    private var key: SecretKey? = newAesKey()
) : SecretKeyProvider, KeyInvalidator {

    var createCalls = 0
        private set

    /** Імітація відмови Keystore під час видалення ключа. */
    var failInvalidation = false

    override fun invalidateKey() {
        if (failInvalidation) throw java.security.KeyStoreException("Keystore unavailable")
        key = null
    }

    override fun getOrCreateKey(): SecretKey {
        createCalls++
        return key ?: newAesKey().also { key = it }
    }

    override fun existingKey(): SecretKey? = key

    companion object {
        fun newAesKey(): SecretKey =
            KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    }
}

class TokenCipherTest {

    private val keyProvider = SoftwareKeyProvider()
    private val cipher = AesGcmTokenCipher(keyProvider, "vetcare:test:v1")

    @Test
    fun roundTripPreservesCyrillicUnicodeAndEmptyText() {
        listOf(
            "",
            "Рекс: температура в нормі, апетит гарний",
            "Луна 🐾 ü 中文 \n\t \"лапки\"",
            "x".repeat(4_000)
        ).forEach { plain ->
            assertEquals(plain, cipher.decrypt(cipher.encrypt(plain)))
        }
    }

    @Test
    fun sameTextGivesDifferentCiphertextInVersionedFormat() {
        val first = cipher.encrypt("access-token")
        val second = cipher.encrypt("access-token")

        assertNotEquals(first, second)
        assertTrue(first.startsWith("v1:"))

        val payload = Base64.getDecoder().decode(first.removePrefix("v1:"))
        // IV (12) + шифротекст (12) + тег (16)
        assertEquals(12 + "access-token".length + 16, payload.size)

        val iv1 = payload.copyOfRange(0, 12)
        val iv2 = Base64.getDecoder().decode(second.removePrefix("v1:")).copyOfRange(0, 12)
        assertTrue(!iv1.contentEquals(iv2))
    }

    @Test
    fun malformedValuesAreRejectedAsInvalidFormat() {
        val shortPayload = Base64.getEncoder().encodeToString(ByteArray(20))

        listOf(
            "plain-text-token",
            "v2:" + cipher.encrypt("x").removePrefix("v1:"),
            "v1:@@not-base64@@",
            "v1:$shortPayload"
        ).forEach { value ->
            assertReason(TokenCipherException.Reason.INVALID_FORMAT) { cipher.decrypt(value) }
        }
    }

    @Test
    fun tamperedCiphertextFailsAuthentication() {
        val payload = Base64.getDecoder().decode(cipher.encrypt("secret").removePrefix("v1:"))
        payload[payload.size - 1] = (payload[payload.size - 1].toInt() xor 0x01).toByte()
        val tampered = "v1:" + Base64.getEncoder().encodeToString(payload)

        assertReason(TokenCipherException.Reason.AUTHENTICATION_FAILED) {
            cipher.decrypt(tampered)
        }
    }

    @Test
    fun wrongKeyFailsAuthentication() {
        val other = AesGcmTokenCipher(SoftwareKeyProvider(), "vetcare:test:v1")

        assertReason(TokenCipherException.Reason.AUTHENTICATION_FAILED) {
            other.decrypt(cipher.encrypt("secret"))
        }
    }

    @Test
    fun wrongAadFailsAuthentication() {
        val notesCipher = AesGcmTokenCipher(keyProvider, "vetcare:notes:v1")

        assertReason(TokenCipherException.Reason.AUTHENTICATION_FAILED) {
            notesCipher.decrypt(cipher.encrypt("secret"))
        }
    }

    @Test
    fun missingKeyOnDecryptIsReportedAndKeyIsNotRegenerated() {
        val encrypted = cipher.encrypt("secret")
        val emptyProvider = SoftwareKeyProvider(key = null)
        val lostKeyCipher = AesGcmTokenCipher(emptyProvider, "vetcare:test:v1")

        assertReason(TokenCipherException.Reason.KEY_UNAVAILABLE) {
            lostKeyCipher.decrypt(encrypted)
        }
        assertEquals(0, emptyProvider.createCalls)
        assertEquals(null, emptyProvider.existingKey())
    }

    @Test
    fun notesKeyProviderRefusesInvalidation() {
        // Перевірка спрацьовує до будь-якого звернення до Keystore.
        try {
            AndroidKeystoreKeyProvider("vetcare_notes_key").invalidateKey()
            fail("Ключ приміток не повинен видалятися")
        } catch (expected: IllegalStateException) {
        }
    }

    private fun assertReason(
        expected: TokenCipherException.Reason,
        block: () -> Unit
    ) {
        try {
            block()
            fail("Expected TokenCipherException($expected)")
        } catch (exception: TokenCipherException) {
            assertEquals(expected, exception.reason)
        }
    }
}
