package com.alisha2112.vetcare.ui.auth

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.alisha2112.vetcare.data.auth.AuthRepository
import com.alisha2112.vetcare.data.auth.SessionState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * ViewModel рівня Activity. Лише відображає стан SessionManager
 * (через AuthRepository) і запускає відновлення та вихід —
 * власного керування токенами не має.
 */
@HiltViewModel
class SessionViewModel @Inject constructor(
    private val authRepository: AuthRepository
) : ViewModel() {

    val state: StateFlow<SessionState> = authRepository.sessionState

    private val _logoutInProgress = MutableStateFlow(false)
    val logoutInProgress: StateFlow<Boolean> = _logoutInProgress.asStateFlow()

    init {
        // ViewModel переживає поворот екрана, тому відновлення
        // виконується один раз; SessionManager додатково це гарантує.
        viewModelScope.launch { authRepository.restoreSession() }
    }

    /** Повтор після тимчасової помилки читання сховища. */
    fun retryRestore() {
        viewModelScope.launch { authRepository.restoreSession() }
    }

    /**
     * Вихід або повтор незавершеного очищення. Результат відображається
     * через [state]: LOGGED_OUT при успіху, CLEANUP_PENDING при відмові сховища.
     */
    fun logout() {
        if (_logoutInProgress.value) return
        _logoutInProgress.value = true

        viewModelScope.launch {
            try {
                authRepository.logout()
            } finally {
                _logoutInProgress.value = false
            }
        }
    }
}
