package com.alisha2112.vetcare

import com.alisha2112.vetcare.data.owner.SessionDataCleaner
import javax.inject.Inject
import android.graphics.Color
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.compose.runtime.DisposableEffect
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.biometric.BiometricPrompt
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alisha2112.vetcare.data.settings.ThemeMode
import com.alisha2112.vetcare.ui.VetCareApp
import com.alisha2112.vetcare.security.biometric.DeviceAuthenticators
import com.alisha2112.vetcare.ui.auth.SessionViewModel
import com.alisha2112.vetcare.ui.lock.BiometricLockViewModel
import com.alisha2112.vetcare.ui.settings.SettingsViewModel
import com.alisha2112.vetcare.ui.theme.VetCareTheme
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
// FragmentActivity потрібна для BiometricPrompt; Hilt і Compose працюють як раніше.
class MainActivity : FragmentActivity() {

    private val settingsViewModel: SettingsViewModel by viewModels()

    // Activity-рівень: переживає поворот, відновлює сесію один раз.
    private val sessionViewModel: SessionViewModel by viewModels()

    private val lockViewModel: BiometricLockViewModel by viewModels()

    private lateinit var biometricPrompt: BiometricPrompt

    @Inject
    lateinit var sessionDataCleaner: SessionDataCleaner

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sessionDataCleaner.start()

        enableEdgeToEdge()

        // Створюється в onCreate: після повороту callback повторно під'єднується
        // до вже відкритого системного діалогу.
        biometricPrompt = BiometricPrompt(
            this,
            ContextCompat.getMainExecutor(this),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    lockViewModel.onSucceeded()
                }

                override fun onAuthenticationFailed() {
                    lockViewModel.onAttemptFailed()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    lockViewModel.onError(errorCode, errString)
                }
            }
        )

        setContent {
            val userSettings by settingsViewModel.settings
                .collectAsStateWithLifecycle()

            val darkTheme = when (userSettings.themeMode) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }

            // Іконки системних панелей відповідають темі застосунку, а не системи.
            DisposableEffect(darkTheme) {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { darkTheme },
                    navigationBarStyle = SystemBarStyle.auto(LIGHT_SCRIM, DARK_SCRIM) { darkTheme }
                )
                onDispose { }
            }

            VetCareTheme(darkTheme = darkTheme) {
                VetCareApp(
                    userSettings = userSettings,
                    onThemeModeChange = settingsViewModel::setThemeMode,
                    sessionViewModel = sessionViewModel,
                    lockViewModel = lockViewModel,
                    onAuthenticate = ::authenticate
                )
            }
        }
    }

    private fun authenticate(loginId: String) {
        if (!lockViewModel.beginAuthentication(loginId)) return
        // З DEVICE_CREDENTIAL кнопка «Скасувати» не задається: систему
        // замінює вибір PIN-коду чи пароля.
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Вхід у VetCare")
            .setSubtitle("Підтвердьте особу, щоб відкрити журнал")
            .setAllowedAuthenticators(DeviceAuthenticators.allowed)
            .build()
        biometricPrompt.authenticate(info)
    }

    private companion object {
        // Значення за замовчуванням androidx.activity для навігаційної панелі.
        val LIGHT_SCRIM = Color.argb(0xe6, 0xFF, 0xFF, 0xFF)
        val DARK_SCRIM = Color.argb(0x80, 0x1b, 0x1b, 0x1b)
    }
}
