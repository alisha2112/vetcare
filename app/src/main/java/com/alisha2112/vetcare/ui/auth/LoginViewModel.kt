package com.alisha2112.vetcare.ui.auth

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.alisha2112.vetcare.data.auth.AuthRepository
import com.alisha2112.vetcare.data.auth.AuthResult
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Пароль зберігається лише в пам'яті цієї ViewModel
 * (без SavedStateHandle) і очищається після входу та в onCleared.
 */
data class LoginUiState(
    val username: String = "",
    val password: String = "",
    val passwordVisible: Boolean = false,
    val rememberMe: Boolean = false,
    val isLoading: Boolean = false,
    val fieldErrors: LoginFieldErrors = LoginFieldErrors(),
    val errorMessage: String? = null
) {
    override fun toString(): String =
        "LoginUiState(username=$username, isLoading=$isLoading, rememberMe=$rememberMe)"
}

@HiltViewModel
class LoginViewModel @Inject constructor(
    private val authRepository: AuthRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(LoginUiState())
    val uiState: StateFlow<LoginUiState> = _uiState.asStateFlow()

    fun onUsernameChange(value: String) = _uiState.update {
        it.copy(username = value, fieldErrors = it.fieldErrors.copy(username = null), errorMessage = null)
    }

    fun onPasswordChange(value: String) = _uiState.update {
        it.copy(password = value, fieldErrors = it.fieldErrors.copy(password = null), errorMessage = null)
    }

    fun togglePasswordVisibility() = _uiState.update { it.copy(passwordVisible = !it.passwordVisible) }

    fun onRememberMeChange(value: Boolean) = _uiState.update { it.copy(rememberMe = value) }

    fun submit() {
        val current = _uiState.value
        if (current.isLoading) return

        val errors = validateLogin(current.username, current.password)
        if (!errors.isValid) {
            _uiState.update { it.copy(fieldErrors = errors, errorMessage = null) }
            return
        }

        _uiState.update { it.copy(isLoading = true, fieldErrors = LoginFieldErrors(), errorMessage = null) }

        viewModelScope.launch {
            when (val result = authRepository.login(
                username = current.username,
                password = current.password,
                rememberMe = current.rememberMe
            )) {
                // Навігацію виконує SessionState; тут лише прибираємо пароль.
                is AuthResult.Success -> _uiState.update {
                    it.copy(password = "", isLoading = false, passwordVisible = false)
                }

                is AuthResult.Failure -> _uiState.update {
                    it.copy(isLoading = false, errorMessage = result.error.toUserMessage(isLogin = true))
                }
            }
        }
    }

    override fun onCleared() {
        _uiState.update { it.copy(password = "") }
    }
}
