package com.alisha2112.vetcare.ui.notifications

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.alisha2112.vetcare.ui.theme.VetCareTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Compose UI-тест перемикача налаштувань сповіщень:
 * stateless-компонент із фейковим станом, без авторизації та WorkManager.
 */
@RunWith(AndroidJUnit4::class)
class SettingsSwitchRowTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun switchIsShownAndToggledByUser() {
        val changes = mutableListOf<Boolean>()
        composeRule.setContent {
            VetCareTheme {
                var checked by remember { mutableStateOf(false) }
                SwitchRow("Нагадування про годування", checked, enabled = true) {
                    changes += it
                    checked = it
                }
            }
        }

        composeRule.onNodeWithText("Нагадування про годування").assertIsDisplayed()
        val switch = composeRule.onNode(isToggleable())
        switch.assertIsOff()

        switch.performClick()

        switch.assertIsOn()
        assertEquals(listOf(true), changes)
    }

    @Test
    fun switchIsDisabledUntilSettingsAreConfigured() {
        composeRule.setContent {
            VetCareTheme {
                SwitchRow("Щоденний підсумок (~21:00)", checked = false, enabled = false) {}
            }
        }

        composeRule.onNode(isToggleable()).assertIsOff().assertIsNotEnabled()
    }
}
