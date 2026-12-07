package com.alisha2112.vetcare.ui.notifications

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.alisha2112.vetcare.data.owner.DataAccessDeniedException
import com.alisha2112.vetcare.data.owner.DataAccessGuard
import com.alisha2112.vetcare.data.owner.DataOwner
import com.alisha2112.vetcare.data.repository.ObservationRepository
import com.alisha2112.vetcare.notifications.NotificationHelper
import com.alisha2112.vetcare.notifications.NotificationSettings
import com.alisha2112.vetcare.notifications.NotificationSettingsRepository
import com.alisha2112.vetcare.notifications.work.NotificationWorkStatus
import com.alisha2112.vetcare.notifications.work.ReminderScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Налаштування сповіщень поточного входу (ViewModel в області loginId). */
@HiltViewModel
class NotificationSettingsViewModel @Inject constructor(
    private val settingsRepository: NotificationSettingsRepository,
    private val scheduler: ReminderScheduler,
    private val notifications: NotificationHelper,
    private val guard: DataAccessGuard,
    repository: ObservationRepository
) : ViewModel() {

    private val owner: DataOwner? = guard.current()

    val settings: StateFlow<NotificationSettings?> =
        (owner?.let { settingsRepository.settings(it.userId) } ?: flowOf(null))
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Клички тварин із журналу цього акаунта — для вибору. */
    val knownPets: StateFlow<List<String>> =
        (owner?.let { repository.observeRecords(it) } ?: flowOf(emptyList()))
            .map { records -> records.map { it.petName.trim() }.filter { it.isNotEmpty() }.distinct() }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val workStatus: StateFlow<NotificationWorkStatus?> =
        (owner?.let { scheduler.observeStatus(it.userId) } ?: emptyFlow())
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    fun messageShown() {
        _message.value = null
    }

    fun update(transform: (NotificationSettings) -> NotificationSettings) {
        val current = owner ?: return
        viewModelScope.launch {
            guarded {
                settingsRepository.update(current.userId, transform)
                scheduler.apply(current, settingsRepository.current(current.userId))
            }
        }
    }

    fun sendTest() = guardedAction {
        _message.value = if (notifications.showTest()) {
            "Тестове сповіщення надіслано"
        } else {
            "Сповіщення вимкнено або не надано дозвіл"
        }
    }

    fun checkNow() = guardedAction {
        scheduler.checkNow(it)
        _message.value = "Перевірку заплановано (WorkManager виконає її найближчим часом)"
    }

    /** Повторне застосування після зміни дозволу. */
    fun permissionChanged() = update { it }

    private fun guardedAction(block: suspend (DataOwner) -> Unit) {
        val current = owner ?: return
        viewModelScope.launch {
            guarded { guard.withAccess(current) { block(current) } }
        }
    }

    private suspend fun guarded(block: suspend () -> Unit) {
        try {
            block()
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: DataAccessDeniedException) {
            _message.value = "Немає доступу: сесію завершено"
        } catch (exception: Exception) {
            _message.value = "Не вдалося оновити налаштування"
        }
    }
}
