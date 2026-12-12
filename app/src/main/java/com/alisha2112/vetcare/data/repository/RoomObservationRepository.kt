package com.alisha2112.vetcare.data.repository

import android.database.sqlite.SQLiteConstraintException
import androidx.room.withTransaction
import com.alisha2112.vetcare.data.local.ObservationDao
import com.alisha2112.vetcare.data.local.ObservationEntity
import com.alisha2112.vetcare.data.local.VetCareDatabase
import com.alisha2112.vetcare.data.model.ObservationType
import com.alisha2112.vetcare.data.model.UNAVAILABLE_NOTE
import com.alisha2112.vetcare.data.model.VetObservation
import com.alisha2112.vetcare.data.owner.DataAccessDeniedException
import com.alisha2112.vetcare.data.owner.DataAccessGuard
import com.alisha2112.vetcare.data.owner.DataOwner
import com.alisha2112.vetcare.di.NotesCipher
import com.alisha2112.vetcare.security.TokenCipher
import com.alisha2112.vetcare.security.TokenCipherException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject

/** Примітку не вдалося зашифрувати — запис не збережено. */
class NoteEncryptionException(cause: Throwable) :
    IllegalStateException("Не вдалося зашифрувати примітку", cause)

@OptIn(ExperimentalCoroutinesApi::class)
class RoomObservationRepository @Inject constructor(
    private val dao: ObservationDao,
    private val database: VetCareDatabase,
    @NotesCipher private val cipher: TokenCipher,
    private val guard: DataAccessGuard
) : ObservationRepository {

    // Видалені «сирі» записи для Undo: зберігають шифротекст,
    // owner_id і client_event_id без повторного шифрування.
    // Ключ включає loginId, тож Undo іншого входу неможливе.
    private val deleted = object : LinkedHashMap<Pair<String, Long>, ObservationEntity>() {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<Pair<String, Long>, ObservationEntity>?
        ) = size > MAX_UNDO_ENTRIES
    }

    override fun observeRecords(
        owner: DataOwner,
        type: ObservationType?
    ): Flow<List<VetObservation>> =
        guard.observeActive(owner).flatMapLatest { active ->
            if (!active) {
                flowOf(emptyList())
            } else {
                dao.observeByOwner(owner.userId, type?.name)
                    .map { rows -> rows.map(::decode) }
            }
        }.flowOn(Dispatchers.Default)

    override fun observeFiltered(
        owner: DataOwner,
        type: ObservationType?,
        query: String
    ): Flow<List<VetObservation>> {
        val text = query.trim()
        return observeRecords(owner, type).map { records ->
            if (text.isEmpty()) records
            else records.filter { it.noteAvailable && it.note.contains(text, ignoreCase = true) }
        }.flowOn(Dispatchers.Default)
    }

    override suspend fun addRecord(
        owner: DataOwner,
        petName: String,
        type: ObservationType,
        value: Double,
        note: String,
        latitude: Double?,
        longitude: Double?,
        photoPath: String?,
        clientEventId: String
    ): Long {
        require(
            (latitude == null && longitude == null) ||
                    (
                            latitude != null &&
                                    longitude != null &&
                                    latitude in -90.0..90.0 &&
                                    longitude in -180.0..180.0
                            )
        ) {
            "Некоректні GPS-координати"
        }
        requireActive(owner)

        val date = SimpleDateFormat(
            "dd.MM.yyyy",
            Locale("uk")
        ).format(Date())

        // Шифрування не в UI-потоці; у разі помилки відкритий текст не зберігається.
        val encryptedNote = withContext(Dispatchers.Default) {
            try {
                cipher.encrypt(note.trim())
            } catch (exception: TokenCipherException) {
                throw NoteEncryptionException(exception)
            }
        }

        // Запис — під орендою сесії: logout/зміна акаунта дочекаються його
        // завершення або операцію буде відхилено як застарілу.
        return writeAs(owner) {
            dao.findByClientEventId(clientEventId)?.let { existing ->
                if (existing.ownerId != owner.userId) throw DataAccessDeniedException()
                return@writeAs existing.id
            }

            dao.insert(
                ObservationEntity(
                    petName = petName.trim(),
                    type = type.name,
                    value = value,
                    note = encryptedNote,
                    recordedAt = date,
                    latitude = latitude,
                    longitude = longitude,
                    photoPath = photoPath,
                    ownerId = owner.userId,
                    noteEncrypted = true,
                    clientEventId = clientEventId
                )
            )
        }
    }

    override suspend fun updateRecord(
        owner: DataOwner,
        id: Long,
        petName: String,
        type: ObservationType,
        value: Double,
        note: String?
    ): Boolean {
        require(petName.isNotBlank() && value.isFinite() && value > 0) {
            "Перевірте введені дані"
        }
        requireActive(owner)

        // Читання, перевірки та оновлення — в одній транзакції під орендою сесії:
        // паралельна міграція шифрування чи видалення не змішаються з редагуванням.
        return writeAs(owner) {
            val existing = dao.findById(id, owner.userId) ?: return@writeAs false

            // Тип/значення апаратних записів (кроки) вручну не змінюються.
            val existingType = ObservationType.entries.firstOrNull { it.name == existing.type }
            val hardwareRecord = existingType?.manualEntry == false
            require(
                if (hardwareRecord) type == existingType && value == existing.value
                else type.manualEntry
            ) {
                "Цей тип або значення не можна змінити вручну"
            }

            val (storedNote, encrypted) = resolveNote(existing, note)

            dao.updateEditable(
                id = id,
                ownerId = owner.userId,
                petName = petName.trim(),
                type = type.name,
                value = value,
                note = storedNote,
                noteEncrypted = encrypted
            ) == 1
        }
    }

    /**
     * Нова примітка шифрується лише якщо текст справді змінився.
     * Інакше (null, той самий текст або недоступна для розшифрування
     * примітка) зберігається наявне значення без перешифрування.
     */
    private fun resolveNote(existing: ObservationEntity, note: String?): Pair<String, Boolean> {
        val unchanged = existing.note to existing.noteEncrypted
        val newText = note?.trim() ?: return unchanged

        val currentText = if (existing.noteEncrypted) {
            try {
                cipher.decrypt(existing.note)
            } catch (exception: Exception) {
                // Недоступну примітку не перезаписуємо випадково.
                return unchanged
            }
        } else {
            existing.note
        }
        if (currentText.trim() == newText) return unchanged

        val cipherText = try {
            cipher.encrypt(newText)
        } catch (exception: TokenCipherException) {
            throw NoteEncryptionException(exception)
        }
        return cipherText to true
    }

    override suspend fun deleteRecord(
        owner: DataOwner,
        id: Long
    ): VetObservation? {
        val entity = guard.withAccess(owner) {
            database.withTransaction {
                val record = dao.findById(id, owner.userId)
                    ?: return@withTransaction null
                dao.deleteById(id, owner.userId)
                record
            }?.also { record ->
                synchronized(deleted) { deleted[owner.loginId to id] = record }
            }
        } ?: return null

        return withContext(Dispatchers.Default) { decode(entity) }
    }

    override suspend fun restoreRecord(
        owner: DataOwner,
        record: VetObservation
    ): Boolean {
        val key = owner.loginId to record.id
        val entity = synchronized(deleted) { deleted[key] } ?: return false
        if (entity.ownerId != owner.userId) return false

        val restored = writeAs(owner) {
            val eventId = entity.clientEventId
            if (eventId != null && dao.findByClientEventId(eventId) != null) {
                return@writeAs true
            }
            // id міг бути зайнятий новим записом — тоді новий id,
            // решта полів (зокрема шифротекст) без змін.
            val toInsert = if (dao.idExists(entity.id)) entity.copy(id = 0L) else entity
            try {
                dao.insert(toInsert)
                true
            } catch (exception: SQLiteConstraintException) {
                false
            }
        }
        if (restored) synchronized(deleted) { deleted.remove(key) }
        return restored
    }

    /** Room-транзакція під орендою сесії власника. */
    private suspend fun <T> writeAs(owner: DataOwner, block: suspend () -> T): T =
        guard.withAccess(owner) { database.withTransaction { block() } }

    private fun requireActive(owner: DataOwner) {
        if (!guard.isActive(owner)) throw DataAccessDeniedException()
    }

    private fun decode(entity: ObservationEntity): VetObservation {
        if (!entity.noteEncrypted) return entity.toModel()

        return try {
            entity.toModel(note = cipher.decrypt(entity.note))
        } catch (exception: Exception) {
            // Будь-яка помилка розшифрування: шифротекст у базі не змінюється.
            entity.toModel(note = UNAVAILABLE_NOTE, noteAvailable = false)
        }
    }

    private companion object {
        const val MAX_UNDO_ENTRIES = 32
    }
}
