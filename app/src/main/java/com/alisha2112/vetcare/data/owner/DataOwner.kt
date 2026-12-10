package com.alisha2112.vetcare.data.owner

import com.alisha2112.vetcare.data.auth.SessionManager
import com.alisha2112.vetcare.data.auth.SessionState
import com.alisha2112.vetcare.data.auth.StaleSessionException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Незмінний контекст власника даних: userId облікового запису
 * та loginId конкретного входу. Операція, захоплена під час
 * входу A, не виконається після виходу або входу B (навіть того
 * самого користувача — у нового входу інший loginId).
 */
data class DataOwner(
    val userId: Long,
    val loginId: String
) {
    override fun toString(): String = "DataOwner(userId=$userId)"
}

/** Операцію відхилено: сесію завершено/змінено або дані ще не підготовлено. */
class DataAccessDeniedException :
    IllegalStateException("Доступ до локальних даних заборонено")

interface DataAccessGuard {

    /** Власник поточної сесії або null без авторизації. */
    fun current(): DataOwner?

    /** true, лише якщо [owner] досі є поточною сесією і дані підготовлено. */
    fun isActive(owner: DataOwner): Boolean

    fun observeActive(owner: DataOwner): Flow<Boolean>

    /**
     * Виконує [block] під орендою сесії [owner]: logout або зміна акаунта
     * дочекаються завершення [block], а після їх початку нові виклики
     * відхиляються. Усередині — лише локальні сховища.
     *
     * @throws DataAccessDeniedException якщо сесія неактуальна або дані не підготовлено.
     */
    suspend fun <T> withAccess(owner: DataOwner, block: suspend () -> T): T
}

@Singleton
class SessionDataAccessGuard @Inject constructor(
    private val sessionManager: SessionManager,
    private val preparation: LocalDataPreparation
) : DataAccessGuard {

    override fun current(): DataOwner? =
        (sessionManager.state.value as? SessionState.Authenticated)
            ?.let { DataOwner(it.userId, it.loginId) }

    override fun isActive(owner: DataOwner): Boolean =
        sessionManager.state.value.matches(owner) &&
                preparation.state.value == PreparationState.Ready

    override fun observeActive(owner: DataOwner): Flow<Boolean> =
        combine(sessionManager.state, preparation.state) { session, prepared ->
            session.matches(owner) && prepared == PreparationState.Ready
        }.distinctUntilChanged()

    override suspend fun <T> withAccess(owner: DataOwner, block: suspend () -> T): T {
        if (preparation.state.value != PreparationState.Ready) throw DataAccessDeniedException()
        return try {
            sessionManager.withSessionLease(owner.loginId, owner.userId, block)
        } catch (exception: StaleSessionException) {
            throw DataAccessDeniedException()
        }
    }

    private fun SessionState.matches(owner: DataOwner): Boolean =
        this is SessionState.Authenticated &&
                loginId == owner.loginId &&
                userId == owner.userId
}
