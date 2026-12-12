package com.alisha2112.vetcare.data.auth

import com.alisha2112.vetcare.BuildConfig
import java.io.IOException
import kotlinx.coroutines.runBlocking
import okhttp3.Authenticator
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route

object AuthConfig {
    /** Навчальний DummyJSON; задається в BuildConfig (debug/release). */
    val BASE_URL: String = BuildConfig.AUTH_BASE_URL
    const val TOKEN_LIFETIME_MINUTES = 30
}

/**
 * Визначає, яким запитам дозволено передавати токен:
 * лише той самий scheme/host/port, що й базова адреса DummyJSON
 * (у production — HTTPS), шлях `auth/…`, крім login і refresh.
 */
class AuthEndpointPolicy(private val baseUrl: HttpUrl) {

    private val basePath = baseUrl.encodedPath.let { if (it.endsWith("/")) it else "$it/" }
    private val publicPaths = setOf("${basePath}auth/login", "${basePath}auth/refresh")

    fun isProtected(url: HttpUrl): Boolean =
        url.scheme == baseUrl.scheme &&
            url.host == baseUrl.host &&
            url.port == baseUrl.port &&
            url.encodedPath.startsWith("${basePath}auth/") &&
            url.encodedPath !in publicPaths
}

/**
 * Додає `Authorization: Bearer` лише до захищених запитів і прикріплює
 * до запиту [AuthSnapshot], щоб Authenticator знав, з якою сесією
 * та яким токеном його надіслано.
 */
class AuthInterceptor(
    private val sessionManager: SessionManager,
    private val policy: AuthEndpointPolicy
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()

        if (!policy.isProtected(request.url)) {
            // Сторонні та публічні запити ніколи не несуть токен.
            return chain.proceed(request.newBuilder().removeHeader(AUTHORIZATION).build())
        }

        val snapshot = sessionManager.snapshot()
            ?: return chain.proceed(request.newBuilder().removeHeader(AUTHORIZATION).build())

        return chain.proceed(request.signedWith(snapshot))
    }
}

internal const val AUTHORIZATION = "Authorization"

internal fun Request.signedWith(snapshot: AuthSnapshot): Request =
    newBuilder()
        .header(AUTHORIZATION, "Bearer ${snapshot.accessToken}")
        .tag(AuthSnapshot::class.java, snapshot)
        .build()

/** Причина, з якої refresh не вдалося виконати без втрати сесії. */
class TokenRefreshException(
    val kind: Kind,
    val httpCode: Int? = null,
    cause: Throwable? = null
) : IOException("Token refresh failed: $kind ${httpCode ?: ""}".trim(), cause) {
    enum class Kind { NETWORK, SERVER }
}

sealed interface RefreshOutcome {
    data class Success(val tokens: AuthTokens) : RefreshOutcome
    data object InvalidToken : RefreshOutcome
    data class ServerError(val code: Int) : RefreshOutcome
    data class NetworkError(val cause: IOException) : RefreshOutcome
}

/** Синхронний виклик auth/refresh через окремий «голий» клієнт. */
class TokenRefresher(private val api: TokenRefreshApi) {

    fun refresh(refreshToken: String): RefreshOutcome =
        try {
            val response = api.refresh(
                RefreshRequest(refreshToken, AuthConfig.TOKEN_LIFETIME_MINUTES)
            ).execute()
            val body = response.body()

            when {
                response.isSuccessful &&
                    body != null &&
                    body.accessToken.isNotBlank() &&
                    body.refreshToken.isNotBlank() ->
                    RefreshOutcome.Success(AuthTokens(body.accessToken, body.refreshToken))

                response.code() in INVALID_TOKEN_CODES -> RefreshOutcome.InvalidToken

                // 5xx, 429, некоректне тіло тощо — тимчасова проблема сервера.
                else -> RefreshOutcome.ServerError(response.code())
            }
        } catch (exception: IOException) {
            RefreshOutcome.NetworkError(exception)
        } catch (exception: RuntimeException) {
            // Помилка розбору відповіді.
            RefreshOutcome.ServerError(200)
        }

    private companion object {
        val INVALID_TOKEN_CODES = setOf(400, 401, 403)
    }
}

/**
 * Оновлює access token після 401.
 *
 * - Не більше одного повтору на запит (`priorResponse`).
 * - [refreshLock] серіалізує refresh: паралельні 401 тієї самої сесії
 *   чекають і використовують уже оновлений токен.
 * - Запит повторюється лише для тієї самої сесії (loginId), тож запит
 *   користувача A ніколи не піде з токеном користувача B.
 * - Refresh іде окремим клієнтом без цього Authenticator — рекурсії немає.
 * - Під [refreshLock] береться лише persistMutex менеджера, а операції,
 *   що тримають persistMutex, ніколи не чекають на [refreshLock] чи OkHttp,
 *   тому взаємного блокування немає.
 */
class TokenAuthenticator(
    private val sessionManager: SessionManager,
    private val refresher: TokenRefresher,
    private val policy: AuthEndpointPolicy
) : Authenticator {

    private val refreshLock = Any()

    override fun authenticate(route: Route?, response: Response): Request? {
        val request = response.request

        if (!policy.isProtected(request.url)) return null
        val sentWith = request.tag(AuthSnapshot::class.java) ?: return null
        if (response.priorResponse != null) return null

        val fresh = synchronized(refreshLock) {
            val current = sessionManager.snapshot() ?: return null

            // Інша сесія або інший користувач — не повторюємо.
            if (current.loginId != sentWith.loginId) return null

            if (current.accessToken != sentWith.accessToken) {
                current // Інший потік уже оновив токен цієї сесії.
            } else {
                refreshLocked(current)
            }
        } ?: return null

        return request.signedWith(fresh)
    }

    private fun refreshLocked(current: AuthSnapshot): AuthSnapshot? {
        val refreshToken = sessionManager.refreshTokenFor(current.loginId) ?: return null

        return when (val outcome = refresher.refresh(refreshToken)) {
            is RefreshOutcome.Success -> runBlocking {
                sessionManager.updateTokens(current.loginId, outcome.tokens)
            }

            RefreshOutcome.InvalidToken -> {
                runBlocking { sessionManager.expireSession(current.loginId) }
                null
            }

            is RefreshOutcome.ServerError ->
                throw TokenRefreshException(TokenRefreshException.Kind.SERVER, outcome.code)

            is RefreshOutcome.NetworkError ->
                throw TokenRefreshException(
                    TokenRefreshException.Kind.NETWORK,
                    cause = outcome.cause
                )
        }
    }
}
