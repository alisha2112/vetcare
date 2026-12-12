package com.alisha2112.vetcare.ui.auth

import com.alisha2112.vetcare.data.auth.AuthError
import com.alisha2112.vetcare.data.auth.AuthResult
import com.alisha2112.vetcare.data.auth.SessionState
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class LoginAndRegisterViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val repository = FakeAuthRepository()

    // ---------- Валідація (методичка, 5.4) ----------

    @Test
    fun loginValidationRules() {
        assertEquals("Введіть логін", validateLogin("   ", "secret1").username)
        assertNotNull(validateLogin(" ab ", "secret1").username) // 2 символи після trim
        assertNull(validateLogin(" abc ", "secret1").username)
        assertNotNull(validateLogin("emily", "12345").password)
        assertTrue(validateLogin("emily", "  pa  ").isValid) // пробіли в паролі не обрізаються
    }

    @Test
    fun registrationValidationRules() {
        val ok = validateRegistration("Іван", "Петренко", "ivan", "ivan@vet.ua", "secret1", "secret1")
        assertTrue(ok.isValid)

        val bad = validateRegistration(" ", "", "iv", "ivan@vet", "123", "124")
        assertEquals("Введіть ім'я", bad.firstName)
        assertEquals("Введіть прізвище", bad.lastName)
        assertNotNull(bad.username)
        assertEquals("Некоректний формат email", bad.email)
        assertNotNull(bad.password)
        assertEquals("Паролі не збігаються", bad.confirmPassword)
    }

    @Test
    fun registrationRequiresAllFieldsAndMinimumPasswordLength() {
        // Порожня форма: кожне поле має власне повідомлення.
        val empty = validateRegistration("", "", "", "   ", "", "")
        assertFalse(empty.isValid)
        assertEquals("Введіть ім'я", empty.firstName)
        assertEquals("Введіть прізвище", empty.lastName)
        assertEquals("Введіть логін", empty.username)
        assertEquals("Введіть email", empty.email)
        assertEquals("Введіть пароль", empty.password)
        assertEquals("Підтвердьте пароль", empty.confirmPassword)

        // Короткий пароль (5 символів) відхиляється навіть при збігу підтвердження.
        val short = validateRegistration("Іван", "Петренко", "ivan", "ivan@vet.ua", "12345", "12345")
        assertEquals("Пароль має містити щонайменше 6 символів", short.password)
        assertNull(short.confirmPassword)
        assertFalse(short.isValid)
    }

    // ---------- LoginViewModel ----------

    @Test
    fun invalidLoginFormDoesNotCallApi() {
        val viewModel = LoginViewModel(repository)
        viewModel.onUsernameChange("ab")
        viewModel.onPasswordChange("123")

        viewModel.submit()

        assertTrue(repository.loginCalls.isEmpty())
        assertFalse(viewModel.uiState.value.fieldErrors.isValid)
        assertFalse(viewModel.uiState.value.isLoading)
    }

    @Test
    fun successfulLoginPassesRememberMeAndClearsPassword() {
        val viewModel = LoginViewModel(repository)
        viewModel.onUsernameChange("emily")
        viewModel.onPasswordChange(" emilyspass ")
        viewModel.onRememberMeChange(true)

        viewModel.submit()

        assertEquals(LoginCall("emily", " emilyspass ", rememberMe = true), repository.loginCalls.single())
        assertEquals("", viewModel.uiState.value.password)
        assertFalse(viewModel.uiState.value.isLoading)
        assertFalse(viewModel.uiState.value.toString().contains("emilyspass"))
    }

    @Test
    fun failedLoginShowsMessageWithoutSession() {
        repository.loginResult = AuthResult.Failure(AuthError.InvalidCredentials)
        val viewModel = LoginViewModel(repository)
        viewModel.onUsernameChange("emily")
        viewModel.onPasswordChange("wrongpass")

        viewModel.submit()

        assertEquals("Неправильний логін або пароль.", viewModel.uiState.value.errorMessage)
        assertEquals(SessionState.Restoring, repository.sessionState.value)

        repository.loginResult = AuthResult.Failure(AuthError.Network)
        viewModel.submit()
        assertTrue(viewModel.uiState.value.errorMessage!!.startsWith("Немає з'єднання"))
    }

    @Test
    fun repeatedSubmitDuringRequestIsIgnored() {
        repository.loginGate = CompletableDeferred()
        val viewModel = LoginViewModel(repository)
        viewModel.onUsernameChange("emily")
        viewModel.onPasswordChange("emilyspass")

        viewModel.submit()
        viewModel.submit()
        assertTrue(viewModel.uiState.value.isLoading)

        repository.loginGate!!.complete(Unit)

        assertEquals(1, repository.loginCalls.size)
        assertFalse(viewModel.uiState.value.isLoading)
    }

    // ---------- RegisterViewModel ----------

    @Test
    fun invalidRegistrationDoesNotCallApi() {
        val viewModel = RegisterViewModel(repository)
        viewModel.onFieldChange(RegisterField.EMAIL, "not-an-email")

        viewModel.submit()

        assertTrue(repository.registerCalls.isEmpty())
        assertFalse(viewModel.uiState.value.fieldErrors.isValid)
    }

    @Test
    fun demoRegistrationReturnsResultWithoutCreatingSession() {
        val viewModel = RegisterViewModel(repository)
        fillValidRegistration(viewModel)

        viewModel.submit()

        val state = viewModel.uiState.value
        assertEquals(209L, state.result?.serverId)
        assertEquals("", state.password)
        assertEquals("", state.confirmPassword)
        assertEquals("ivan", repository.registerCalls.single().username)
        assertTrue(repository.loginCalls.isEmpty())
        assertEquals(SessionState.Restoring, repository.sessionState.value)

        viewModel.submit() // після успіху повторний запит не надсилається
        assertEquals(1, repository.registerCalls.size)
    }

    @Test
    fun registrationServerErrorIsShown() {
        repository.registerResult = AuthResult.Failure(AuthError.Server(503))
        val viewModel = RegisterViewModel(repository)
        fillValidRegistration(viewModel)

        viewModel.submit()

        assertNull(viewModel.uiState.value.result)
        assertEquals(
            "Сервер тимчасово недоступний. Спробуйте пізніше.",
            viewModel.uiState.value.errorMessage
        )
    }

    private fun fillValidRegistration(viewModel: RegisterViewModel) {
        viewModel.onFieldChange(RegisterField.FIRST_NAME, "Іван")
        viewModel.onFieldChange(RegisterField.LAST_NAME, "Петренко")
        viewModel.onFieldChange(RegisterField.USERNAME, " ivan ")
        viewModel.onFieldChange(RegisterField.EMAIL, "ivan@vet.ua")
        viewModel.onFieldChange(RegisterField.PASSWORD, "secret1")
        viewModel.onFieldChange(RegisterField.CONFIRM_PASSWORD, "secret1")
    }
}
