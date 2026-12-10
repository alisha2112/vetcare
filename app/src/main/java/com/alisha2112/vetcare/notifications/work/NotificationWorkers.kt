package com.alisha2112.vetcare.notifications.work

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.alisha2112.vetcare.data.model.ObservationType
import com.alisha2112.vetcare.data.owner.DataAccessDeniedException
import com.alisha2112.vetcare.data.owner.DataAccessGuard
import com.alisha2112.vetcare.data.owner.DataOwner
import com.alisha2112.vetcare.data.repository.ObservationRepository
import com.alisha2112.vetcare.notifications.FeedingActionReceiver
import com.alisha2112.vetcare.notifications.FeedingStats
import com.alisha2112.vetcare.notifications.NotificationHelper
import com.alisha2112.vetcare.notifications.NotificationSettingsRepository
import com.alisha2112.vetcare.notifications.work.ReminderScheduler.Companion.KEY_ACTION
import com.alisha2112.vetcare.notifications.work.ReminderScheduler.Companion.KEY_EVENT_ID
import com.alisha2112.vetcare.notifications.work.ReminderScheduler.Companion.KEY_FROM_SNOOZE
import com.alisha2112.vetcare.notifications.work.ReminderScheduler.Companion.KEY_ALERTS_ONLY
import com.alisha2112.vetcare.notifications.work.ReminderScheduler.Companion.KEY_LOGIN_ID
import com.alisha2112.vetcare.notifications.work.ReminderScheduler.Companion.KEY_SUMMARY_DATE
import com.alisha2112.vetcare.notifications.work.ReminderScheduler.Companion.KEY_USER_ID
import com.alisha2112.vetcare.notifications.work.ReminderScheduler.Companion.MAX_ATTEMPTS
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import java.time.LocalDate
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

/**
 * Спільна логіка воркерів: доступ лише для сесії, під яку задачу
 * заплановано; застаріла сесія — failure без повторів; тимчасові
 * помилки — retry з обмеженням [MAX_ATTEMPTS].
 */
abstract class SessionBoundWorker(
    context: Context,
    params: WorkerParameters,
    private val access: BackgroundSessionAccess
) : CoroutineWorker(context, params) {

    protected abstract suspend fun run(owner: DataOwner): Result

    /** Застаріла періодична задача зупиняється, а не повторюється щоперіоду. */
    protected open fun onStale() = Unit

    final override suspend fun doWork(): Result {
        val userId = inputData.getLong(KEY_USER_ID, -1L)
        val loginId = inputData.getString(KEY_LOGIN_ID)
        if (userId <= 0L || loginId.isNullOrBlank()) return Result.failure()

        return try {
            when (val granted = access.acquire(userId, loginId)) {
                is BackgroundAccess.Granted -> run(granted.owner)
                BackgroundAccess.Stale -> {
                    onStale()
                    Result.failure()
                }
                BackgroundAccess.NotReady -> retryOrFail()
            }
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: DataAccessDeniedException) {
            // Сесія завершилась під час роботи: результат не застосовується.
            Result.failure()
        } catch (exception: Exception) {
            retryOrFail()
        }
    }

    protected fun retryOrFail(): Result =
        if (runAttemptCount + 1 >= MAX_ATTEMPTS) onAttemptsExhausted() else Result.retry()

    /** Усі спроби вичерпано (сесія актуальна, але дані недоступні або сталася помилка). */
    protected open fun onAttemptsExhausted(): Result = Result.failure()

    protected fun inputOwner(): DataOwner? {
        val userId = inputData.getLong(KEY_USER_ID, -1L)
        val loginId = inputData.getString(KEY_LOGIN_ID)
        return if (userId > 0L && !loginId.isNullOrBlank()) DataOwner(userId, loginId) else null
    }
}

/** Перевірка денної норми годування та порогів (періодично, «зараз» або після «пізніше»). */
@HiltWorker
class FeedingCheckWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    access: BackgroundSessionAccess,
    private val repository: ObservationRepository,
    private val settingsRepository: NotificationSettingsRepository,
    private val notifications: NotificationHelper,
    private val guard: DataAccessGuard
) : SessionBoundWorker(context, params, access) {

    override fun onStale() {
        WorkManager.getInstance(applicationContext).cancelWorkById(id)
    }

    override suspend fun run(owner: DataOwner): Result {
        val settings = settingsRepository.current(owner.userId)
        val runtime = settingsRepository.runtime(owner.userId)
        val fromSnooze = inputData.getBoolean(KEY_FROM_SNOOZE, false)
        val nowMillis = System.currentTimeMillis()
        if (fromSnooze) settingsRepository.setSnoozedUntil(owner.userId, 0L)
        // Періодичне нагадування не дублює відкладене.
        val snoozed = !fromSnooze && nowMillis < runtime.snoozedUntilMillis

        val today = LocalDate.now()
        val records = repository.observeRecords(owner).first()

        // Сповіщення публікуються лише в межах актуальної сесії.
        val alertsOnly = inputData.getBoolean(KEY_ALERTS_ONLY, false)

        guard.withAccess(owner) {
            if (settings.feedingConfigured && !alertsOnly) {
                val progress = FeedingStats.feedingProgress(
                    records, settings.petName, today, settings.dailyNormGrams
                )
                notifications.showFeedingProgress(settings.petName, progress)
                if (progress.reached) {
                    notifications.cancelReminder()
                } else if (!snoozed) {
                    notifications.showFeedingReminder(owner, settings.petName, progress, settings.portionGrams)
                }
            }

            val alerts = FeedingStats.thresholdAlerts(records, settings, today, runtime.lastAlertedRecordId)
            alerts.forEach { notifications.showThresholdAlert(settings.petName, it) }
            alerts.maxOfOrNull { it.recordId }?.let {
                settingsRepository.setLastAlertedRecordId(owner.userId, it)
            }
        }
        // Відсутній дозвіл на сповіщення — не помилка: без повторів.
        return Result.success()
    }
}

