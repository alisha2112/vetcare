package com.alisha2112.vetcare.data.auth

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.alisha2112.vetcare.di.SessionCipher
import com.alisha2112.vetcare.di.SessionDataStore
import com.alisha2112.vetcare.security.KeyInvalidator
import com.alisha2112.vetcare.security.TokenCipher
import com.alisha2112.vetcare.security.TokenCipherException
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

sealed interface SessionReadResult {
    data object Empty : SessionReadResult
    data class Restored(val session: StoredSession) : SessionReadResult

    /** Дані неможливо розшифрувати або розібрати — сесію треба відкинути. */
    data class Corrupted(val cause: Throwable) : SessionReadResult

    /** Тимчасова помилка читання файлу — дані не видаляємо. */
    data class Unavailable(val cause: IOException) : SessionReadResult
}

/** Помилка запису захищеного сховища. */
class SessionStorageException(cause: Throwable) :
    Exception("Secure session storage failure", cause)

/** Постійне сховище лише для запам'ятованої сесії. */
interface SessionStorage {
    suspend fun read(): SessionReadResult

    /** @throws SessionStorageException */
    suspend fun save(session: StoredSession)

    /** @throws SessionStorageException */
    suspend fun clear()
}

/**
 * Уся сесія (профіль, пара токенів, loginId) серіалізується в JSON
 * і зберігається одним зашифрованим значенням. Це робить
 * оновлення пари токенів атомарним, а відкриті токени не потрапляють у файл.
 */
@Singleton
class DataStoreSessionStorage @Inject constructor(
    @SessionDataStore private val dataStore: DataStore<Preferences>,
    @SessionCipher private val cipher: TokenCipher,
    @SessionCipher private val keyInvalidator: KeyInvalidator,
    private val json: Json
) : SessionStorage {

    override suspend fun read(): SessionReadResult = withContext(Dispatchers.IO) {
        val stored = try {
            dataStore.data.first()[SESSION_KEY]
        } catch (exception: IOException) {
            return@withContext SessionReadResult.Unavailable(exception)
        } ?: return@withContext SessionReadResult.Empty

        try {
            val session = json.decodeFromString(
                StoredSession.serializer(),
                cipher.decrypt(stored)
            )

            if (session.loginId.isBlank() || !session.rememberMe) {
                SessionReadResult.Corrupted(IllegalStateException("Invalid session"))
            } else {
                SessionReadResult.Restored(session)
            }
        } catch (exception: TokenCipherException) {
            SessionReadResult.Corrupted(exception)
        } catch (exception: SerializationException) {
            SessionReadResult.Corrupted(exception)
        } catch (exception: IllegalArgumentException) {
            SessionReadResult.Corrupted(exception)
        }
    }

    override suspend fun save(session: StoredSession) = withContext(Dispatchers.IO) {
        require(session.rememberMe) { "Only remembered sessions are persisted" }

        try {
            // Шифруємо до запису: при помилці шифру нічого не записується.
            val encrypted = cipher.encrypt(
                json.encodeToString(StoredSession.serializer(), session)
            )
            dataStore.edit { it[SESSION_KEY] = encrypted }
        } catch (exception: TokenCipherException) {
            throw SessionStorageException(exception)
        } catch (exception: IOException) {
            throw SessionStorageException(exception)
        }
        Unit
    }

    /**
     * Стійко інвалідує збережену сесію:
     * 1) видаляє запис із DataStore;
     * 2) якщо це не вдалося — видаляє ключ сесії в Keystore, після чого
     *    залишений на диску шифротекст неможливо розшифрувати і відновити.
     * Лише якщо обидва механізми не спрацювали, кидає [SessionStorageException].
     */
    override suspend fun clear() = withContext(Dispatchers.IO) {
        val dataStoreFailure = try {
            dataStore.edit { it.remove(SESSION_KEY) }
            return@withContext
        } catch (exception: IOException) {
            exception
        }

        try {
            keyInvalidator.invalidateKey()
        } catch (exception: Exception) {
            throw SessionStorageException(dataStoreFailure).apply { addSuppressed(exception) }
        }
    }

    private companion object {
        val SESSION_KEY = stringPreferencesKey("session_v1")
    }
}
