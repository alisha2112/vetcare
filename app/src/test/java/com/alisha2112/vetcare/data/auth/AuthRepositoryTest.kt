package com.alisha2112.vetcare.data.auth

import com.alisha2112.vetcare.di.NetworkModule
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.Authenticator
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Сховище в пам'яті: мережеві сценарії не залежать від DataStore. */
private class InMemorySessionStorage : SessionStorage {
    var stored: StoredSession? = null
    override suspend fun read(): SessionReadResult =
        stored?.let { SessionReadResult.Restored(it) } ?: SessionReadResult.Empty
    override suspend fun save(session: StoredSession) { stored = session }
    override suspend fun clear() { stored = null }
}

class AuthRepositoryTest {

    private lateinit var server: MockWebServer
    private lateinit var manager: SessionManager
    private lateinit var authClient: OkHttpClient
    private lateinit var authenticator: TokenAuthenticator
    private lateinit var repository: DummyJsonAuthRepository

    private val json = Json { ignoreUnknownKeys = true }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()

        val baseUrl = server.url("/")
        manager = SessionManager(InMemorySessionStorage())
        val policy = AuthEndpointPolicy(baseUrl)
        val refresher = TokenRefresher(
            NetworkModule.buildRetrofit(baseUrl, NetworkModule.provideRefreshOkHttpClient(), json)
                .create(TokenRefreshApi::class.java)
        )
        authenticator = TokenAuthenticator(manager, refresher, policy)
        authClient = NetworkModule.provideAuthOkHttpClient(manager, policy, refresher)
        repository = DummyJsonAuthRepository(
            NetworkModule.provideAuthApi(baseUrl, authClient, json),
            manager
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    // ---------- Вхід, профіль, реєстрація ----------

    @Test
    fun successfulLoginCreatesSessionWithoutSendingToken() = runTest {
        server.enqueue(ok(loginJson(id = 1, access = "a1", refresh = "r1")))

        val result = repository.login(" emily ", "secret-pass", rememberMe = false)

        assertEquals("emily", (result as AuthResult.Success).value.username)
        val state = repository.sessionState.value as SessionState.Authenticated
        assertEquals(1L, state.userId)

        val request = server.takeRequest()
        assertEquals("/auth/login", request.path)
        assertNull(request.getHeader("Authorization"))
        val body = request.body.readUtf8()
        assertTrue(body.contains("\"username\":\"emily\"") && body.contains("expiresInMins"))
    }

    @Test
    fun invalidCredentialsAndNetworkFailureCreateNoSession() = runTest {
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"message":"Invalid credentials"}"""))
        assertEquals(
            AuthResult.Failure(AuthError.InvalidCredentials),
            repository.login("emily", "wrong", rememberMe = true)
        )

        enqueueDisconnect()
        assertEquals(
            AuthResult.Failure(AuthError.Network),
            repository.login("emily", "pass", rememberMe = true)
        )

        assertNull(manager.snapshot())
        assertFalse(repository.sessionState.value is SessionState.Authenticated)
    }

    @Test
    fun profileIsFetchedWithBearerToken() = runTest {
        login("a1", "r1")
        server.enqueue(ok(userJson(id = 1, firstName = "Emily")))

        val result = repository.fetchProfile()

        assertEquals("Emily", (result as AuthResult.Success).value.firstName)
        assertEquals("Bearer a1", server.takeRequest().getHeader("Authorization"))
    }

    @Test
    fun demoRegistrationDoesNotAuthenticate() = runTest {
        server.enqueue(ok("""{"id":209,"firstName":"Ivan","lastName":"P","username":"ivan","email":"i@x.ua"}"""))

        val result = repository.register(
            RegistrationRequest("Ivan", "P", "ivan", "i@x.ua", "pass123")
        )

        assertEquals(209L, (result as AuthResult.Success).value.serverId)
        val request = server.takeRequest()
        assertEquals("/users/add", request.path)
        assertNull(request.getHeader("Authorization"))
        assertNull(manager.snapshot())
        assertFalse(repository.sessionState.value is SessionState.Authenticated)
    }

    // ---------- Refresh через Authenticator ----------

    @Test
    fun expiredTokenIsRefreshedOnceAndRequestRetried() = runTest {
        login("a1", "r1")
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(ok("""{"accessToken":"a2","refreshToken":"r2"}"""))
        server.enqueue(ok(userJson(id = 1)))

        assertTrue(repository.fetchProfile() is AuthResult.Success)

        assertEquals("Bearer a1", server.takeRequest().getHeader("Authorization"))
        val refresh = server.takeRequest()
        assertEquals("/auth/refresh", refresh.path)
        assertNull(refresh.getHeader("Authorization"))
        assertTrue(refresh.body.readUtf8().contains("\"refreshToken\":\"r1\""))
        assertEquals("Bearer a2", server.takeRequest().getHeader("Authorization"))

        assertEquals("a2", manager.snapshot()?.accessToken)
    }

    @Test
    fun invalidRefreshTokenEndsOnlyThatSession() = runTest {
        login("a1", "r1")
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"message":"Invalid refresh token"}"""))

        assertEquals(AuthResult.Failure(AuthError.SessionExpired), repository.fetchProfile())
        assertEquals(
            SessionState.Unauthenticated(SessionState.Unauthenticated.Reason.SESSION_EXPIRED),
            manager.state.value
        )
        assertEquals(1 + 2, server.requestCount) // login + me + refresh
    }

    @Test
    fun serverErrorOrNetworkFailureDuringRefreshKeepsSession() = runTest {
        login("a1", "r1")

        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(MockResponse().setResponseCode(503))
        assertEquals(AuthResult.Failure(AuthError.Server(503)), repository.fetchProfile())

        server.enqueue(MockResponse().setResponseCode(401))
        enqueueDisconnect()
        assertEquals(AuthResult.Failure(AuthError.Network), repository.fetchProfile())

        assertTrue(manager.state.value is SessionState.Authenticated)
        assertEquals("a1", manager.snapshot()?.accessToken)
        assertEquals("r1", manager.refreshTokenFor(manager.snapshot()!!.loginId))
    }

    @Test
    fun repeated401AfterRefreshDoesNotLoop() = runTest {
        login("a1", "r1")
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(ok("""{"accessToken":"a2","refreshToken":"r2"}"""))
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(ok(userJson(id = 1))) // не має бути використано

        assertEquals(AuthResult.Failure(AuthError.SessionExpired), repository.fetchProfile())
        assertEquals(1 + 3, server.requestCount) // login + me + refresh + me
    }

    @Test
    fun parallel401TriggerSingleRefresh() = runTest {
        login("a1", "r1")
        val refreshCalls = AtomicInteger()

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/auth/refresh" -> {
                    refreshCalls.incrementAndGet()
                    ok("""{"accessToken":"a2","refreshToken":"r2"}""")
                        .setBodyDelay(150, TimeUnit.MILLISECONDS)
                }
                "/auth/me" ->
                    if (request.getHeader("Authorization") == "Bearer a2") ok(userJson(id = 1))
                    else MockResponse().setResponseCode(401)
                        .setHeadersDelay(100, TimeUnit.MILLISECONDS)
                else -> MockResponse().setResponseCode(404)
            }
        }

        val results = (1..6).map {
            async(Dispatchers.IO) { repository.fetchProfile() }
        }.awaitAll()

        assertTrue(results.all { it is AuthResult.Success })
        assertEquals(1, refreshCalls.get())
        assertEquals("a2", manager.snapshot()?.accessToken)
    }

    // ---------- Ізоляція токенів ----------

    @Test
    fun tokenIsNeverSentToOtherHostsOrRedirectTargets() = runTest {
        login("a1", "r1")
        val other = MockWebServer().apply { start() }
        try {
            // Прямий запит до стороннього хоста через auth-клієнт.
            other.enqueue(ok("{}"))
            authClient.newCall(Request.Builder().url(other.url("/auth/me")).build()).execute().close()
            assertNull(other.takeRequest().getHeader("Authorization"))

            // Перенаправлення з DummyJSON на інший хост не виконується.
            server.enqueue(
                MockResponse().setResponseCode(302).setHeader("Location", other.url("/steal").toString())
            )
            assertTrue(repository.fetchProfile() is AuthResult.Failure)
            assertEquals(1, other.requestCount)
        } finally {
            other.shutdown()
        }

        // Клієнт Open-Meteo не має auth-компонентів.
        val weatherClient = NetworkModule.provideOkHttpClient()
        assertTrue(weatherClient.interceptors.isEmpty())
        assertEquals(Authenticator.NONE, weatherClient.authenticator)
    }

    @Test
    fun requestOfPreviousAccountIsNotRetriedWithNewAccountToken() = runTest {
        login("a1", "r1")
        val requestOfA = Request.Builder().url(server.url("/auth/me")).build()
            .signedWith(manager.snapshot()!!)

        // Поки запит A був у дорозі, увійшов користувач B.
        manager.startSession(UserProfile(id = 2, username = "b"), AuthTokens("b1", "rb1"), false)
        val requestsBefore = server.requestCount

        val retry = authenticator.authenticate(null, unauthorized(requestOfA))

        assertNull(retry)
        assertEquals(requestsBefore, server.requestCount) // refresh не виконувався
        assertEquals("b1", manager.snapshot()?.accessToken)
    }

    // ---------- Допоміжне ----------

    private suspend fun login(access: String, refresh: String) {
        server.enqueue(ok(loginJson(id = 1, access = access, refresh = refresh)))
        check(repository.login("emily", "pass", rememberMe = false) is AuthResult.Success)
        server.takeRequest()
    }

    /**
     * Обрив з'єднання без відповіді. DISCONNECT_AFTER_REQUEST працює і на
     * з'єднанні з пулу (DISCONNECT_AT_START — лише на новому сокеті).
     * Двічі, бо OkHttp може один раз повторити спробу на новому з'єднанні.
     */
    private fun enqueueDisconnect() = repeat(2) {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
    }

    private fun unauthorized(request: Request) = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(401)
        .message("Unauthorized")
        .build()

    private fun ok(body: String) = MockResponse()
        .setResponseCode(200)
        .setHeader("Content-Type", "application/json")
        .setBody(body)

    private fun loginJson(id: Long, access: String, refresh: String) = """
        {"id":$id,"username":"emily","email":"emily@x.com","firstName":"Emily",
         "lastName":"Johnson","gender":"female","image":"https://dummyjson.com/icon/emilys/128",
         "accessToken":"$access","refreshToken":"$refresh"}
    """.trimIndent()

    private fun userJson(id: Long, firstName: String = "Emily") = """
        {"id":$id,"username":"emily","email":"emily@x.com","firstName":"$firstName",
         "lastName":"Johnson","age":28,"image":"https://dummyjson.com/icon/emilys/128","role":"admin"}
    """.trimIndent()
}
