package com.alisha2112.vetcare.data.owner

import androidx.room.withTransaction
import com.alisha2112.vetcare.data.local.ObservationDao
import com.alisha2112.vetcare.data.local.VetCareDatabase
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Явне перенесення записів, створених до впровадження облікових
 * записів (owner_id IS NULL), до поточного акаунта.
 * Лише за підтвердженням користувача; уже прив'язані записи
 * ніколи не переприв'язуються.
 */
@Singleton
class LegacyRecordsClaimer @Inject constructor(
    private val database: VetCareDatabase,
    private val dao: ObservationDao,
    private val guard: DataAccessGuard
) {
    private val mutex = Mutex()

    suspend fun countUnowned(owner: DataOwner): Int {
        if (!guard.isActive(owner)) return 0
        return dao.countUnowned()
    }

    /** @return кількість прив'язаних записів (0 — якщо вже нічого переносити). */
    suspend fun claim(owner: DataOwner): Int = mutex.withLock {
        // Оренда сесії: logout не завершиться посеред перенесення.
        guard.withAccess(owner) {
            database.withTransaction { dao.claimUnowned(owner.userId) }
        }
    }
}
