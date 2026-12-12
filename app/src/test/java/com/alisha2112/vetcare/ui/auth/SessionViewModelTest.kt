package com.alisha2112.vetcare.ui.auth

import com.alisha2112.vetcare.data.auth.AddUserRequest
import com.alisha2112.vetcare.data.auth.AddUserResponse
import com.alisha2112.vetcare.data.auth.AuthApi
import com.alisha2112.vetcare.data.auth.AuthError
import com.alisha2112.vetcare.data.auth.AuthResult
import com.alisha2112.vetcare.data.auth.AuthTokens
import com.alisha2112.vetcare.data.auth.DummyJsonAuthRepository
import com.alisha2112.vetcare.data.auth.LoginRequest
import com.alisha2112.vetcare.data.auth.LoginResponse
import com.alisha2112.vetcare.data.auth.SessionManager
import com.alisha2112.vetcare.data.auth.SessionReadResult
import com.alisha2112.vetcare.data.auth.SessionState
import com.alisha2112.vetcare.data.auth.SessionStorage
import com.alisha2112.vetcare.data.auth.SessionStorageException
import com.alisha2112.vetcare.data.auth.StoredSession
import com.alisha2112.vetcare.data.auth.UserDto
import com.alisha2112.vetcare.data.auth.UserProfile
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Сховище з керованими відмовами читання та очищення. */
private class ControllableStorage : SessionStorage {
    var stored: StoredSession? = null
    var readUnavailable = false
    var clearFails = false

    override suspend fun read(): SessionReadResult = when {
        readUnavailable -> SessionReadResult.Unavailable(IOException("read failed"))
        else -> stored?.let { SessionReadResult.Restored(it) } ?: SessionReadResult.Empty
    }

    override suspend fun save(session: StoredSession) {
        stored = session
    }

    override suspend fun clear() {
        if (clearFails) throw SessionStorageException(IOException("clear failed"))
        stored = null
    }
}

private class FakeAuthApi : AuthApi {
    override suspend fun login(request: LoginRequest) = LoginResponse(
        id = 1, username = request.username, accessToken = "a1", refreshToken = "r1"
    )
    override suspend fun me() = UserDto(id = 1, username = "emily")
    override suspend fun addUser(request: AddUserRequest) = AddUserResponse(id = 209)
}

/** SessionViewModel поверх справжніх SessionManager і AuthRepository. */
class SessionViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val storage = ControllableStorage()
    private val manager = SessionManager(storage)
    private val repository = DummyJsonAuthRepository(FakeAuthApi(), manager)

    @Test
    fun restoreCanBeRetriedAfterTemporaryReadError() {
        storage.stored = StoredSession(
            user = UserProfile(1, "emily"),
            tokens = AuthTokens("a1", "r1"),
            rememberMe = true,
            loginId = "login-1"
        )
        storage.readUnavailable = true

        val viewModel = SessionViewModel(repository)
        assertEquals(
            SessionState.Unauthenticated(SessionState.Unauthenticated.Reason.STORAGE_UNAVAILABLE),
            viewModel.state.value
        )
        assertTrue(storage.stored != null) // тимчасова помилка не видаляє сесію

        storage.readUnavailable = false
        viewModel.retryRestore()

        assertEquals("login-1", (viewModel.state.value as SessionState.Authenticated).loginId)
    }

    @Test
    fun failedLogoutBlocksNewLoginUntilCleanupIsRetried() = runTest {
        val viewModel = SessionViewModel(repository)
        repository.login("emily", "emilyspass", rememberMe = true)
        storage.clearFails = true

        viewModel.logout()

        assertEquals(
            SessionState.Unauthenticated(SessionState.Unauthenticated.Reason.CLEANUP_PENDING),
            viewModel.state.value
        )
        assertNull(manager.snapshot())
        assertEquals(
            AuthResult.Failure(AuthError.SecureStorage),
            repository.login("other", "password1", rememberMe = false)
        )
        assertTrue(viewModel.state.value is SessionState.Unauthenticated)

        storage.clearFails = false
        viewModel.logout()

        assertEquals(
            SessionState.Unauthenticated(SessionState.Unauthenticated.Reason.LOGGED_OUT),
            viewModel.state.value
        )
        assertNull(storage.stored)
        assertTrue(repository.login("other", "password1", rememberMe = false) is AuthResult.Success)
    }

    @Test
    fun forcedExpiryIsVisibleWithReason() = runTest {
        val viewModel = SessionViewModel(repository)
        repository.login("emily", "emilyspass", rememberMe = false)
        val loginId = (viewModel.state.value as SessionState.Authenticated).loginId

        manager.expireSession(loginId)

        val state = viewModel.state.value as SessionState.Unauthenticated
        assertEquals(SessionState.Unauthenticated.Reason.SESSION_EXPIRED, state.reason)
        assertEquals(
            "Сесія завершилася або стала недійсною. Увійдіть знову.",
            state.reason.toUserMessage()
        )
    }
}
