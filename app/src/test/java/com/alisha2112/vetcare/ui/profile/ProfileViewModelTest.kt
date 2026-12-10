package com.alisha2112.vetcare.ui.profile

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.alisha2112.vetcare.data.account.AccountPreferencesRepository
import com.alisha2112.vetcare.data.account.AvatarLoader
import com.alisha2112.vetcare.data.account.ProfileRole
import com.alisha2112.vetcare.data.auth.AuthError
import com.alisha2112.vetcare.data.auth.AuthResult
import com.alisha2112.vetcare.data.auth.SessionState
import com.alisha2112.vetcare.data.auth.UserProfile
import com.alisha2112.vetcare.ui.auth.FakeAuthRepository
import com.alisha2112.vetcare.ui.auth.MainDispatcherRule
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProfileViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var scope: CoroutineScope
    private lateinit var preferences: AccountPreferencesRepository
    private val repository = FakeAuthRepository()
    private val userA = UserProfile(1, "emily", firstName = "Emily")
    private val userB = UserProfile(2, "michael")

    @Before
    fun setUp() {
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val file = File(tempFolder.root, "vetcare_account_prefs.preferences_pb")
        preferences = AccountPreferencesRepository(
            PreferenceDataStoreFactory.create(scope = scope, produceFile = { file })
        )
    }

    @After
    fun tearDown() = scope.cancel()

    private fun signIn(user: UserProfile, loginId: String) {
        repository.sessionState.value = SessionState.Authenticated(user, loginId, rememberMe = false)
    }

    private fun profileViewModel() =
        ProfileViewModel(repository, preferences, AvatarLoader(OkHttpClient()))

    @Test
    fun localRoleIsStoredSeparatelyForEachAccount() = runTest {
        preferences.setRole(userA.id, ProfileRole.VETERINARIAN)

        assertEquals(ProfileRole.VETERINARIAN, preferences.observeRole(userA.id).first())
        assertEquals(ProfileRole.OWNER, preferences.observeRole(userB.id).first())

        preferences.setRole(userB.id, ProfileRole.OWNER)
        assertEquals(ProfileRole.VETERINARIAN, preferences.observeRole(userA.id).first())
    }

    @Test
    fun cachedProfileStaysVisibleWhenRefreshFails() = runTest {
        signIn(userA, "login-A")
        repository.fetchProfileResult = AuthResult.Failure(AuthError.Network)
        val viewModel = profileViewModel()
        backgroundScope.launch { viewModel.uiState.collect {} }

        viewModel.refresh()

        // Роль надходить із DataStore асинхронно — чекаємо зведений стан.
        val state = viewModel.uiState.first { it.user != null && it.errorMessage != null }
        assertEquals(userA, state.user)
        assertFalse(state.isRefreshing)
        assertEquals(
            "Немає з'єднання з сервером. Перевірте інтернет і спробуйте ще раз.",
            state.errorMessage
        )
    }

    @Test
    fun lateRefreshResultOfPreviousAccountIsIgnored() = runTest {
        signIn(userA, "login-A")
        repository.fetchProfileGate = CompletableDeferred()
        repository.fetchProfileResult = AuthResult.Failure(AuthError.SessionExpired)
        val viewModel = profileViewModel()
        backgroundScope.launch { viewModel.uiState.collect {} }

        viewModel.uiState.first { it.user == userA }

        viewModel.refresh()
        signIn(userB, "login-B") // інший акаунт, поки запит ще виконується
        repository.fetchProfileGate!!.complete(Unit)

        val state = viewModel.uiState.first { it.user == null }
        assertNull(state.errorMessage) // запізніла помилка попереднього входу не показується
        assertEquals(1, repository.fetchProfileCalls)

        // Роль не записується від імені нового акаунта старою ViewModel.
        viewModel.setRole(ProfileRole.VETERINARIAN)
        assertEquals(ProfileRole.OWNER, preferences.observeRole(userB.id).first())
    }
}
