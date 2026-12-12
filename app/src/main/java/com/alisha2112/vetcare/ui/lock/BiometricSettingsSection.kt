package com.alisha2112.vetcare.ui.lock

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.alisha2112.vetcare.data.owner.DataAccessGuard
import com.alisha2112.vetcare.security.biometric.BiometricAvailability
import com.alisha2112.vetcare.security.biometric.BiometricAvailabilityChecker
import com.alisha2112.vetcare.security.biometric.BiometricSettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Перемикач біометричного захисту поточного акаунта (область loginId). */
@HiltViewModel
class BiometricSettingsViewModel @Inject constructor(
    private val settings: BiometricSettingsRepository,
    private val availabilityChecker: BiometricAvailabilityChecker,
    guard: DataAccessGuard
) : ViewModel() {

    private val userId: Long? = guard.current()?.userId

    val enabled: StateFlow<Boolean?> =
        (userId?.let { settings.enabled(it) } ?: flowOf(null))
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _availability = MutableStateFlow(availabilityChecker.check())
    val availability: StateFlow<BiometricAvailability> = _availability.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    fun messageShown() {
        _message.value = null
    }

    fun refreshAvailability() {
        _availability.value = availabilityChecker.check()
    }

    fun setEnabled(value: Boolean) {
        val id = userId ?: return
        refreshAvailability()
        if (value && _availability.value != BiometricAvailability.AVAILABLE) {
            _message.value = "Спершу налаштуйте відбиток пальця або блокування екрана в системі"
            return
        }
        viewModelScope.launch {
            settings.setEnabled(id, value)
            _message.value = if (value) {
                "Захист увімкнено: перевірка буде під час наступного запуску"
            } else {
                "Біометричний захист вимкнено"
            }
        }
    }
}

@Composable
fun BiometricSettingsSection(
    viewModel: BiometricSettingsViewModel,
    onMessage: (String) -> Unit
) {
    val enabled by viewModel.enabled.collectAsStateWithLifecycle()
    val availability by viewModel.availability.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()

    // Після повернення із системних налаштувань стан міг змінитися.
    LifecycleResumeEffect(Unit) {
        viewModel.refreshAvailability()
        onPauseOrDispose { }
    }
    LaunchedEffect(message) {
        message?.let {
            onMessage(it)
            viewModel.messageShown()
        }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("Безпека", style = MaterialTheme.typography.titleMedium)
            val checked = enabled ?: return@Column
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text("Біометричний захист входу", modifier = Modifier.weight(1f))
                Switch(checked = checked, onCheckedChange = viewModel::setEnabled)
            }
            Text(
                text = when (availability) {
                    BiometricAvailability.AVAILABLE ->
                        "Під час запуску зі збереженою сесією потрібен відбиток пальця, " +
                            "PIN-код або пароль пристрою. Захищає лише доступ до інтерфейсу."
                    BiometricAvailability.NOT_ENROLLED ->
                        "На пристрої не налаштовано біометрію чи блокування екрана."
                    BiometricAvailability.NO_HARDWARE,
                    BiometricAvailability.UNAVAILABLE ->
                        "Перевірка особи на цьому пристрої недоступна."
                },
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}
