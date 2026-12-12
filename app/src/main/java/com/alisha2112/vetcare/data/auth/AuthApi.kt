package com.alisha2112.vetcare.data.auth

import kotlinx.serialization.Serializable
import retrofit2.Call
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST

/** API DummyJSON, що працює через клієнт з AuthInterceptor і TokenAuthenticator. */
interface AuthApi {

    @POST("auth/login")
    suspend fun login(@Body request: LoginRequest): LoginResponse

    /** Захищений запит: Bearer-токен додає AuthInterceptor. */
    @GET("auth/me")
    suspend fun me(): UserDto

    /** Демонстраційна реєстрація: DummyJSON не зберігає користувача. */
    @POST("users/add")
    suspend fun addUser(@Body request: AddUserRequest): AddUserResponse
}

/**
 * Оновлення токенів. Створюється лише на окремому клієнті без
 * AuthInterceptor і Authenticator, тому не може викликати їх рекурсивно.
 * Синхронний [Call], бо викликається з потоку OkHttp в Authenticator.
 */
interface TokenRefreshApi {

    @POST("auth/refresh")
    fun refresh(@Body request: RefreshRequest): Call<TokenPairDto>
}

// Значення без значень за замовчуванням: спільний Json має encodeDefaults = false.

@Serializable
data class LoginRequest(
    val username: String,
    val password: String,
    val expiresInMins: Int
) {
    override fun toString(): String = "LoginRequest(username=$username, password=***)"
}

@Serializable
data class LoginResponse(
    val id: Long,
    val username: String,
    val email: String? = null,
    val firstName: String? = null,
    val lastName: String? = null,
    val image: String? = null,
    val accessToken: String,
    val refreshToken: String
) {
    override fun toString(): String = "LoginResponse(id=$id, username=$username, tokens=***)"
}

@Serializable
data class RefreshRequest(
    val refreshToken: String,
    val expiresInMins: Int
) {
    override fun toString(): String = "RefreshRequest(***)"
}

@Serializable
data class TokenPairDto(
    val accessToken: String,
    val refreshToken: String
) {
    override fun toString(): String = "TokenPairDto(***)"
}

@Serializable
data class UserDto(
    val id: Long,
    val username: String,
    val email: String? = null,
    val firstName: String? = null,
    val lastName: String? = null,
    val image: String? = null
)

@Serializable
data class AddUserRequest(
    val firstName: String,
    val lastName: String,
    val username: String,
    val email: String,
    val password: String
) {
    override fun toString(): String =
        "AddUserRequest(username=$username, email=$email, password=***)"
}

@Serializable
data class AddUserResponse(
    val id: Long,
    val username: String? = null,
    val email: String? = null,
    val firstName: String? = null,
    val lastName: String? = null
)
