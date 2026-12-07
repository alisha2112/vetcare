package com.alisha2112.vetcare.data.auth

import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Єдине джерело істини про поточну сесію.
 *
 * Синхронізація:
 * - [lock] — короткі критичні секції над станом у пам'яті, без I/O;
 *   саме його читає мережевий шар (AuthInterceptor, Authenticator).
 * - [persistMutex] — усі записи в постійне сховище. Кожна операція,
 *   яка зберігає сесію, перед записом перевіряє, що сесія з цим loginId
 *   досі активна. Тому застарілий refresh не відновить сесію після
 *   logout і не перезапише сесію іншого користувача.
 *
 * Сесія в пам'яті живе в singleton, тож поворот екрана чи згортання
 * її не завершують, а після завершення процесу незапам'ятована сесія зникає.
 */
@Singleton
class SessionManager @Inject constructor(
    private val storage: SessionStorage
) {

    private val lock = Any()
    private val persistMutex = Mutex()

    private var active: StoredSession? = null // guarded by lock

    private val _state = MutableStateFlow<SessionState>(SessionState.Restoring)
    val state: StateFlow<SessionState> = _state.asStateFlow()

    /** Відновлення запам'ятованої сесії під час старту. Мережу не використовує. */
    suspend fun restore() {
        persistMutex.withLock {
            if (_state.value != SessionState.Restoring) return

            when (val result = storage.read()) {
                is SessionReadResult.Restored -> publish(result.session)

                SessionReadResult.Empty ->
                    publishLoggedOut(SessionState.Unauthenticated.Reason.NONE)

                is SessionReadResult.Corrupted -> {
                    // Пошкоджену сесію не використовуємо й видаляємо;
                    // ключ Keystore при цьому не чіпаємо.
                    clearStorageQuietly()
                    publishLoggedOut(SessionState.Unauthenticated.Reason.RESTORE_FAILED)
                }

                // Тимчасова помилка читання: дані не видаляємо.
                is SessionReadResult.Unavailable ->
                    publishLoggedOut(SessionState.Unauthenticated.Reason.RESTORE_FAILED)
            }
        }
    }

    /**
     * Створює нову сесію з новим loginId. Спершу оновлюється сховище,
     * потім пам'ять: при помилці сховища сесія не створюється.
     *
     * @throws SessionStorageException
     */
    suspend fun startSession(
        user: UserProfile,
        tokens: AuthTokens,
        rememberMe: Boolean
    ): SessionState.Authenticated {
        val session = StoredSession(
            user = user,
            tokens = tokens,
            rememberMe = rememberMe,
            loginId = UUID.randomUUID().toString()
        )

        persistMutex.withLock {
            if (rememberMe) {
                storage.save(session)
            } else {
                // Попередня запам'ятована сесія не повинна відновитися.
                storage.clear()
            }
            publish(session)
        }

        return session.toPublicState()
    }

    /**
     * Завершує сесію. Пам'ять очищається завжди. Сховище інвалідується
     * стійко (DataStore, а за його відмови — ключ сесії).
     * Повертає false лише якщо обидва механізми не спрацювали: тоді
     * logout не вважається успішним і його можна повторити.
     */
    suspend fun logout(): Boolean =
        persistMutex.withLock {
            publishLoggedOut(SessionState.Unauthenticated.Reason.LOGGED_OUT)
            clearStorageQuietly()
        }

    /** Поточні дані для підпису запиту. Без I/O. */
    fun snapshot(): AuthSnapshot? = synchronized(lock) { active?.toSnapshot() }

    fun refreshTokenFor(loginId: String): String? = synchronized(lock) {
        active?.takeIf { it.loginId == loginId }?.tokens?.refreshToken
    }

    /**
     * Атомарно замінює пару токенів лише для сесії [loginId].
     * Повертає null, якщо сесія вже неактуальна (logout або інший вхід).
     */
    suspend fun updateTokens(loginId: String, tokens: AuthTokens): AuthSnapshot? {
        val updated = synchronized(lock) {
            val current = active
            if (current == null || current.loginId != loginId) {
                null
            } else {
                current.copy(tokens = tokens).also { active = it }
            }
        } ?: return null

        if (updated.rememberMe) persistIfCurrent(loginId)

        return updated.toSnapshot()
    }

    /** Оновлює профіль, якщо сесія [loginId] досі активна і це той самий користувач. */
    suspend fun updateProfile(loginId: String, user: UserProfile): Boolean {
        val updated = synchronized(lock) {
            val current = active
            if (current == null || current.loginId != loginId || current.userId != user.id) {
                null
            } else {
                current.copy(user = user).also {
                    active = it
                    _state.value = it.toPublicState()
                }
            }
        } ?: return false

        if (updated.rememberMe) persistIfCurrent(loginId)
        return true
    }

    /**
     * Завершує лише сесію [loginId] (підтверджено недійсний refresh token).
     * Сесію іншого входу не зачіпає.
     */
    suspend fun expireSession(loginId: String): Boolean {
        val expired = synchronized(lock) {
            if (active?.loginId == loginId) {
                active = null
                _state.value = SessionState.Unauthenticated(
                    SessionState.Unauthenticated.Reason.SESSION_EXPIRED
                )
                true
            } else {
                false
            }
        }

        if (!expired) return false

        persistMutex.withLock {
            // Якщо тим часом відбувся новий вхід, його запис уже замінив
            // або очистив сховище — не видаляємо чужу сесію.
            if (synchronized(lock) { active } == null) clearStorageQuietly()
        }
        return true
    }

    private suspend fun persistIfCurrent(loginId: String) {
        persistMutex.withLock {
            val current = synchronized(lock) { active }
            if (current != null && current.loginId == loginId && current.rememberMe) {
                try {
                    storage.save(current)
                } catch (_: SessionStorageException) {
                    // Сесія в пам'яті вже оновлена. Збережена копія застаріла:
                    // при наступному відновленні знадобиться refresh або новий вхід.
                }
            }
        }
    }

    private suspend fun clearStorageQuietly(): Boolean =
        try {
            storage.clear()
            true
        } catch (_: SessionStorageException) {
            false
        }

    private fun publish(session: StoredSession) = synchronized(lock) {
        active = session
        _state.value = session.toPublicState()
    }

    private fun publishLoggedOut(reason: SessionState.Unauthenticated.Reason) =
        synchronized(lock) {
            active = null
            _state.value = SessionState.Unauthenticated(reason)
        }

    private fun StoredSession.toPublicState() =
        SessionState.Authenticated(user = user, loginId = loginId, rememberMe = rememberMe)

    private fun StoredSession.toSnapshot() =
        AuthSnapshot(loginId = loginId, userId = userId, accessToken = tokens.accessToken)
}
