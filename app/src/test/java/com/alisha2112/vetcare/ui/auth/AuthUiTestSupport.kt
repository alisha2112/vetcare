package com.alisha2112.vetcare.ui.auth

import com.alisha2112.vetcare.data.auth.AuthRepository
import com.alisha2112.vetcare.data.auth.AuthResult
import com.alisha2112.vetcare.data.auth.DemoRegistration
import com.alisha2112.vetcare.data.auth.RegistrationRequest
import com.alisha2112.vetcare.data.auth.SessionState
import com.alisha2112.vetcare.data.auth.UserProfile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.rules.TestWatcher
import org.junit.runner.Description

@OptIn(ExperimentalCoroutinesApi::class)
class MainDispatcherRule(
    val dispatcher: TestDispatcher = UnconfinedTestDispatcher()
) : TestWatcher() {
    override fun starting(description: Description) = Dispatchers.setMain(dispatcher)
    override fun finished(description: Description) = Dispatchers.resetMain()
}

data class LoginCall(val username: String, val password: String, val rememberMe: Boolean)

/** Керована фейкова реалізація для тестів ViewModel. */
class FakeAuthRepository : AuthRepository {

    override val sessionState = MutableStateFlow<SessionState>(SessionState.Restoring)

    val loginCalls = mutableListOf<LoginCall>()
    val registerCalls = mutableListOf<RegistrationRequest>()
    var fetchProfileCalls = 0

    var loginResult: AuthResult<UserProfile> = AuthResult.Success(UserProfile(1, "emily"))
    var registerResult: AuthResult<DemoRegistration> =
        AuthResult.Success(DemoRegistration(209, "ivan", "i@x.ua"))
    var fetchProfileResult: AuthResult<UserProfile> = AuthResult.Success(UserProfile(1, "emily"))

    /** Якщо задано — виклик чекає, доки тест не завершить deferred. */
    var loginGate: CompletableDeferred<Unit>? = null
    var fetchProfileGate: CompletableDeferred<Unit>? = null

    override suspend fun restoreSession() = Unit

    override suspend fun login(
        username: String,
        password: String,
        rememberMe: Boolean
    ): AuthResult<UserProfile> {
        loginCalls += LoginCall(username, password, rememberMe)
        loginGate?.await()
        return loginResult
    }

    override suspend fun register(request: RegistrationRequest): AuthResult<DemoRegistration> {
        registerCalls += request
        return registerResult
    }

    override suspend fun fetchProfile(): AuthResult<UserProfile> {
        fetchProfileCalls++
        fetchProfileGate?.await()
        return fetchProfileResult
    }

    override suspend fun logout(): AuthResult<Unit> = AuthResult.Success(Unit)
}
