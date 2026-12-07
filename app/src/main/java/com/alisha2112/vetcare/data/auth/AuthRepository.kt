package com.alisha2112.vetcare.data.auth

import com.alisha2112.vetcare.security.TokenCipherException
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.SerializationException
import retrofit2.HttpException

sealed interface AuthError {
    data object InvalidCredentials : AuthError
    data class Validation(val code: Int? = null) : AuthError
    data object Network : AuthError
    data class Server(val code: Int? = null) : AuthError
    data object SessionExpired : AuthError
    data object SecureStorage : AuthError
    data object Unknown : AuthError
}

sealed interface AuthResult<out T> {
    data class Success<T>(val value: T) : AuthResult<T>
    data class Failure(val error: AuthError) : AuthResult<Nothing>
}

data class RegistrationRequest(
    val firstName: String,
    val lastName: String,
    val username: String,
    val email: String,
    val password: String
) {
    override fun toString(): String =
        "RegistrationRequest(username=$username, email=$email, password=***)"
}

/**
 * Результат демонстраційного запиту users/add. DummyJSON не зберігає
 * користувача, тому увійти цим акаунтом на сервер неможливо.
 */
data class DemoRegistration(
    val serverId: Long,
    val username: String,
    val email: String
)

interface AuthRepository {
    val sessionState: StateFlow<SessionState>

    suspend fun restoreSession()

    suspend fun login(
        username: String,
        password: String,
        rememberMe: Boolean
    ): AuthResult<UserProfile>

    /** Не створює сесію і не авторизує нового користувача. */
    suspend fun register(request: RegistrationRequest): AuthResult<DemoRegistration>

    suspend fun fetchProfile(): AuthResult<UserProfile>

    /** Пам'ять очищається завжди; Failure лише якщо не вдалося очистити сховище. */
    suspend fun logout(): AuthResult<Unit>
}

@Singleton
class DummyJsonAuthRepository @Inject constructor(
    private val api: AuthApi,
    private val sessionManager: SessionManager
) : AuthRepository {

    override val sessionState: StateFlow<SessionState> = sessionManager.state

    override suspend fun restoreSession() = sessionManager.restore()

    override suspend fun login(
        username: String,
        password: String,
        rememberMe: Boolean
    ): AuthResult<UserProfile> {
        val normalizedUsername = username.trim()
        if (normalizedUsername.isEmpty() || password.isEmpty()) {
            return AuthResult.Failure(AuthError.Validation())
        }

        return execute(isLogin = true) {
            val response = api.login(
                LoginRequest(
                    username = normalizedUsername,
                    password = password,
                    expiresInMins = AuthConfig.TOKEN_LIFETIME_MINUTES
                )
            )

            if (response.accessToken.isBlank() || response.refreshToken.isBlank()) {
                throw SerializationException("Missing tokens")
            }

            val profile = response.toProfile()
            sessionManager.startSession(
                user = profile,
                tokens = AuthTokens(response.accessToken, response.refreshToken),
                rememberMe = rememberMe
            )
            profile
        }
    }

    override suspend fun register(
        request: RegistrationRequest
    ): AuthResult<DemoRegistration> {
        val fields = listOf(
            request.firstName, request.lastName, request.username, request.email
        )
        if (fields.any { it.isBlank() } || request.password.isEmpty()) {
            return AuthResult.Failure(AuthError.Validation())
        }

        return execute(isLogin = false) {
            val response = api.addUser(
                AddUserRequest(
                    firstName = request.firstName.trim(),
                    lastName = request.lastName.trim(),
                    username = request.username.trim(),
                    email = request.email.trim(),
                    password = request.password
                )
            )

            DemoRegistration(
                serverId = response.id,
                username = response.username ?: request.username.trim(),
                email = response.email ?: request.email.trim()
            )
        }
    }

    override suspend fun fetchProfile(): AuthResult<UserProfile> {
        val session = sessionManager.snapshot()
            ?: return AuthResult.Failure(AuthError.SessionExpired)

        return execute(isLogin = false) {
            val profile = api.me().toProfile()

            // Профіль зберігається лише для тієї ж сесії та того ж користувача.
            if (!sessionManager.updateProfile(session.loginId, profile)) {
                return AuthResult.Failure(AuthError.SessionExpired)
            }
            profile
        }
    }

    override suspend fun logout(): AuthResult<Unit> =
        if (sessionManager.logout()) {
            AuthResult.Success(Unit)
        } else {
            AuthResult.Failure(AuthError.SecureStorage)
        }

    private inline fun <T> execute(isLogin: Boolean, block: () -> T): AuthResult<T> =
        try {
            AuthResult.Success(block())
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: Exception) {
            AuthResult.Failure(exception.toAuthError(isLogin))
        }

    private fun Exception.toAuthError(isLogin: Boolean): AuthError = when (this) {
        is TokenRefreshException -> when (kind) {
            TokenRefreshException.Kind.NETWORK -> AuthError.Network
            TokenRefreshException.Kind.SERVER -> AuthError.Server(httpCode)
        }

        is HttpException -> when (val code = code()) {
            400, 401, 403 ->
                if (isLogin) AuthError.InvalidCredentials
                else if (code == 400) AuthError.Validation(code)
                else AuthError.SessionExpired

            in 402..499 -> AuthError.Validation(code)
            in 500..599 -> AuthError.Server(code)
            else -> AuthError.Unknown
        }

        is IOException -> AuthError.Network
        is SessionStorageException, is TokenCipherException -> AuthError.SecureStorage
        is SerializationException -> AuthError.Server()
        else -> AuthError.Unknown
    }
}

private fun LoginResponse.toProfile() = UserProfile(
    id = id,
    username = username,
    firstName = firstName.orEmpty(),
    lastName = lastName.orEmpty(),
    email = email.orEmpty(),
    imageUrl = image
)

private fun UserDto.toProfile() = UserProfile(
    id = id,
    username = username,
    firstName = firstName.orEmpty(),
    lastName = lastName.orEmpty(),
    email = email.orEmpty(),
    imageUrl = image
)
