package com.alisha2112.vetcare.notifications

import android.content.Context
import android.util.Log
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import com.alisha2112.vetcare.createTestDataStoreContext
import com.alisha2112.vetcare.data.local.ObservationEntity
import com.alisha2112.vetcare.data.local.VetCareDatabase
import com.alisha2112.vetcare.data.model.ObservationType
import com.alisha2112.vetcare.data.owner.DataOwner
import com.alisha2112.vetcare.data.owner.OWNER_A
import com.alisha2112.vetcare.data.owner.OWNER_B
import com.alisha2112.vetcare.data.owner.TestAccessGuard
import com.alisha2112.vetcare.data.owner.TestNotesKey
import com.alisha2112.vetcare.data.repository.RoomObservationRepository
import com.alisha2112.vetcare.notifications.work.BackgroundAccess
import com.alisha2112.vetcare.notifications.work.BackgroundSessionAccess
import com.alisha2112.vetcare.notifications.work.DailySummaryWorker
import com.alisha2112.vetcare.notifications.work.FeedingActionWorker
import com.alisha2112.vetcare.notifications.work.FeedingCheckWorker
import com.alisha2112.vetcare.notifications.work.ReminderScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate
import java.time.ZonedDateTime
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Воркери та планування на тестовому WorkManager, in-memory Room
 * і окремому DataStore (дані застосунку не змінюються).
 */
