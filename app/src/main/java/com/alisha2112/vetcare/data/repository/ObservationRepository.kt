package com.alisha2112.vetcare.data.repository

import com.alisha2112.vetcare.data.model.ObservationType
import com.alisha2112.vetcare.data.model.VetObservation
import com.alisha2112.vetcare.data.owner.DataOwner
import kotlinx.coroutines.flow.Flow
import java.util.UUID

/**
 * Усі операції виконуються від імені конкретного [DataOwner].
 * Якщо його сесія вже неактивна, читання повертають порожній
 * список, а записи завершуються DataAccessDeniedException.
 */
interface ObservationRepository {

    fun observeRecords(
        owner: DataOwner,
        type: ObservationType? = null
    ): Flow<List<VetObservation>>

    /** Фільтр за типом у Room, пошук за текстом — після розшифрування. */
    fun observeFiltered(
        owner: DataOwner,
        type: ObservationType?,
        query: String
    ): Flow<List<VetObservation>>

    /** @return id запису (наявного — якщо [clientEventId] уже збережено). */
    suspend fun addRecord(
        owner: DataOwner,
        petName: String,
        type: ObservationType,
        value: Double,
        note: String,
        latitude: Double? = null,
        longitude: Double? = null,
        photoPath: String? = null,
        clientEventId: String = UUID.randomUUID().toString()
    ): Long

    /**
     * Редагує кличку, тип, значення та примітку наявного запису [owner].
     * Інші поля (id, власник, дата, GPS, фото, client_event_id) зберігаються.
     *
     * @param note нова примітка; null — залишити збережену без змін
     *   (зокрема недоступну для розшифрування).
     * @return false, якщо запису немає або він належить іншому власнику.
     * @throws DataAccessDeniedException якщо сесія [owner] неактуальна.
     * @throws NoteEncryptionException якщо нову примітку не вдалося зашифрувати.
     */
    suspend fun updateRecord(
        owner: DataOwner,
        id: Long,
        petName: String,
        type: ObservationType,
        value: Double,
        note: String?
    ): Boolean

    suspend fun deleteRecord(owner: DataOwner, id: Long): VetObservation?

    /** @return true, якщо запис відновлено (або він уже існує). */
    suspend fun restoreRecord(owner: DataOwner, record: VetObservation): Boolean
}
