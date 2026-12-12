package com.alisha2112.vetcare.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/**
 * Усі запити журналу обмежені власником (owner_id).
 * Записи з owner_id IS NULL доступні лише запитам міграції
 * шифрування та явного перенесення (claim).
 */
@Dao
interface ObservationDao {

    @Query(
        """
        SELECT * FROM observations
        WHERE owner_id = :ownerId
          AND (:type IS NULL OR type = :type)
        ORDER BY id DESC
        """
    )
    fun observeByOwner(
        ownerId: Long,
        type: String? = null
    ): Flow<List<ObservationEntity>>

    @Query("SELECT * FROM observations WHERE id = :id AND owner_id = :ownerId LIMIT 1")
    suspend fun findById(id: Long, ownerId: Long): ObservationEntity?

    @Query("SELECT EXISTS(SELECT 1 FROM observations WHERE id = :id)")
    suspend fun idExists(id: Long): Boolean

    @Query("SELECT * FROM observations WHERE client_event_id = :clientEventId LIMIT 1")
    suspend fun findByClientEventId(clientEventId: String): ObservationEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(record: ObservationEntity): Long

    @Query("DELETE FROM observations WHERE id = :id AND owner_id = :ownerId")
    suspend fun deleteById(id: Long, ownerId: Long): Int

    /**
     * Оновлює лише поля, доступні для редагування. id, owner_id, дата,
     * координати, фото та client_event_id не змінюються.
     *
     * @return кількість оновлених рядків (0 — запису немає або він чужий).
     */
    @Query(
        """
        UPDATE observations
        SET pet_name = :petName, type = :type, value = :value,
            note = :note, note_encrypted = :noteEncrypted
        WHERE id = :id AND owner_id = :ownerId
        """
    )
    suspend fun updateEditable(
        id: Long,
        ownerId: Long,
        petName: String,
        type: String,
        value: Double,
        note: String,
        noteEncrypted: Boolean
    ): Int

    // --- Записи без власника (legacy) ---

    @Query("SELECT COUNT(*) FROM observations WHERE owner_id IS NULL")
    suspend fun countUnowned(): Int

    /** Прив'язує лише записи без власника; вже прив'язані не змінюються. */
    @Query("UPDATE observations SET owner_id = :ownerId WHERE owner_id IS NULL")
    suspend fun claimUnowned(ownerId: Long): Int

    // --- Міграція шифрування приміток ---

    @Query(
        """
        SELECT * FROM observations
        WHERE note_encrypted = 0 AND id > :afterId
        ORDER BY id
        LIMIT :limit
        """
    )
    suspend fun findPlainNotes(afterId: Long, limit: Int): List<ObservationEntity>

    /**
     * Умовне оновлення: спрацьовує лише якщо запис досі містить
     * той самий відкритий текст. Захищає від подвійного шифрування
     * і від перезапису паралельних змін.
     */
    @Query(
        """
        UPDATE observations
        SET note = :cipherText, note_encrypted = 1
        WHERE id = :id AND note_encrypted = 0 AND note = :plainText
        """
    )
    suspend fun markNoteEncrypted(id: Long, plainText: String, cipherText: String): Int

    @Query("SELECT COUNT(*) FROM observations WHERE note_encrypted = 0")
    suspend fun countPlainNotes(): Int
}
