package com.alisha2112.vetcare.security

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.security.KeyStore
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Перевірка реального AndroidKeyStore. Використовуються лише
 * тимчасові тестові aliases; production-ключі не зачіпаються.
 */
@RunWith(AndroidJUnit4::class)
class KeystoreTokenCipherTest {

    private val suffix = UUID.randomUUID().toString()
    private val sessionAlias = "vetcare_test_session_$suffix"
    private val notesAlias = "vetcare_test_notes_$suffix"

    private fun cipher(alias: String, aad: String = "vetcare:test:v1") =
        AesGcmTokenCipher(AndroidKeystoreKeyProvider(alias), aad)

    private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    @After
    fun deleteTestKeys() {
        val keyStore = keyStore()
        listOf(sessionAlias, notesAlias).forEach { alias ->
            if (keyStore.containsAlias(alias)) keyStore.deleteEntry(alias)
        }
    }

    @Test
    fun keystoreKeyEncryptsWithRandomIvAndSurvivesNewProviderInstance() {
        val plain = "Рекс 🐾 access-token"
        val first = cipher(sessionAlias).encrypt(plain)
        val second = cipher(sessionAlias).encrypt(plain)

        assertTrue(first.startsWith("v1:"))
        assertNotEquals(first, second)
        assertTrue(keyStore().containsAlias(sessionAlias))

        // Новий екземпляр провайдера знаходить той самий ключ у Keystore.
        assertEquals(plain, cipher(sessionAlias).decrypt(first))
        assertEquals("", cipher(sessionAlias).decrypt(cipher(sessionAlias).encrypt("")))
    }

    @Test
    fun differentAliasesAreIsolated() {
        val encrypted = cipher(sessionAlias).encrypt("secret")
        cipher(notesAlias).encrypt("init notes key")

        try {
            cipher(notesAlias).decrypt(encrypted)
            fail("Ключ приміток не повинен розшифровувати дані сесії")
        } catch (exception: TokenCipherException) {
            assertEquals(TokenCipherException.Reason.AUTHENTICATION_FAILED, exception.reason)
        }
    }

    @Test
    fun sessionKeyInvalidationKeepsNotesKeyWorking() {
        // Один екземпляр провайдера для шифру й інвалідації — як у CryptoModule.
        val sessionProvider = AndroidKeystoreKeyProvider(sessionAlias, allowInvalidation = true)
        val sessionCipher = AesGcmTokenCipher(sessionProvider, "vetcare:session:test")
        val notesCipher = AesGcmTokenCipher(
            AndroidKeystoreKeyProvider(notesAlias, allowInvalidation = false),
            "vetcare:notes:test"
        )

        val oldSession = sessionCipher.encrypt("old-session")
        val note = notesCipher.encrypt("Примітка: Рекс 🐾")

        sessionProvider.invalidateKey()

        assertFalse(keyStore().containsAlias(sessionAlias))
        try {
            sessionCipher.decrypt(oldSession)
            fail("Старий шифротекст не повинен розшифровуватися після інвалідації")
        } catch (exception: TokenCipherException) {
            assertEquals(TokenCipherException.Reason.KEY_UNAVAILABLE, exception.reason)
        }

        // Новий ключ створюється для нової сесії.
        val newSession = sessionCipher.encrypt("new-session")
        assertTrue(keyStore().containsAlias(sessionAlias))
        assertEquals("new-session", sessionCipher.decrypt(newSession))

        // Незалежний ключ приміток не зачеплено.
        assertTrue(keyStore().containsAlias(notesAlias))
        assertEquals("Примітка: Рекс 🐾", notesCipher.decrypt(note))
    }

    @Test
    fun missingKeyIsReportedWithoutCreatingNewKey() {
        val encrypted = cipher(sessionAlias).encrypt("secret")
        keyStore().deleteEntry(sessionAlias)

        try {
            cipher(sessionAlias).decrypt(encrypted)
            fail("Очікувалась помилка KEY_UNAVAILABLE")
        } catch (exception: TokenCipherException) {
            assertEquals(TokenCipherException.Reason.KEY_UNAVAILABLE, exception.reason)
        }

        assertFalse(keyStore().containsAlias(sessionAlias))
    }
}
