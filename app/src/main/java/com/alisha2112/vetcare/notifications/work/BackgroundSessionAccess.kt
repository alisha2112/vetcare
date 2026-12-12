package com.alisha2112.vetcare.notifications.work

import com.alisha2112.vetcare.data.auth.SessionManager
import com.alisha2112.vetcare.data.auth.SessionState
import com.alisha2112.vetcare.data.owner.DataOwner
import com.alisha2112.vetcare.data.owner.LocalDataPreparation
import com.alisha2112.vetcare.data.owner.PreparationState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

sealed interface BackgroundAccess {
    data class Granted(val owner: DataOwner) : BackgroundAccess

    /** Сесія задачі завершена або змінена — задачу треба зупинити без повторів. */
    data object Stale : BackgroundAccess

    /** Тимчасово недоступно (підготовка даних) — можна повторити пізніше. */
    data object NotReady : BackgroundAccess
}

/**
 * Доступ фонової задачі до даних акаунта без відкритої Activity.
 *
 * Під час холодного старту процесу відновлює лише запам'ятовану
 * сесію (без мережі) і запускає підготовку локальних даних.
 * Задача отримує доступ, тільки якщо поточна сесія — саме та
 * (userId + loginId), для якої її заплановано.
 */
interface BackgroundSessionAccess {
    suspend fun acquire(userId: Long, loginId: String): BackgroundAccess
}

@Singleton
class DefaultBackgroundSessionAccess @Inject constructor(
    private val sessionManager: SessionManager,
    private val preparation: LocalDataPreparation
) : BackgroundSessionAccess {

    override suspend fun acquire(userId: Long, loginId: String): BackgroundAccess {
        // Ідемпотентно: якщо сесію вже відновлено (Activity), нічого не робить.
        sessionManager.restore()

        val session = sessionManager.state.value as? SessionState.Authenticated
        if (session == null || session.loginId != loginId || session.userId != userId) {
            return BackgroundAccess.Stale
        }

        preparation.start()
        if (preparation.state.value == PreparationState.Failed) preparation.retry()
        val prepared = withTimeoutOrNull(PREPARATION_TIMEOUT_MS) {
            preparation.state.first { it == PreparationState.Ready || it == PreparationState.Failed }
        }
        return if (prepared == PreparationState.Ready) {
            BackgroundAccess.Granted(DataOwner(userId, loginId))
        } else {
            BackgroundAccess.NotReady
        }
    }

    private companion object {
        const val PREPARATION_TIMEOUT_MS = 60_000L
    }
}
