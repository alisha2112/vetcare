package com.alisha2112.vetcare.ui.lock

import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.alisha2112.vetcare.security.biometric.AppLockManager
import com.alisha2112.vetcare.security.biometric.AppLockState
import com.alisha2112.vetcare.security.biometric.BiometricAvailability
import com.alisha2112.vetcare.security.biometric.BiometricAvailabilityChecker
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

/**
 * Стан екрана блокування (рівень Activity: переживає поворот).
 * BiometricPrompt створюється в Activity, результати надходять сюди.
 */
@HiltViewModel
class BiometricLockViewModel @Inject constructor(
    private val appLockManager: AppLockManager,
    private val availabilityChecker: BiometricAvailabilityChecker
) : ViewModel() {

    val state: StateFlow<AppLockState> = appLockManager.state
        .stateIn(viewModelScope, SharingStarted.Eagerly, AppLockState.Checking)

    private val _availability = MutableStateFlow(availabilityChecker.check())
    val availability: StateFlow<BiometricAvailability> = _availability.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private val _inProgress = MutableStateFlow(false)
    val inProgress: StateFlow<Boolean> = _inProgress.asStateFlow()

    /** loginId, для якого показано системний діалог (переживає поворот). */
    private var pendingLoginId: String? = null

    /** loginId, для якого вже був автоматичний запит — без повторів при повороті. */
    private var autoPromptedFor: String? = null

    fun shouldAutoPrompt(loginId: String): Boolean {
        if (autoPromptedFor == loginId) return false
        autoPromptedFor = loginId
        return true
    }

    /** Повертає true, якщо системний діалог можна показати. */
    fun beginAuthentication(loginId: String): Boolean {
        _availability.value = availabilityChecker.check()
        if (_availability.value != BiometricAvailability.AVAILABLE || _inProgress.value) return false
        pendingLoginId = loginId
        _inProgress.value = true
        _message.value = null
        return true
    }

    fun refreshAvailability() {
        _availability.value = availabilityChecker.check()
    }

    fun onSucceeded() {
        _inProgress.value = false
        val loginId = pendingLoginId ?: return
        pendingLoginId = null
        if (!appLockManager.unlock(loginId)) {
            _message.value = "Сесія змінилася. Увійдіть знову."
        }
    }

    /** Окрема невдала спроба: системний діалог лишається відкритим. */
    fun onAttemptFailed() {
        _message.value = "Не розпізнано. Спробуйте ще раз."
    }

    fun onError(errorCode: Int, systemMessage: CharSequence) {
        _inProgress.value = false
        pendingLoginId = null
        _availability.value = availabilityChecker.check()
        _message.value = when (errorCode) {
            BiometricPrompt.ERROR_USER_CANCELED,
            BiometricPrompt.ERROR_NEGATIVE_BUTTON,
            BiometricPrompt.ERROR_CANCELED -> "Перевірку скасовано. Застосунок залишається заблокованим."
            BiometricPrompt.ERROR_LOCKOUT,
            BiometricPrompt.ERROR_LOCKOUT_PERMANENT ->
                "Забагато спроб. Скористайтеся PIN-кодом або паролем пристрою чи спробуйте пізніше."
            BiometricPrompt.ERROR_NO_BIOMETRICS,
            BiometricPrompt.ERROR_NO_DEVICE_CREDENTIAL ->
                "На пристрої не налаштовано біометрію або блокування екрана."
            else -> systemMessage.toString().ifBlank { "Не вдалося виконати перевірку." }
        }
    }
}

/**
 * Екран блокування: замінює весь захищений інтерфейс, тож обійти його
 * кнопкою «Назад» або відновленням навігації неможливо.
 */
@Composable
fun BiometricLockScreen(
    loginId: String,
    viewModel: BiometricLockViewModel,
    onAuthenticate: (String) -> Unit,
    logoutInProgress: Boolean,
    onLogout: () -> Unit
) {
    val availability by viewModel.availability.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    val inProgress by viewModel.inProgress.collectAsStateWithLifecycle()

    LifecycleResumeEffect(Unit) {
        viewModel.refreshAvailability()
        onPauseOrDispose { }
    }

    LaunchedEffect(loginId) {
        if (viewModel.shouldAutoPrompt(loginId)) onAuthenticate(loginId)
    }

    Surface(Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "VetCare",
                style = MaterialTheme.typography.headlineLarge,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = "Застосунок заблоковано",
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.semantics { heading() }
            )
            Text(
                text = "Підтвердьте особу відбитком пальця, PIN-кодом або паролем пристрою.",
                textAlign = TextAlign.Center
            )

            val problem = when (availability) {
                BiometricAvailability.AVAILABLE -> null
                BiometricAvailability.NOT_ENROLLED ->
                    "На пристрої не налаштовано ні біометрію, ні блокування екрана. " +
                        "Налаштуйте їх у системі або вийдіть з акаунта й увійдіть паролем."
                BiometricAvailability.NO_HARDWARE,
                BiometricAvailability.UNAVAILABLE ->
                    "Перевірка особи зараз недоступна на цьому пристрої. " +
                        "Вийдіть з акаунта й увійдіть паролем."
            }
            (problem ?: message)?.let { text ->
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { liveRegion = LiveRegionMode.Polite }
                ) {
                    Text(text, modifier = Modifier.padding(16.dp))
                }
            }

            Button(
                onClick = { onAuthenticate(loginId) },
                enabled = !inProgress && !logoutInProgress,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Розблокувати")
            }
            OutlinedButton(
                onClick = onLogout,
                enabled = !logoutInProgress,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (logoutInProgress) "Вихід…" else "Вийти з акаунта")
            }
        }
    }
}
