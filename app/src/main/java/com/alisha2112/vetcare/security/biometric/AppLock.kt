package com.alisha2112.vetcare.security.biometric

import android.content.Context
import android.os.Build
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import com.alisha2112.vetcare.data.auth.SessionManager
import com.alisha2112.vetcare.data.auth.SessionState
import com.alisha2112.vetcare.di.AccountPreferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

/** Перемикач біометричного захисту окремо за userId. */
@Singleton
class BiometricSettingsRepository @Inject constructor(
    @AccountPreferencesDataStore private val dataStore: DataStore<Preferences>
) {
    fun enabled(userId: Long): Flow<Boolean> =
        dataStore.data.map { it[key(userId)] ?: false }.distinctUntilChanged()

    suspend fun setEnabled(userId: Long, enabled: Boolean) {
        dataStore.edit { it[key(userId)] = enabled }
    }

    private fun key(userId: Long) = booleanPreferencesKey("biometric_lock_$userId")
}

sealed interface AppLockState {
    /** Налаштування ще читаються — захищений інтерфейс не показується. */
    data object Checking : AppLockState

    /** Доступ відкрито для [loginId] (null — немає активної сесії). */
    data class Unlocked(val loginId: String?) : AppLockState

    data class Locked(val loginId: String, val userId: Long) : AppLockState
}

/**
 * Захист інтерфейсу біометрією (або PIN/паролем пристрою).
 *
 * Блокується лише сесія, ВІДНОВЛЕНА зі сховища без пароля, якщо для її
 * userId увімкнено захист. Розблокування діє для цього loginId до
 * завершення процесу (поворот екрана не потребує повторної перевірки).
 * Ключі шифрування від біометрії не залежать: фонові задачі працюють.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class AppLockManager @Inject constructor(
    private val sessionManager: SessionManager,
    private val settings: BiometricSettingsRepository
) {
    private val unlocked = MutableStateFlow<Set<String>>(emptySet())

    val state: Flow<AppLockState> =
        combine(sessionManager.state, unlocked) { session, unlockedIds -> session to unlockedIds }
            .flatMapLatest { (session, unlockedIds) ->
                when {
                    session !is SessionState.Authenticated -> flowOf(AppLockState.Unlocked(null))
                    session.loginId in unlockedIds ||
                        !sessionManager.isRestoredSession(session.loginId) ->
                        flowOf(AppLockState.Unlocked(session.loginId))
                    // Рішення приймається один раз на сесію: увімкнення захисту
                    // у вже відкритому інтерфейсі не блокує його негайно.
                    else -> flow<AppLockState> {
                        if (settings.enabled(session.userId).first()) {
                            emit(AppLockState.Locked(session.loginId, session.userId))
                        } else {
                            unlocked.update { it + session.loginId }
                        }
                    }
                }
            }
            .distinctUntilChanged()

    /** Розблоковує лише сесію [loginId], якщо вона досі поточна. */
    fun unlock(loginId: String): Boolean {
        val current = sessionManager.state.value as? SessionState.Authenticated
        if (current?.loginId != loginId) return false
        unlocked.update { it + loginId }
        return true
    }
}

enum class BiometricAvailability {
    AVAILABLE,
    NOT_ENROLLED,
    NO_HARDWARE,
    UNAVAILABLE
}

/** Біометрія або (якщо підтримується) PIN/пароль пристрою. */
object DeviceAuthenticators {

    val allowed: Int
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            BIOMETRIC_STRONG or DEVICE_CREDENTIAL
        } else {
            // Android 8–10: STRONG + DEVICE_CREDENTIAL не підтримується разом.
            BIOMETRIC_WEAK or DEVICE_CREDENTIAL
        }

    fun availability(context: Context): BiometricAvailability =
        when (BiometricManager.from(context).canAuthenticate(allowed)) {
            BiometricManager.BIOMETRIC_SUCCESS -> BiometricAvailability.AVAILABLE
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> BiometricAvailability.NOT_ENROLLED
            BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE -> BiometricAvailability.NO_HARDWARE
            else -> BiometricAvailability.UNAVAILABLE
        }
}

/** Інжектований доступ до перевірки доступності (для ViewModel). */
class BiometricAvailabilityChecker @Inject constructor(
    @ApplicationContext private val context: Context
) {
    fun check(): BiometricAvailability = DeviceAuthenticators.availability(context)
}