@RunWith(AndroidJUnit4::class)
class NotificationWorkTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var workManager: WorkManager
    private lateinit var database: VetCareDatabase
    private lateinit var repository: RoomObservationRepository
    private lateinit var settings: NotificationSettingsRepository
    private lateinit var scheduler: ReminderScheduler
    private lateinit var dataStoreScope: CoroutineScope
    private val key = TestNotesKey()
    private val guard = TestAccessGuard(OWNER_A)
    private val notifications = SpyNotifications()
    private var access: BackgroundAccess = BackgroundAccess.Granted(OWNER_A)

    /** Рахує показані сповіщення; дозвіл можна «відкликати». */
    private inner class SpyNotifications : NotificationHelper(context) {
        var permitted = true
        var reminders = 0
        var summaries = 0
        override fun canPost() = permitted
        override fun showFeedingReminder(
            owner: DataOwner, petName: String, progress: DailyFeedingProgress, portion: Double
        ): Boolean { if (permitted) reminders++; return permitted }
        override fun showFeedingProgress(petName: String, progress: DailyFeedingProgress) = permitted
        override fun showDailySummary(petName: String, date: String, summary: DaySummaryData): Boolean {
            if (permitted) summaries++; return permitted
        }
        var alerts = 0
        override fun showThresholdAlert(petName: String, alert: ThresholdAlert): Boolean {
            if (permitted) alerts++; return permitted
        }
        override fun cancelReminder() = Unit
    }

    private val factory = object : WorkerFactory() {
        override fun createWorker(
            appContext: Context, workerClassName: String, workerParameters: WorkerParameters
        ): ListenableWorker? {
            val sessionAccess = object : BackgroundSessionAccess {
                override suspend fun acquire(userId: Long, loginId: String) = access
            }
            return when (workerClassName) {
                FeedingCheckWorker::class.java.name -> FeedingCheckWorker(
                    appContext, workerParameters, sessionAccess, repository, settings, notifications, guard
                )
                FeedingActionWorker::class.java.name -> FeedingActionWorker(
                    appContext, workerParameters, sessionAccess, repository, settings, notifications, scheduler, guard
                )
                DailySummaryWorker::class.java.name -> DailySummaryWorker(
                    appContext, workerParameters, sessionAccess, repository, settings, notifications, scheduler, guard
                )
                else -> null
            }
        }
    }

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder()
                .setMinimumLoggingLevel(Log.ERROR)
                .setExecutor(SynchronousExecutor())
                .setWorkerFactory(factory)
                .build()
        )
        workManager = WorkManager.getInstance(context)
        scheduler = ReminderScheduler { workManager }

        database = Room.inMemoryDatabaseBuilder(context, VetCareDatabase::class.java).build()
        repository = RoomObservationRepository(database.observationDao(), database, key.cipher, guard)

        dataStoreScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val dir = createTestDataStoreContext().filesDir
        settings = NotificationSettingsRepository(
            PreferenceDataStoreFactory.create(
                scope = dataStoreScope,
                produceFile = { File(dir, "notif_${UUID.randomUUID()}.preferences_pb") }
            )
        )
        runBlocking {
            settings.update(OWNER_A.userId) {
                it.copy(petName = "Рекс", dailyNormGrams = 400.0, portionGrams = 100.0,
                    remindersEnabled = true, dailySummaryEnabled = true)
            }
        }
    }

    @After
    fun tearDown() {
        workManager.cancelAllWork()
        database.close()
        dataStoreScope.cancel()
        key.delete()
    }

    private fun actionData(action: String, eventId: String, owner: DataOwner = OWNER_A) = workDataOf(
        ReminderScheduler.KEY_USER_ID to owner.userId,
        ReminderScheduler.KEY_LOGIN_ID to owner.loginId,
        ReminderScheduler.KEY_ACTION to action,
        ReminderScheduler.KEY_EVENT_ID to eventId
    )

    private inline fun <reified W : ListenableWorker> run(
        data: androidx.work.Data,
        attempt: Int = 0
    ): ListenableWorker.Result = runBlocking {
        TestListenableWorkerBuilder<W>(context)
            .setWorkerFactory(factory)
            .setInputData(data)
            .setRunAttemptCount(attempt)
            .build()
            .let { it as androidx.work.CoroutineWorker }
            .doWork()
    }

    private fun feedings(owner: DataOwner) = runBlocking {
        repository.observeRecords(owner, ObservationType.FEEDING).first()
    }

    @Test
    fun repeatedFedActionSavesOnePortion() {
        val eventId = UUID.randomUUID().toString()
        repeat(2) {
            assertEquals(ListenableWorker.Result.success(), run<FeedingActionWorker>(actionData(FeedingActionReceiver.ACTION_FED, eventId)))
        }
        val saved = feedings(OWNER_A).single()
        assertEquals(100.0, saved.value, 0.0)
        assertEquals("Рекс", saved.petName)

        // Нова подія — новий запис.
        run<FeedingActionWorker>(actionData(FeedingActionReceiver.ACTION_FED, UUID.randomUUID().toString()))
        assertEquals(2, feedings(OWNER_A).size)
    }

    @Test
    fun staleSessionActionIsRejectedWithoutRetryAndWithoutWrites() {
        access = BackgroundAccess.Stale
        assertEquals(
            ListenableWorker.Result.failure(),
            run<FeedingActionWorker>(actionData(FeedingActionReceiver.ACTION_FED, "evt-stale"))
        )
        // Сесія змінилась уже після доступу: оренда відхиляє запис.
        access = BackgroundAccess.Granted(OWNER_A)
        guard.active.value = OWNER_B
        assertEquals(
            ListenableWorker.Result.failure(),
            run<FeedingActionWorker>(actionData(FeedingActionReceiver.ACTION_FED, "evt-late"))
        )
        guard.active.value = OWNER_A
        assertTrue(feedings(OWNER_A).isEmpty())
    }

    @Test
    fun notReadyIsRetriedWithLimitedAttempts() {
        access = BackgroundAccess.NotReady
        val data = ReminderScheduler.ownerData(OWNER_A)
        assertEquals(ListenableWorker.Result.retry(), run<FeedingCheckWorker>(data, attempt = 0))
        assertEquals(ListenableWorker.Result.failure(), run<FeedingCheckWorker>(data, attempt = ReminderScheduler.MAX_ATTEMPTS - 1))
    }

    @Test
    fun missingNotificationPermissionIsNotAnError() {
        notifications.permitted = false
        assertEquals(ListenableWorker.Result.success(), run<FeedingCheckWorker>(ReminderScheduler.ownerData(OWNER_A)))
        assertEquals(0, notifications.reminders)
    }

    @Test
    fun snoozePostponesReminderForTenMinutesWithoutDuplicates() = runBlocking {
        run<FeedingActionWorker>(actionData(FeedingActionReceiver.ACTION_SNOOZE, "evt-snooze"))

        val snoozed = workManager.getWorkInfosForUniqueWork(ReminderScheduler.snoozeName(OWNER_A.userId)).get().single()
        assertEquals(WorkInfo.State.ENQUEUED, snoozed.state)
        assertEquals(TimeUnit.MINUTES.toMillis(10), snoozed.initialDelayMillis)
        assertTrue(settings.runtime(OWNER_A.userId).snoozedUntilMillis > System.currentTimeMillis())

        // Періодична перевірка під час відкладення нагадування не показує.
        run<FeedingCheckWorker>(ReminderScheduler.ownerData(OWNER_A))
        assertEquals(0, notifications.reminders)

        // Відкладена задача (симуляція спливання 10 хв) показує нагадування і знімає відкладення.
        WorkManagerTestInitHelper.getTestDriver(context)!!.setInitialDelayMet(snoozed.id)
        // CoroutineWorker виконується асинхронно — чекаємо завершення.
        val finished = withTimeout(10_000) {
            workManager.getWorkInfoByIdFlow(snoozed.id).first { it?.state?.isFinished == true }
        }
        assertEquals(WorkInfo.State.SUCCEEDED, finished!!.state)
        assertEquals(1, notifications.reminders)
        assertEquals(0L, settings.runtime(OWNER_A.userId).snoozedUntilMillis)
    }

    @Test
    fun thresholdCheckAlertsOnceWithoutFeedingReminderAndNotAgainAfterUndo() = runBlocking {
        settings.update(OWNER_A.userId) {
            it.copy(remindersEnabled = false, alertsEnabled = true, temperatureMax = 39.5)
        }
        repository.addRecord(OWNER_A, "Рекс", ObservationType.TEMPERATURE, 40.2, "")
        val data = androidx.work.Data.Builder()
            .putAll(ReminderScheduler.ownerData(OWNER_A))
            .putBoolean(ReminderScheduler.KEY_ALERTS_ONLY, true)
            .build()
        assertEquals(ListenableWorker.Result.success(), run<FeedingCheckWorker>(data))
        assertEquals(1, notifications.alerts)
        assertEquals(0, notifications.reminders)

        // Delete + Undo повертає той самий запис — повторного попередження немає.
        val record = repository.observeRecords(OWNER_A, ObservationType.TEMPERATURE).first().single()
        val deleted = repository.deleteRecord(OWNER_A, record.id)!!
        assertTrue(repository.restoreRecord(OWNER_A, deleted))
        run<FeedingCheckWorker>(data)
        assertEquals(1, notifications.alerts)
    }

    @Test
    fun exhaustedDailySummaryKeepsChainWithoutEndlessRetry() {
        access = BackgroundAccess.NotReady
        val data = androidx.work.Data.Builder()
            .putAll(ReminderScheduler.ownerData(OWNER_A))
            .putString(ReminderScheduler.KEY_SUMMARY_DATE, LocalDate.now().toString())
            .build()
        assertEquals(ListenableWorker.Result.retry(), run<DailySummaryWorker>(data, attempt = 0))
        // Остання спроба: без retry, але наступний підсумок заплановано.
        assertEquals(
            ListenableWorker.Result.success(),
            run<DailySummaryWorker>(data, attempt = ReminderScheduler.MAX_ATTEMPTS - 1)
        )
        assertEquals(0, notifications.summaries)
        val next = workManager.getWorkInfosForUniqueWork(ReminderScheduler.summaryName(OWNER_A.userId)).get()
        assertEquals(1, next.count { it.state == WorkInfo.State.ENQUEUED })
    }

    @Test
    fun dailySummaryIsShownOncePerDateAndRescheduled() {
        val data = androidx.work.Data.Builder()
            .putAll(ReminderScheduler.ownerData(OWNER_A))
            .putString(ReminderScheduler.KEY_SUMMARY_DATE, LocalDate.now().toString())
            .build()
        assertEquals(ListenableWorker.Result.success(), run<DailySummaryWorker>(data))
        assertEquals(ListenableWorker.Result.success(), run<DailySummaryWorker>(data))
        assertEquals(1, notifications.summaries)

        val next = workManager.getWorkInfosForUniqueWork(ReminderScheduler.summaryName(OWNER_A.userId)).get()
        assertTrue(next.any { it.state == WorkInfo.State.ENQUEUED })
    }

    @Test
    fun schedulingUpdatingAndCancellation() = runBlocking {
        val now = ZonedDateTime.now()
        scheduler.apply(OWNER_A, settings.current(OWNER_A.userId).copy(intervalMinutes = 30), now)

        val periodic = workManager.getWorkInfosForUniqueWork(ReminderScheduler.periodicName(OWNER_A.userId)).get().single()
        assertEquals(TimeUnit.MINUTES.toMillis(30), periodic.periodicityInfo!!.repeatIntervalMillis)
        assertTrue(periodic.constraints.requiresBatteryNotLow())
        assertTrue(periodic.tags.contains(ReminderScheduler.SESSION_TAG))

        // Повторне застосування не дублює підсумок і оновлює інтервал.
        scheduler.apply(OWNER_A, settings.current(OWNER_A.userId).copy(intervalMinutes = 120), now)
        val summaries = workManager.getWorkInfosForUniqueWork(ReminderScheduler.summaryName(OWNER_A.userId)).get()
        assertEquals(1, summaries.count { !it.state.isFinished })
        assertEquals(
            TimeUnit.MINUTES.toMillis(120),
            workManager.getWorkInfosForUniqueWork(ReminderScheduler.periodicName(OWNER_A.userId)).get()
                .single().periodicityInfo!!.repeatIntervalMillis
        )

        // Вимкнення нагадувань скасовує періодичну задачу.
        scheduler.apply(OWNER_A, settings.current(OWNER_A.userId).copy(remindersEnabled = false), now)
        assertEquals(
            WorkInfo.State.CANCELLED,
            workManager.getWorkInfosForUniqueWork(ReminderScheduler.periodicName(OWNER_A.userId)).get().single().state
        )

        // Logout: скасовуються всі задачі сесії.
        scheduler.checkNow(OWNER_A)
        scheduler.cancelAll()
        val active = workManager.getWorkInfosByTag(ReminderScheduler.SESSION_TAG).get().filter { !it.state.isFinished }
        assertTrue(active.isEmpty())
    }

    @Test
    fun dailyProgressUsesOnlyOwnerPetAndDate() = runBlocking {
        repository.addRecord(OWNER_A, "Рекс", ObservationType.FEEDING, 150.0, "")
        repository.addRecord(OWNER_A, "Луна", ObservationType.FEEDING, 90.0, "")
        guard.active.value = OWNER_B
        repository.addRecord(OWNER_B, "Рекс", ObservationType.FEEDING, 500.0, "")
        guard.active.value = OWNER_A
        val yesterday = FeedingStats.dateKey(LocalDate.now().minusDays(1))
        database.observationDao().insert(
            ObservationEntity(petName = "Рекс", type = "FEEDING", value = 300.0, note = "",
                recordedAt = yesterday, ownerId = OWNER_A.userId)
        )

        val progress = FeedingStats.feedingProgress(
            repository.observeRecords(OWNER_A).first(), "Рекс", LocalDate.now(), 400.0
        )
        assertEquals(150.0, progress.eatenGrams, 0.0)
    }
}
