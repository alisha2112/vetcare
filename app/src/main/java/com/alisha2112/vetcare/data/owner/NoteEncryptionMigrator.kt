package com.alisha2112.vetcare.data.owner

import androidx.room.withTransaction
import com.alisha2112.vetcare.data.local.ObservationDao
import com.alisha2112.vetcare.data.local.VetCareDatabase
import com.alisha2112.vetcare.di.NotesCipher
import com.alisha2112.vetcare.security.TokenCipher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

data class NoteMigrationResult(
    val encrypted: Int,
    val remaining: Int
)

/**
 * Ідемпотентне шифрування старих приміток (note_encrypted = 0).
 *
 * - невеликі пакети за зростанням id (keyset), тож перерване
 *   виконання продовжується з того самого місця;
 * - перед записом шифротекст перевіряється розшифруванням;
 * - оновлення атомарне (примітка + ознака) і умовне: запис змінюється,
 *   лише якщо він досі незашифрований і примітка не змінилась —
 *   це виключає подвійне шифрування та перезапис паралельних змін;
 * - помилка шифрування не змінює рядок (відкритий текст лишається,
 *   а стан підготовки — Failed з можливістю повтору).
 */
@Singleton
class NoteEncryptionMigrator @Inject constructor(
    private val database: VetCareDatabase,
    private val dao: ObservationDao,
    @NotesCipher private val cipher: TokenCipher
) {
    private val mutex = Mutex()

    suspend fun countPending(): Int = dao.countPlainNotes()

    suspend fun migrateAll(batchSize: Int = DEFAULT_BATCH_SIZE): NoteMigrationResult =
        mutex.withLock {
            var encrypted = 0
            var afterId = 0L

            while (true) {
                val batch = dao.findPlainNotes(afterId, batchSize)
                if (batch.isEmpty()) break

                // Шифрування — поза транзакцією бази.
                val prepared = batch.mapNotNull { row ->
                    try {
                        val cipherText = cipher.encrypt(row.note)
                        check(cipher.decrypt(cipherText) == row.note)
                        Triple(row.id, row.note, cipherText)
                    } catch (exception: Exception) {
                        // Рядок лишається незміненим; результат покаже remaining > 0.
                        null
                    }
                }

                database.withTransaction {
                    prepared.forEach { (id, plain, cipherText) ->
                        encrypted += dao.markNoteEncrypted(id, plain, cipherText)
                    }
                }
                afterId = batch.last().id
            }

            val remaining = dao.countPlainNotes()
            NoteMigrationResult(encrypted, remaining)
        }

    private companion object {
        const val DEFAULT_BATCH_SIZE = 50
    }
}
