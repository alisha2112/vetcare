package com.alisha2112.vetcare.ui.access

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.alisha2112.vetcare.data.owner.DataAccessGuard
import com.alisha2112.vetcare.data.owner.DataOwner
import com.alisha2112.vetcare.data.owner.LegacyRecordsClaimer
import com.alisha2112.vetcare.data.owner.LocalDataPreparation
import com.alisha2112.vetcare.data.owner.PreparationState
import com.alisha2112.vetcare.location.DailyRouteStore
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Пропозиція прив'язати старі записи: діалог показується при unownedCount > 0. */
data class LegacyClaimUiState(
    val unownedCount: Int = 0,
    val inProgress: Boolean = false,
    val message: String? = null
)

/**
 * Готовність локальних даних для одного входу та явне перенесення
 * старих записів. Створюється в області ViewModel конкретного входу.
 */
@HiltViewModel
class LocalDataViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val preparation: LocalDataPreparation,
    private val claimer: LegacyRecordsClaimer,
    accessGuard: DataAccessGuard
) : ViewModel() {

    private val owner: DataOwner? = accessGuard.current()

    val preparationState: StateFlow<PreparationState> = preparation.state

    private val _claim = MutableStateFlow(LegacyClaimUiState())
    val claim: StateFlow<LegacyClaimUiState> = _claim.asStateFlow()

    // «Пізніше» діє до кінця цього входу; при наступному вході пропозиція повториться.
    private var claimHandled = false

    init {
        preparation.start()
        viewModelScope.launch {
            preparation.state.first { it == PreparationState.Ready }
            refreshUnowned()
        }
    }

    fun retryPreparation() = preparation.retry()

    fun postpone() {
        claimHandled = true
        _claim.value = LegacyClaimUiState()
    }

    fun confirmClaim() {
        val currentOwner = owner ?: return
        if (_claim.value.inProgress || _claim.value.unownedCount == 0) return
        _claim.update { it.copy(inProgress = true) }

        viewModelScope.launch {
            val message = try {
                val claimed = claimer.claim(currentOwner)
                // Старий маршрут дня (без власника) переноситься разом із записами,
                // лише якщо в акаунта ще немає власного маршруту.
                DailyRouteStore(context, currentOwner.userId).claimLegacyRoute()
                claimHandled = true
                "Прив'язано записів: $claimed"
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                "Не вдалося прив'язати записи. Спробуйте пізніше."
            }
            _claim.value = LegacyClaimUiState(message = message)
        }
    }

    fun messageShown() = _claim.update { it.copy(message = null) }

    private suspend fun refreshUnowned() {
        val currentOwner = owner ?: return
        if (claimHandled) return
        val count = try {
            claimer.countUnowned(currentOwner)
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: Exception) {
            0
        }
        _claim.update { it.copy(unownedCount = count) }
    }
}
