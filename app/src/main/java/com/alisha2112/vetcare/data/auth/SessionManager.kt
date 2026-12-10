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
 * - [operations] — локальні операції з даними акаунта виконуються під
 *   орендою loginId; будь-який перехід, що завершує чи замінює сесію,
 *   спершу закриває прийом операцій і дочікується розпочатих, а вже
 *   потім публікує новий стан. Порядок захоплення: operations → lock
 *   (ніколи навпаки); усередині оренди SessionManager і мережа не викликаються.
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

    private val operations = SessionOperationGate()

    /** loginId сесії, відновленої зі сховища (а не створеної входом з паролем). Guarded by lock. */
    private var restoredLoginId: String? = null

    /** Збережену копію завершеної сесії не вдалося інвалідувати. Guarded by persistMutex. */
    private var cleanupPending = false

    private val _state = MutableStateFlow<SessionState>(SessionState.Restoring)
    val state: StateFlow<SessionState> = _state.asStateFlow()

    /**
     * Відновлення запам'ятованої сесії під час старту. Мережу не використовує.
     * Повторний виклик дозволений лише після тимчасової помилки читання.
     */
    suspend fun restore() {
        persistMutex.withLock {
            val current = _state.value
            val retryAfterReadError = current is SessionState.Unauthenticated &&
                current.reason == SessionState.Unauthenticated.Reason.STORAGE_UNAVAILABLE
            if (current != SessionState.Restoring && !retryAfterReadError) return
            if (retryAfterReadError) _state.value = SessionState.Restoring

            when (val result = storage.read()) {
                is SessionReadResult.Restored -> {
                    synchronized(lock) { restoredLoginId = result.session.loginId }
                    publish(result.session)
                }

                SessionReadResult.Empty ->
                    publishLoggedOut(SessionState.Unauthenticated.Reason.NONE)

                is SessionReadResult.Corrupted ->
                    // Пошкоджену сесію не використовуємо й видаляємо.
                    finishLoggedOut(SessionState.Unauthenticated.Reason.RESTORE_FAILED)

                // Тимчасова помилка читання: дані не видаляємо, можна повторити.
                is SessionReadResult.Unavailable ->
                    publishLoggedOut(SessionState.Unauthenticated.Reason.STORAGE_UNAVAILABLE)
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
            if (cleanupPending) {
                // Новий вхід заборонено, доки стара сесія не інвалідована.
                throw SessionStorageException(IllegalStateException("Session cleanup pending"))
            }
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
            finishLoggedOut(SessionState.Unauthenticated.Reason.LOGGED_OUT)
        }

    /**
     * Очищає пам'ять та інвалідує сховище. За повної відмови сховища
     * переходить у CLEANUP_PENDING і блокує новий вхід. Викликати під persistMutex.
     */
    private suspend fun finishLoggedOut(reason: SessionState.Unauthenticated.Reason): Boolean {
        publishLoggedOut(reason)
        val cleared = clearStorageQuietly()
        cleanupPending = !cleared
        if (!cleared) publishLoggedOut(SessionState.Unauthenticated.Reason.CLEANUP_PENDING)
        return cleared
    }

    /**
     * Виконує локальну операцію в межах сесії [loginId] користувача [userId].
     * Logout/зміна акаунта не завершаться, доки [block] не закінчиться;
     * якщо сесія вже завершується — [StaleSessionException].
     */
    suspend fun <T> withSessionLease(
        loginId: String,
        userId: Long,
        block: suspend () -> T
    ): T = operations.withLease(
        loginId = loginId,
        precondition = { synchronized(lock) { active?.loginId == loginId && active?.userId == userId } },
        block = block
    )

    /**
     * true, якщо сесію [loginId] відновлено із запам'ятованого сховища
     * (вхід без пароля в цьому процесі) — для захисту інтерфейсу біометрією.
     */
    fun isRestoredSession(loginId: String): Boolean =
        synchronized(lock) { restoredLoginId == loginId }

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
        if (synchronized(lock) { active?.loginId } != loginId) return false
        // Нові операції цієї сесії відхиляються, розпочаті — завершуються.
        operations.closeIf(loginId)
        operations.awaitDrained()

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
            if (synchronized(lock) { active } == null) {
                finishLoggedOut(SessionState.Unauthenticated.Reason.SESSION_EXPIRED)
            }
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

    private suspend fun publish(session: StoredSession) {
        drainOperations()
        synchronized(lock) {
            active = session
            _state.value = session.toPublicState()
        }
        operations.open(session.loginId)
    }

    private suspend fun publishLoggedOut(reason: SessionState.Unauthenticated.Reason) {
        drainOperations()
        synchronized(lock) {
            active = null
            _state.value = SessionState.Unauthenticated(reason)
        }
    }

    private suspend fun drainOperations() {
        operations.close()
        operations.awaitDrained()
    }

    private fun StoredSession.toPublicState() =
        SessionState.Authenticated(user = user, loginId = loginId, rememberMe = rememberMe)

    private fun StoredSession.toSnapshot() =
        AuthSnapshot(loginId = loginId, userId = userId, accessToken = tokens.accessToken)
}