/** Дії зі сповіщення «Нагодувала» / «Нагадати пізніше». */
@HiltWorker
class FeedingActionWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    access: BackgroundSessionAccess,
    private val repository: ObservationRepository,
    private val settingsRepository: NotificationSettingsRepository,
    private val notifications: NotificationHelper,
    private val scheduler: ReminderScheduler,
    private val guard: DataAccessGuard
) : SessionBoundWorker(context, params, access) {

    override suspend fun run(owner: DataOwner): Result {
        val eventId = inputData.getString(KEY_EVENT_ID) ?: return Result.failure()
        return when (inputData.getString(KEY_ACTION)) {
            FeedingActionReceiver.ACTION_FED -> fed(owner, eventId)
            FeedingActionReceiver.ACTION_SNOOZE -> snooze(owner)
            else -> Result.failure()
        }
    }

    private suspend fun fed(owner: DataOwner, eventId: String): Result {
        val settings = settingsRepository.current(owner.userId)
        if (!settings.feedingConfigured) return Result.failure()

        // client_event_id з ідентифікатора події: повторне натискання — той самий запис.
        repository.addRecord(
            owner = owner,
            petName = settings.petName,
            type = ObservationType.FEEDING,
            value = settings.portionGrams,
            note = "Джерело: сповіщення «Нагодувала».",
            clientEventId = "notification-feed-$eventId"
        )

        val records = repository.observeRecords(owner, ObservationType.FEEDING).first()
        val progress = FeedingStats.feedingProgress(
            records, settings.petName, LocalDate.now(), settings.dailyNormGrams
        )
        guard.withAccess(owner) {
            notifications.cancelReminder()
            notifications.showFeedingProgress(settings.petName, progress)
        }
        return Result.success()
    }

    private suspend fun snooze(owner: DataOwner): Result {
        guard.withAccess(owner) {
            settingsRepository.setSnoozedUntil(
                owner.userId,
                System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(ReminderScheduler.SNOOZE_MINUTES)
            )
            scheduler.snooze(owner)
            notifications.cancelReminder()
        }
        return Result.success()
    }
}

/** Щоденний підсумок (~21:00 за локальним часом, без гарантії точної хвилини). */
@HiltWorker
class DailySummaryWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    access: BackgroundSessionAccess,
    private val repository: ObservationRepository,
    private val settingsRepository: NotificationSettingsRepository,
    private val notifications: NotificationHelper,
    private val scheduler: ReminderScheduler,
    private val guard: DataAccessGuard
) : SessionBoundWorker(context, params, access) {

    override suspend fun run(owner: DataOwner): Result {
        val settings = settingsRepository.current(owner.userId)
        if (!settings.dailySummaryEnabled || settings.petName.isBlank()) return Result.success()

        // Дата, для якої задачу заплановано (а не дата фактичного запуску після затримки).
        val date = inputData.getString(KEY_SUMMARY_DATE)
            ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            ?: LocalDate.now()
        val records = repository.observeRecords(owner).first()
        val summary = FeedingStats.daySummary(records, settings.petName, date)
        val dateKey = FeedingStats.dateKey(date)

        guard.withAccess(owner) {
            // Не більше одного підсумку за дату, навіть після повтору задачі.
            if (settingsRepository.markSummarySent(owner.userId, dateKey)) {
                notifications.showDailySummary(settings.petName, dateKey, summary)
            }
            scheduler.scheduleNextSummary(owner, ZonedDateTime.now())
        }
        return Result.success()
    }

    /**
     * Підсумок за цю дату пропускається, але ланцюжок не обривається:
     * наступний підсумок планується (один запуск на добу, без нескінченних повторів).
     * Логаут скасовує його разом з іншими задачами сесії.
     */
    override fun onAttemptsExhausted(): Result {
        val owner = inputOwner() ?: return Result.failure()
        scheduler.scheduleNextSummary(owner, ZonedDateTime.now())
        return Result.success()
    }
}
