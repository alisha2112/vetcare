package com.alisha2112.vetcare.notifications

import com.alisha2112.vetcare.data.auth.SessionManager
import com.alisha2112.vetcare.data.auth.SessionState
import com.alisha2112.vetcare.data.owner.DataOwner
import com.alisha2112.vetcare.notifications.work.ReminderScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNot
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Узгоджує фонові задачі та сповіщення з сесією:
 * - завершення/зміна сесії → скасування всіх задач сесії та сповіщень;
 * - вхід або відновлення запам'ятованої сесії → планування за
 *   налаштуваннями цього акаунта.
 *
 * Стан публікується SessionManager уже після завершення операцій
 * під орендою, тож скасування відбувається після останнього
 * сповіщення попередньої сесії.
 */
@Singleton
class SessionWorkCoordinator @Inject constructor(
    private val sessionManager: SessionManager,
    private val scheduler: ReminderScheduler,
    private val settingsRepository: NotificationSettingsRepository,
    private val notifications: NotificationHelper
) {
    private val started = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun start() {
        if (!started.compareAndSet(false, true)) return
        scope.launch {
            sessionManager.state
                // До завершення відновлення нічого не робимо (і не ініціалізуємо WorkManager).
                .filterNot { it == SessionState.Restoring }
                .map { (it as? SessionState.Authenticated)?.let { s -> DataOwner(s.userId, s.loginId) } }
                .distinctUntilChanged()
                .collect { owner ->
                    runCatching {
                        if (owner == null) {
                            scheduler.cancelAll()
                            notifications.cancelAll()
                        } else {
                            scheduler.apply(owner, settingsRepository.current(owner.userId))
                        }
                    }
                }
        }
    }
}
