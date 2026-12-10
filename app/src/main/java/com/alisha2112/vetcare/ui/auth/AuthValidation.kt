package com.alisha2112.vetcare.ui.auth

import com.alisha2112.vetcare.data.auth.AuthError
import com.alisha2112.vetcare.data.auth.SessionState

const val MIN_USERNAME_LENGTH = 3
const val MIN_PASSWORD_LENGTH = 6
private const val MAX_FIELD_LENGTH = 100

private val EMAIL_REGEX = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]{2,}$")

data class LoginFieldErrors(
    val username: String? = null,
    val password: String? = null
) {
    val isValid: Boolean get() = username == null && password == null
}

/** Логін — після trim, пароль — без змін (пробіли не обрізаються). */
fun validateLogin(username: String, password: String): LoginFieldErrors =
    LoginFieldErrors(
        username = validateUsername(username),
        password = validatePassword(password)
    )

data class RegisterFieldErrors(
    val firstName: String? = null,
    val lastName: String? = null,
    val username: String? = null,
    val email: String? = null,
    val password: String? = null,
    val confirmPassword: String? = null
) {
    val isValid: Boolean
        get() = listOf(firstName, lastName, username, email, password, confirmPassword)
            .all { it == null }
}

fun validateRegistration(
    firstName: String,
    lastName: String,
    username: String,
    email: String,
    password: String,
    confirmPassword: String
): RegisterFieldErrors =
    RegisterFieldErrors(
        firstName = requiredText(firstName, "Введіть ім'я"),
        lastName = requiredText(lastName, "Введіть прізвище"),
        username = validateUsername(username),
        email = when {
            email.isBlank() -> "Введіть email"
            !EMAIL_REGEX.matches(email.trim()) -> "Некоректний формат email"
            else -> null
        },
        password = validatePassword(password),
        confirmPassword = when {
            confirmPassword.isEmpty() -> "Підтвердьте пароль"
            confirmPassword != password -> "Паролі не збігаються"
            else -> null
        }
    )

private fun validateUsername(username: String): String? {
    val trimmed = username.trim()
    return when {
        trimmed.isEmpty() -> "Введіть логін"
        trimmed.length < MIN_USERNAME_LENGTH ->
            "Логін має містити щонайменше $MIN_USERNAME_LENGTH символи"
        trimmed.length > MAX_FIELD_LENGTH -> "Логін занадто довгий"
        else -> null
    }
}

private fun validatePassword(password: String): String? = when {
    password.isEmpty() -> "Введіть пароль"
    password.length < MIN_PASSWORD_LENGTH ->
        "Пароль має містити щонайменше $MIN_PASSWORD_LENGTH символів"
    password.length > MAX_FIELD_LENGTH -> "Пароль занадто довгий"
    else -> null
}

private fun requiredText(value: String, message: String): String? = when {
    value.isBlank() -> message
    value.trim().length > MAX_FIELD_LENGTH -> "Значення занадто довге"
    else -> null
}

/** Повідомлення для користувача українською. */
fun AuthError.toUserMessage(isLogin: Boolean = false): String = when (this) {
    AuthError.InvalidCredentials -> "Неправильний логін або пароль."
    is AuthError.Validation ->
        if (isLogin) "Сервер відхилив дані входу. Перевірте логін і пароль."
        else "Сервер відхилив дані. Перевірте заповнені поля."
    AuthError.Network -> "Немає з'єднання з сервером. Перевірте інтернет і спробуйте ще раз."
    is AuthError.Server -> "Сервер тимчасово недоступний. Спробуйте пізніше."
    AuthError.SessionExpired -> "Сесія завершилася. Увійдіть знову."
    AuthError.SecureStorage ->
        "Не вдалося безпечно зберегти дані сесії на пристрої. Спробуйте ще раз."
    AuthError.Unknown -> "Сталася невідома помилка. Спробуйте ще раз."
}

/** Пояснення, чому користувач бачить екран входу. */
fun SessionState.Unauthenticated.Reason.toUserMessage(): String? = when (this) {
    SessionState.Unauthenticated.Reason.NONE -> null
    SessionState.Unauthenticated.Reason.LOGGED_OUT -> "Ви вийшли з акаунта."
    SessionState.Unauthenticated.Reason.SESSION_EXPIRED ->
        "Сесія завершилася або стала недійсною. Увійдіть знову."
    SessionState.Unauthenticated.Reason.RESTORE_FAILED ->
        "Збережену сесію не вдалося безпечно відновити. Увійдіть знову."
    SessionState.Unauthenticated.Reason.STORAGE_UNAVAILABLE ->
        "Не вдалося прочитати збережену сесію. Можна повторити спробу або увійти знову."
    SessionState.Unauthenticated.Reason.CLEANUP_PENDING ->
        "Вихід не завершено: дані сесії на пристрої не вдалося очистити."
}
