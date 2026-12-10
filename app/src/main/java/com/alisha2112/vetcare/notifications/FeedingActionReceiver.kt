package com.alisha2112.vetcare.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.await
import com.alisha2112.vetcare.notifications.work.ReminderScheduler
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Неекспортований приймач дій сповіщення. Сам нічого не зберігає:
 * закриває сповіщення і надійно передає дію воркеру (WorkManager
 * переживе завершення процесу). goAsync() утримує приймач до
 * підтвердження постановки задачі в чергу.
 */
@AndroidEntryPoint
class FeedingActionReceiver : BroadcastReceiver() {

    @Inject
    lateinit var scheduler: ReminderScheduler

    @Inject
    lateinit var notifications: NotificationHelper

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action?.takeIf { it == ACTION_FED || it == ACTION_SNOOZE } ?: return
        val userId = intent.getLongExtra(EXTRA_USER_ID, -1L)
        val loginId = intent.getStringExtra(EXTRA_LOGIN_ID)
        val eventId = intent.getStringExtra(EXTRA_EVENT_ID)
        if (userId <= 0L || loginId.isNullOrBlank() || eventId.isNullOrBlank()) return

        // Обидві дії закривають сповіщення одразу.
        notifications.cancelReminder()

        val pending = goAsync()
        scope.launch {
            try {
                // Перевірка сесії — у воркері; застаріла дія буде відхилена там.
                scheduler.enqueueAction(action, userId, loginId, eventId).await()
            } catch (_: Exception) {
                // Без логування ідентифікаторів сесії.
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_FED = "com.alisha2112.vetcare.action.FEEDING_DONE"
        const val ACTION_SNOOZE = "com.alisha2112.vetcare.action.FEEDING_SNOOZE"
        const val EXTRA_USER_ID = "user_id"
        const val EXTRA_LOGIN_ID = "login_id"
        const val EXTRA_EVENT_ID = "event_id"

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
