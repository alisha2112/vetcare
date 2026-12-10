package com.alisha2112.vetcare.notifications.work

import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.Operation
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.alisha2112.vetcare.data.owner.DataOwner
import com.alisha2112.vetcare.notifications.DailySummarySchedule
import com.alisha2112.vetcare.notifications.NotificationSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

/** Стан задачі для інтерфейсу. [nextRunMillis] — орієнтовний, не гарантований. */
data class ScheduledWorkStatus(
    val state: WorkInfo.State?,
    val nextRunMillis: Long?
)

data class NotificationWorkStatus(
    val reminders: ScheduledWorkStatus,
    val summary: ScheduledWorkStatus
)

/**
 * Планування фонових задач акаунта. Кожна задача отримує userId і loginId
 * у вхідних даних та тег [SESSION_TAG]: після logout усі вони скасовуються.
 *
 * WorkManager отримується ліниво: Application не ініціалізує його під час старту.
 */
@Singleton
class ReminderScheduler @Inject constructor(
    private val workManagerProvider: Provider<WorkManager>
) {
    private val workManager: WorkManager get() = workManagerProvider.get()

    fun apply(owner: DataOwner, settings: NotificationSettings, now: ZonedDateTime = ZonedDateTime.now()) {
        if (settings.remindersEnabled && settings.feedingConfigured) {
            val request = PeriodicWorkRequestBuilder<FeedingCheckWorker>(
                settings.intervalMinutes.toLong(), TimeUnit.MINUTES
            )
                .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_SECONDS, TimeUnit.SECONDS)
                .setInputData(ownerData(owner))
                .addTag(SESSION_TAG)
                .build()
            // UPDATE: зміна інтервалу без скасування поточного виконання.
            workManager.enqueueUniquePeriodicWork(
                periodicName(owner.userId), ExistingPeriodicWorkPolicy.UPDATE, request
            )
        } else {
            workManager.cancelUniqueWork(periodicName(owner.userId))
            workManager.cancelUniqueWork(snoozeName(owner.userId))
        }

        if (settings.dailySummaryEnabled && settings.petName.isNotBlank()) {
            // KEEP: уже запланований підсумок не дублюється.
            enqueueSummary(owner, now, ExistingWorkPolicy.KEEP)
        } else {
            workManager.cancelUniqueWork(summaryName(owner.userId))
        }
    }

    /** Наступний підсумок після поточного (з воркера підсумку). */
    fun scheduleNextSummary(owner: DataOwner, now: ZonedDateTime = ZonedDateTime.now()) =
        enqueueSummary(owner, now, ExistingWorkPolicy.APPEND_OR_REPLACE)

    private fun enqueueSummary(owner: DataOwner, now: ZonedDateTime, policy: ExistingWorkPolicy) {
        val next = DailySummarySchedule.nextRun(now)
        val request = OneTimeWorkRequestBuilder<DailySummaryWorker>()
            .setInitialDelay(DailySummarySchedule.delayUntilNext(now).toMillis(), TimeUnit.MILLISECONDS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_SECONDS, TimeUnit.SECONDS)
            .setInputData(
                Data.Builder().putAll(ownerData(owner))
                    .putString(KEY_SUMMARY_DATE, next.toLocalDate().toString())
                    .build()
            )
            .addTag(SESSION_TAG)
            .build()
        workManager.enqueueUniqueWork(summaryName(owner.userId), policy, request)
    }

    /** «Перевірити зараз»: без обмежень і без затримки. */
    fun checkNow(owner: DataOwner) {
        val request = OneTimeWorkRequestBuilder<FeedingCheckWorker>()
            .setInputData(ownerData(owner))
            .addTag(SESSION_TAG)
            .build()
        workManager.enqueueUniqueWork(checkNowName(owner.userId), ExistingWorkPolicy.REPLACE, request)
    }

    /**
     * Перевірка лише порогів одразу після збереження температури чи пульсу
     * (без нагадувань про годування). Задачі виконуються послідовно,
     * тож одне спостереження не дає двох попереджень.
     */
    fun checkThresholds(owner: DataOwner) {
        val request = OneTimeWorkRequestBuilder<FeedingCheckWorker>()
            .setInputData(Data.Builder().putAll(ownerData(owner)).putBoolean(KEY_ALERTS_ONLY, true).build())
            .addTag(SESSION_TAG)
            .build()
        workManager.enqueueUniqueWork(thresholdCheckName(owner.userId), ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    /** Повтор нагадування через 10 хвилин; новий «пізніше» замінює попередній. */
    fun snooze(owner: DataOwner) {
        val request = OneTimeWorkRequestBuilder<FeedingCheckWorker>()
            .setInitialDelay(SNOOZE_MINUTES, TimeUnit.MINUTES)
            .setInputData(
                Data.Builder().putAll(ownerData(owner)).putBoolean(KEY_FROM_SNOOZE, true).build()
            )
            .addTag(SESSION_TAG)
            .build()
        workManager.enqueueUniqueWork(snoozeName(owner.userId), ExistingWorkPolicy.REPLACE, request)
    }

    /** Дія зі сповіщення: одна робота на подію (KEEP — повторне натискання не дублює). */
    fun enqueueAction(action: String, userId: Long, loginId: String, eventId: String): Operation {
        val request = OneTimeWorkRequestBuilder<FeedingActionWorker>()
            .setInputData(
                workDataOf(
                    KEY_USER_ID to userId,
                    KEY_LOGIN_ID to loginId,
                    KEY_ACTION to action,
                    KEY_EVENT_ID to eventId
                )
            )
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_SECONDS, TimeUnit.SECONDS)
            .addTag(SESSION_TAG)
            .build()
        return workManager.enqueueUniqueWork("feeding-action-$eventId", ExistingWorkPolicy.KEEP, request)
    }

    /** Скасовує всі задачі сесії (logout, завершення чи зміна акаунта). */
    fun cancelAll() {
        workManager.cancelAllWorkByTag(SESSION_TAG)
    }

    fun observeStatus(userId: Long): Flow<NotificationWorkStatus> =
        combine(
            workManager.getWorkInfosForUniqueWorkFlow(periodicName(userId)).map { it.toStatus() },
            workManager.getWorkInfosForUniqueWorkFlow(summaryName(userId)).map { it.toStatus() }
        ) { reminders, summary -> NotificationWorkStatus(reminders, summary) }

    private fun List<WorkInfo>.toStatus(): ScheduledWorkStatus {
        val info = firstOrNull { !it.state.isFinished } ?: lastOrNull()
        val next = info?.takeIf { !it.state.isFinished }?.nextScheduleTimeMillis
            ?.takeIf { it in 1 until Long.MAX_VALUE }
        return ScheduledWorkStatus(info?.state, next)
    }

    companion object {
        const val SESSION_TAG = "vetcare-session-work"
        const val KEY_USER_ID = "user_id"
        const val KEY_LOGIN_ID = "login_id"
        const val KEY_ACTION = "action"
        const val KEY_EVENT_ID = "event_id"
        const val KEY_FROM_SNOOZE = "from_snooze"
        const val KEY_ALERTS_ONLY = "alerts_only"
        const val KEY_SUMMARY_DATE = "summary_date"
        const val SNOOZE_MINUTES = 10L
        const val BACKOFF_SECONDS = 30L
        /** Після стількох спроб тимчасова помилка стає failure. */
        const val MAX_ATTEMPTS = 3

        fun periodicName(userId: Long) = "feeding-check-$userId"
        fun checkNowName(userId: Long) = "feeding-check-now-$userId"
        fun thresholdCheckName(userId: Long) = "threshold-check-$userId"
        fun snoozeName(userId: Long) = "feeding-snooze-$userId"
        fun summaryName(userId: Long) = "daily-summary-$userId"

        fun ownerData(owner: DataOwner): Data =
            workDataOf(KEY_USER_ID to owner.userId, KEY_LOGIN_ID to owner.loginId)
    }
}
