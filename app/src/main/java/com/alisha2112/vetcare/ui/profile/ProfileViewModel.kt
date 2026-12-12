package com.alisha2112.vetcare.ui.profile

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.alisha2112.vetcare.data.account.AccountPreferencesRepository
import com.alisha2112.vetcare.data.account.AvatarLoader
import com.alisha2112.vetcare.data.account.ProfileRole
import com.alisha2112.vetcare.data.auth.AuthRepository
import com.alisha2112.vetcare.data.auth.AuthResult
import com.alisha2112.vetcare.data.auth.SessionState
import com.alisha2112.vetcare.data.auth.UserProfile
import com.alisha2112.vetcare.ui.auth.toUserMessage
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ProfileUiState(
    val user: UserProfile? = null,
    val rememberMe: Boolean = false,
    val role: ProfileRole = ProfileRole.OWNER,
    val avatar: ByteArray? = null,
    val isRefreshing: Boolean = false,
    val errorMessage: String? = null
)

private data class ProfileLocalState(
    val avatarUrl: String? = null,
    val avatar: ByteArray? = null,
    val isRefreshing: Boolean = false,
    val errorMessage: String? = null
)

/**
 * Прив'язана до одного loginId: створюється в області ViewModel сесії
 * і додатково ігнорує запізнілі результати, якщо сесія вже інша.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class ProfileViewModel @Inject constructor(
    private val authRepository: AuthRepository,
    private val accountPreferences: AccountPreferencesRepository,
    private val avatarLoader: AvatarLoader
) : ViewModel() {

    private val loginId: String? =
        (authRepository.sessionState.value as? SessionState.Authenticated)?.loginId

    /** Сесія лише цього входу; після зміни loginId — null. */
    private val session = authRepository.sessionState
        .map { state -> (state as? SessionState.Authenticated)?.takeIf { it.loginId == loginId } }

    private val local = MutableStateFlow(ProfileLocalState())

    private val role = session
        .map { it?.userId }
        .distinctUntilChanged()
        .flatMapLatest { userId ->
            if (userId == null) flowOf(ProfileRole.OWNER) else accountPreferences.observeRole(userId)
        }

    val uiState: StateFlow<ProfileUiState> =
        combine(session, role, local) { current, role, local ->
            ProfileUiState(
                user = current?.user,
                rememberMe = current?.rememberMe ?: false,
                role = role,
                avatar = local.avatar.takeIf { local.avatarUrl == current?.user?.imageUrl },
                isRefreshing = local.isRefreshing,
                errorMessage = local.errorMessage
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ProfileUiState())

    init {
        // Аватар із кешованого профілю; перезавантажується при зміні адреси.
        viewModelScope.launch {
            session.map { it?.user?.imageUrl }.distinctUntilChanged().collect { url ->
                val bytes = avatarLoader.load(url)
                if (isCurrentSession()) local.update { it.copy(avatarUrl = url, avatar = bytes) }
            }
        }
    }

    fun refresh() {
        if (local.value.isRefreshing || !isCurrentSession()) return
        local.update { it.copy(isRefreshing = true, errorMessage = null) }

        viewModelScope.launch {
            val result = authRepository.fetchProfile()

            // Запізнілий результат попереднього входу не застосовуємо.
            if (!isCurrentSession()) return@launch

            local.update {
                it.copy(
                    isRefreshing = false,
                    errorMessage = (result as? AuthResult.Failure)?.error?.toUserMessage()
                )
            }
        }
    }

    fun setRole(role: ProfileRole) {
        val userId = currentSession()?.userId ?: return
        viewModelScope.launch { accountPreferences.setRole(userId, role) }
    }

    fun dismissError() = local.update { it.copy(errorMessage = null) }

    private fun currentSession(): SessionState.Authenticated? =
        (authRepository.sessionState.value as? SessionState.Authenticated)
            ?.takeIf { it.loginId == loginId }

    private fun isCurrentSession(): Boolean = loginId != null && currentSession() != null
}
