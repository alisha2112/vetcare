package com.alisha2112.vetcare.notifications

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class NotificationSettingsRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var scope: CoroutineScope
    private lateinit var repository: NotificationSettingsRepository

    @Before
    fun setUp() {
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        repository = NotificationSettingsRepository(
            PreferenceDataStoreFactory.create(
                scope = scope,
                produceFile = { File(tempFolder.root, "prefs.preferences_pb") }
            )
        )
    }

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun settingsAreStoredSeparatelyPerUser() = runBlocking {
        repository.update(1L) {
            it.copy(petName = " Рекс ", dailyNormGrams = 400.0, portionGrams = 100.0,
                remindersEnabled = true, intervalMinutes = 30, pulseMax = 120.0)
        }

        val a = repository.current(1L)
        assertEquals("Рекс", a.petName)
        assertTrue(a.feedingConfigured)
        assertEquals(30, a.intervalMinutes)
        assertEquals(120.0, a.pulseMax!!, 0.0)
        assertEquals(NotificationSettings(), repository.current(2L))

        repository.update(1L) { it.copy(pulseMax = null) }
        assertEquals(null, repository.current(1L).pulseMax)
    }

    @Test
    fun dailySummaryIsMarkedOncePerDate() = runBlocking {
        assertTrue(repository.markSummarySent(1L, "07.12.2026"))
        assertFalse(repository.markSummarySent(1L, "07.12.2026"))
        // Інший акаунт і інша дата — незалежні.
        assertTrue(repository.markSummarySent(2L, "07.12.2026"))
        assertTrue(repository.markSummarySent(1L, "08.12.2026"))
    }

    @Test
    fun snoozeAndAlertMarkersArePerUser() = runBlocking {
        repository.setSnoozedUntil(1L, 1_000L)
        repository.setLastAlertedRecordId(1L, 5L)
        repository.setLastAlertedRecordId(1L, 3L) // не зменшується
        assertEquals(1_000L, repository.runtime(1L).snoozedUntilMillis)
        assertEquals(5L, repository.runtime(1L).lastAlertedRecordId)
        assertEquals(0L, repository.runtime(2L).snoozedUntilMillis)
    }
}
