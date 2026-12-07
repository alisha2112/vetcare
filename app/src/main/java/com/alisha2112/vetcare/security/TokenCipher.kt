package com.alisha2112.vetcare.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Шифрування невеликих рядків (токени, примітки).
 * Формат результату: `v1:` + Base64(IV ‖ ciphertext ‖ tag).
 */
interface TokenCipher {

    /** @throws TokenCipherException якщо ключ недоступний або шифрування неможливе. */
    fun encrypt(plainText: String): String

    /** @throws TokenCipherException при некоректному форматі, пошкодженні чи втраті ключа. */
    fun decrypt(storedValue: String): String
}

class TokenCipherException(
    val reason: Reason,
    cause: Throwable? = null
) : Exception("Token cipher failure: $reason", cause) {

    enum class Reason {
        /** Рядок не відповідає формату `v1:` + Base64. */
        INVALID_FORMAT,

        /** Перевірка GCM-тегу не пройшла: пошкоджені дані, інший ключ або AAD. */
        AUTHENTICATION_FAILED,

        /** Ключ відсутній або остаточно недійсний. */
        KEY_UNAVAILABLE,

        /** Інша криптографічна помилка платформи. */
        CRYPTO_FAILURE
    }
}

/**
 * Джерело AES-ключа. [existingKey] не створює новий ключ —
 * це гарантує, що розшифрування ніколи не перегенерує ключ.
 */
interface SecretKeyProvider {
    fun getOrCreateKey(): SecretKey
    fun existingKey(): SecretKey?
}

/**
 * Резервна інвалідація ключа: після видалення ключа всі шифротексти,
 * створені ним, стають непридатними. Надається лише для ключа сесії.
 */
fun interface KeyInvalidator {
    /** @throws Exception якщо ключ не вдалося видалити. */
    fun invalidateKey()
}

class AesGcmTokenCipher(
    private val keyProvider: SecretKeyProvider,
    associatedData: String
) : TokenCipher {

    private val aad = associatedData.toByteArray(Charsets.UTF_8)

    override fun encrypt(plainText: String): String {
        val key = obtainKey { keyProvider.getOrCreateKey() }

        val payload = runCrypto {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            // IV не передаємо: його випадково генерує сам Cipher
            // (AndroidKeyStore вимагає randomized encryption).
            cipher.init(Cipher.ENCRYPT_MODE, key)
            cipher.updateAAD(aad)
            val encrypted = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
            val iv = cipher.iv

            if (iv == null || iv.size != IV_LENGTH) {
                throw TokenCipherException(TokenCipherException.Reason.CRYPTO_FAILURE)
            }

            iv + encrypted
        }

        return PREFIX + Base64.getEncoder().encodeToString(payload)
    }

    override fun decrypt(storedValue: String): String {
        if (!storedValue.startsWith(PREFIX)) {
            throw TokenCipherException(TokenCipherException.Reason.INVALID_FORMAT)
        }

        val payload = try {
            Base64.getDecoder().decode(storedValue.substring(PREFIX.length))
        } catch (exception: IllegalArgumentException) {
            throw TokenCipherException(TokenCipherException.Reason.INVALID_FORMAT, exception)
        }

        if (payload.size < IV_LENGTH + TAG_LENGTH_BYTES) {
            throw TokenCipherException(TokenCipherException.Reason.INVALID_FORMAT)
        }

        val key = obtainKey {
            keyProvider.existingKey()
                ?: throw TokenCipherException(TokenCipherException.Reason.KEY_UNAVAILABLE)
        }

        val decrypted = runCrypto {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                key,
                GCMParameterSpec(TAG_LENGTH_BITS, payload, 0, IV_LENGTH)
            )
            cipher.updateAAD(aad)
            cipher.doFinal(payload, IV_LENGTH, payload.size - IV_LENGTH)
        }

        return String(decrypted, Charsets.UTF_8)
    }

    private inline fun obtainKey(block: () -> SecretKey): SecretKey =
        try {
            block()
        } catch (exception: TokenCipherException) {
            throw exception
        } catch (exception: Exception) {
            throw TokenCipherException(TokenCipherException.Reason.KEY_UNAVAILABLE, exception)
        }

    private inline fun <T> runCrypto(block: () -> T): T =
        try {
            block()
        } catch (exception: TokenCipherException) {
            throw exception
        } catch (exception: AEADBadTagException) {
            throw TokenCipherException(TokenCipherException.Reason.AUTHENTICATION_FAILED, exception)
        } catch (exception: KeyPermanentlyInvalidatedException) {
            throw TokenCipherException(TokenCipherException.Reason.KEY_UNAVAILABLE, exception)
        } catch (exception: GeneralSecurityException) {
            throw TokenCipherException(TokenCipherException.Reason.CRYPTO_FAILURE, exception)
        } catch (exception: RuntimeException) {
            // Деякі провайдери загортають помилки Keystore у ProviderException.
            throw TokenCipherException(TokenCipherException.Reason.CRYPTO_FAILURE, exception)
        }

    companion object {
        const val PREFIX = "v1:"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_LENGTH = 12
        private const val TAG_LENGTH_BITS = 128
        private const val TAG_LENGTH_BYTES = TAG_LENGTH_BITS / 8
    }
}

/**
 * AES-256 ключ, згенерований і збережений в AndroidKeyStore.
 * Ключ не залежить від автентифікації користувача, тому
 * доступний і фоновим задачам.
 */
class AndroidKeystoreKeyProvider(
    private val alias: String,
    /** Лише ключ сесії може бути видалений; ключ приміток — ніколи. */
    private val allowInvalidation: Boolean = false
) : SecretKeyProvider, KeyInvalidator {

    override fun invalidateKey() {
        check(allowInvalidation) { "Invalidation is not allowed for this key" }

        synchronized(LOCK) {
            cachedKey = null
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (keyStore.containsAlias(alias)) keyStore.deleteEntry(alias)
        }
    }

    @Volatile
    private var cachedKey: SecretKey? = null

    override fun existingKey(): SecretKey? {
        cachedKey?.let { return it }

        synchronized(LOCK) {
            cachedKey?.let { return it }
            return loadKey()?.also { cachedKey = it }
        }
    }

    override fun getOrCreateKey(): SecretKey {
        cachedKey?.let { return it }

        synchronized(LOCK) {
            cachedKey?.let { return it }
            val key = loadKey() ?: generateKey()
            cachedKey = key
            return key
        }
    }

    private fun loadKey(): SecretKey? {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        return keyStore.getKey(alias, null) as? SecretKey
    }

    private fun generateKey(): SecretKey {
        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            ANDROID_KEYSTORE
        )

        generator.init(
            KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build()
        )

        return generator.generateKey()
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"

        // Спільний замок для всіх aliases: операції з Keystore рідкісні,
        // а спільний замок виключає гонки створення ключа між екземплярами.
        val LOCK = Any()
    }
}
