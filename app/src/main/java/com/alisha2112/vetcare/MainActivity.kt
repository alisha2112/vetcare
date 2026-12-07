package com.alisha2112.vetcare

import com.alisha2112.vetcare.data.owner.SessionDataCleaner
import javax.inject.Inject
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alisha2112.vetcare.data.settings.ThemeMode
import com.alisha2112.vetcare.ui.VetCareApp
import com.alisha2112.vetcare.ui.auth.SessionViewModel
import com.alisha2112.vetcare.ui.settings.SettingsViewModel
import com.alisha2112.vetcare.ui.theme.VetCareTheme
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    private val settingsViewModel: SettingsViewModel by viewModels()

    // Activity-рівень: переживає поворот, відновлює сесію один раз.
    private val sessionViewModel: SessionViewModel by viewModels()

    @Inject
    lateinit var sessionDataCleaner: SessionDataCleaner

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sessionDataCleaner.start()

        enableEdgeToEdge()

        setContent {
            val userSettings by settingsViewModel.settings
                .collectAsStateWithLifecycle()

            val darkTheme = when (userSettings.themeMode) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }

            VetCareTheme(darkTheme = darkTheme) {
                VetCareApp(
                    userSettings = userSettings,
                    onThemeModeChange = settingsViewModel::setThemeMode,
                    sessionViewModel = sessionViewModel
                )
            }
        }
    }
}
