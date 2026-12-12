package com.alisha2112.vetcare.ui.auth

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.alisha2112.vetcare.data.auth.AuthRepository
import com.alisha2112.vetcare.data.auth.AuthResult
import com.alisha2112.vetcare.data.auth.DemoRegistration
import com.alisha2112.vetcare.data.auth.RegistrationRequest
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class RegisterUiState(
    val firstName: String = "",
    val lastName: String = "",
    val username: String = "",
    val email: String = "",
    val password: String = "",
    val confirmPassword: String = "",
    val passwordVisible: Boolean = false,
    val isLoading: Boolean = false,
    val fieldErrors: RegisterFieldErrors = RegisterFieldErrors(),
    val errorMessage: String? = null,
    /** Результат демонстраційного запиту; сесія при цьому не створюється. */
    val result: DemoRegistration? = null
) {
    override fun toString(): String =
        "RegisterUiState(username=$username, isLoading=$isLoading, result=$result)"
}

enum class RegisterField { FIRST_NAME, LAST_NAME, USERNAME, EMAIL, PASSWORD, CONFIRM_PASSWORD }

@HiltViewModel
class RegisterViewModel @Inject constructor(
    private val authRepository: AuthRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(RegisterUiState())
    val uiState: StateFlow<RegisterUiState> = _uiState.asStateFlow()

    fun onFieldChange(field: RegisterField, value: String) = _uiState.update {
        val errors = it.fieldErrors
        when (field) {
            RegisterField.FIRST_NAME -> it.copy(firstName = value, fieldErrors = errors.copy(firstName = null))
            RegisterField.LAST_NAME -> it.copy(lastName = value, fieldErrors = errors.copy(lastName = null))
            RegisterField.USERNAME -> it.copy(username = value, fieldErrors = errors.copy(username = null))
            RegisterField.EMAIL -> it.copy(email = value, fieldErrors = errors.copy(email = null))
            RegisterField.PASSWORD -> it.copy(password = value, fieldErrors = errors.copy(password = null))
            RegisterField.CONFIRM_PASSWORD ->
                it.copy(confirmPassword = value, fieldErrors = errors.copy(confirmPassword = null))
        }.copy(errorMessage = null)
    }

    fun togglePasswordVisibility() = _uiState.update { it.copy(passwordVisible = !it.passwordVisible) }

    fun submit() {
        val s = _uiState.value
        if (s.isLoading || s.result != null) return

        val errors = validateRegistration(
            s.firstName, s.lastName, s.username, s.email, s.password, s.confirmPassword
        )
        if (!errors.isValid) {
            _uiState.update { it.copy(fieldErrors = errors, errorMessage = null) }
            return
        }

        _uiState.update { it.copy(isLoading = true, fieldErrors = RegisterFieldErrors(), errorMessage = null) }

        viewModelScope.launch {
            val result = authRepository.register(
                RegistrationRequest(
                    firstName = s.firstName.trim(),
                    lastName = s.lastName.trim(),
                    username = s.username.trim(),
                    email = s.email.trim(),
                    password = s.password
                )
            )

            when (result) {
                is AuthResult.Success -> _uiState.update {
                    it.copy(
                        isLoading = false,
                        result = result.value,
                        password = "",
                        confirmPassword = "",
                        passwordVisible = false
                    )
                }

                is AuthResult.Failure -> _uiState.update {
                    it.copy(isLoading = false, errorMessage = result.error.toUserMessage())
                }
            }
        }
    }

    override fun onCleared() {
        _uiState.update { it.copy(password = "", confirmPassword = "") }
    }
}
