package com.alisha2112.vetcare.data.repository

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.alisha2112.vetcare.data.local.ObservationEntity
import com.alisha2112.vetcare.data.local.VetCareDatabase
import com.alisha2112.vetcare.data.model.ObservationType
import com.alisha2112.vetcare.data.model.UNAVAILABLE_NOTE
import com.alisha2112.vetcare.data.model.summary
import com.alisha2112.vetcare.data.owner.DataAccessDeniedException
import com.alisha2112.vetcare.data.owner.DataOwner
import com.alisha2112.vetcare.data.owner.FlakyCipher
import com.alisha2112.vetcare.data.owner.OWNER_A
import com.alisha2112.vetcare.data.owner.OWNER_B
import com.alisha2112.vetcare.data.owner.TestAccessGuard
import com.alisha2112.vetcare.data.owner.TestNotesKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class RoomObservationRepositoryTest {

    private lateinit var database: VetCareDatabase
    private lateinit var repository: RoomObservationRepository
    private val guard = TestAccessGuard(OWNER_A)
    private val key = TestNotesKey()
    private val cipher = FlakyCipher(key.cipher)

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            InstrumentationRegistry.getInstrumentation().targetContext,
            VetCareDatabase::class.java
        ).build()

        repository = RoomObservationRepository(database.observationDao(), database, cipher, guard)
    }

    @After
    fun tearDown() {
        database.close()
        key.delete()
    }

    private fun rawRows(): List<ObservationEntity> =
        database.query("SELECT * FROM observations ORDER BY id", null).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(
                        ObservationEntity(
                            id = c.getLong(c.getColumnIndexOrThrow("id")),
                            petName = c.getString(c.getColumnIndexOrThrow("pet_name")),
                            type = c.getString(c.getColumnIndexOrThrow("type")),
                            value = c.getDouble(c.getColumnIndexOrThrow("value")),
                            note = c.getString(c.getColumnIndexOrThrow("note")),
                            recordedAt = c.getString(c.getColumnIndexOrThrow("recorded_at")),
                            latitude = c.getColumnIndexOrThrow("latitude")
                                .let { if (c.isNull(it)) null else c.getDouble(it) },
                            longitude = c.getColumnIndexOrThrow("longitude")
                                .let { if (c.isNull(it)) null else c.getDouble(it) },
                            photoPath = c.getString(c.getColumnIndexOrThrow("photo_path")),
                            ownerId = c.getColumnIndexOrThrow("owner_id")
                                .let { if (c.isNull(it)) null else c.getLong(it) },
                            noteEncrypted = c.getInt(c.getColumnIndexOrThrow("note_encrypted")) == 1,
                            clientEventId = c.getString(c.getColumnIndexOrThrow("client_event_id"))
                        )
                    )
                }
            }
        }

    private suspend fun add(
        owner: DataOwner,
        note: String,
        type: ObservationType = ObservationType.PULSE,
        pet: String = "Рекс"
    ): Long {
        guard.active.value = owner
        return repository.addRecord(owner, pet, type, 90.0, note)
    }

    private suspend fun assertRejected(latitude: Double?, longitude: Double?) {
        try {
            repository.addRecord(
                OWNER_A, "Рекс", ObservationType.PULSE, 90.0, "",
                latitude = latitude, longitude = longitude
            )
            fail("Очікувалась відмова для ($latitude, $longitude)")
        } catch (expected: IllegalArgumentException) {
            // очікувано
        }
    }

    @Test
    fun invalidOrPartialCoordinatesAreRejectedWithoutWriting() = runBlocking {
        assertRejected(50.0, null)
        assertRejected(null, 30.0)
        assertRejected(91.0, 30.0)
        assertRejected(-90.5, 30.0)
        assertRejected(50.0, 180.5)
        assertRejected(Double.NaN, 30.0)

        assertTrue(rawRows().isEmpty())
    }

    @Test
    fun newNoteIsStoredEncryptedAndShownDecrypted() = runBlocking {
        val photo = "observation_photos/11111111-2222-3333-4444-555555555555.jpg"
        repository.addRecord(
            OWNER_A, "  Луна ", ObservationType.TEMPERATURE, 38.7, " Огляд після щеплення ",
            latitude = -90.0, longitude = 180.0, photoPath = photo
        )

        val raw = rawRows().single()
        assertTrue(raw.noteEncrypted)
        assertTrue(raw.note.startsWith("v1:"))
        assertFalse(raw.note.contains("Огляд"))
        assertEquals(OWNER_A.userId, raw.ownerId)
        assertTrue(!raw.clientEventId.isNullOrBlank())

        val saved = repository.observeRecords(OWNER_A).first().single()
        assertEquals("Луна", saved.petName)
        assertEquals("Огляд після щеплення", saved.note)
        assertTrue(saved.noteAvailable)
        assertEquals(-90.0, saved.latitude!!, 0.0)
        assertEquals(180.0, saved.longitude!!, 0.0)
        assertEquals(photo, saved.photoPath)
        assertEquals(SimpleDateFormat("dd.MM.yyyy", Locale("uk")).format(Date()), saved.recordedAt)

        // Нове шифрування того самого тексту дає інший шифротекст (новий IV).
        repository.addRecord(OWNER_A, "Луна", ObservationType.PULSE, 80.0, "Огляд після щеплення")
        val (first, second) = rawRows()
        assertNotEquals(first.note, second.note)
    }

    @Test
    fun encryptionFailureSavesNothing() = runBlocking {
        cipher.allowedEncryptions = 0
        try {
            repository.addRecord(OWNER_A, "Рекс", ObservationType.PULSE, 90.0, "Секрет")
            fail("Очікувалась NoteEncryptionException")
        } catch (expected: NoteEncryptionException) {
            // очікувано
        }
        assertTrue(rawRows().isEmpty())
    }

    @Test
    fun corruptedCiphertextShowsPlaceholderAndKeepsStoredValue() = runBlocking {
        val id = add(OWNER_A, "Справжня примітка")
        val corrupted = rawRows().single().note.dropLast(4) + "AAAA"
        database.openHelper.writableDatabase.execSQL(
            "UPDATE observations SET note = ? WHERE id = ?", arrayOf<Any>(corrupted, id)
        )

        val record = repository.observeRecords(OWNER_A).first().single()
        assertFalse(record.noteAvailable)
        assertEquals(UNAVAILABLE_NOTE, record.note)
        // Шифротекст у базі не замінено заглушкою.
        assertEquals(corrupted, rawRows().single().note)
        // Пошук не знаходить заглушку як текст.
        assertTrue(repository.observeFiltered(OWNER_A, null, "недоступна").first().isEmpty())
    }

    @Test
    fun cyrillicSearchWorksAfterDecryptionWithTypeFilter() = runBlocking {
        add(OWNER_A, "Ранкове ГОДУВАННЯ, апетит добрий", ObservationType.FEEDING)
        add(OWNER_A, "Після годування пульс у нормі", ObservationType.PULSE)
        add(OWNER_A, "Джерело: крокомір", ObservationType.STEPS)
        add(OWNER_B, "годування в іншого власника", ObservationType.FEEDING)
        guard.active.value = OWNER_A

        val all = repository.observeFiltered(OWNER_A, null, "  годування ").first()
        assertEquals(2, all.size)
        val feeding = repository.observeFiltered(OWNER_A, ObservationType.FEEDING, "Годування").first()
        assertEquals(listOf(ObservationType.FEEDING), feeding.map { it.type })
        val steps = repository.observeFiltered(OWNER_A, ObservationType.STEPS, "").first()
        assertEquals(1, steps.size)
    }

    @Test
    fun ownersSeeOnlyTheirRecordsDetailsAndStatistics() = runBlocking {
        add(OWNER_A, "A1", ObservationType.FEEDING)
        add(OWNER_A, "A2", ObservationType.PULSE)
        val bId = add(OWNER_B, "B1", ObservationType.FEEDING)
        val unowned = ObservationEntity(
            petName = "Старий", type = "SLEEP", value = 8.0, note = "legacy",
            recordedAt = "01.01.2026"
        )
        database.observationDao().insert(unowned)

        guard.active.value = OWNER_A
        val aRecords = repository.observeRecords(OWNER_A).first()
        assertEquals(setOf("A1", "A2"), aRecords.map { it.note }.toSet())
        assertEquals(2, aRecords.summary().observationCount)
        // Деталі чужого запису недоступні (запис B не видаляється з-під A).
        assertNull(repository.deleteRecord(OWNER_A, bId))

        guard.active.value = OWNER_B
        val bRecords = repository.observeRecords(OWNER_B).first()
        assertEquals(listOf("B1"), bRecords.map { it.note })
        assertEquals(4, rawRows().size)
    }

    @Test
    fun noAccessWithoutActiveSession() = runBlocking {
        add(OWNER_A, "A1")
        guard.active.value = null

        assertTrue(repository.observeRecords(OWNER_A).first().isEmpty())
        assertDenied { repository.addRecord(OWNER_A, "Рекс", ObservationType.PULSE, 1.0, "x") }
        assertDenied { repository.deleteRecord(OWNER_A, 1L) }
        assertEquals(1, rawRows().size)
    }

    @Test
    fun staleOperationsOfPreviousLoginAreRejected() = runBlocking {
        add(OWNER_A, "A1")
        // Той самий користувач, новий вхід — старий контекст недійсний.
        val relogin = OWNER_A.copy(loginId = "login-a-2")
        guard.active.value = relogin

        assertTrue(repository.observeRecords(OWNER_A).first().isEmpty())
        assertDenied { repository.addRecord(OWNER_A, "Рекс", ObservationType.PULSE, 1.0, "пізній BLE") }
        assertEquals(1, repository.observeRecords(relogin).first().size)

        // Вхід B: пізня операція A не записується від імені B.
        guard.active.value = OWNER_B
        assertDenied { repository.addRecord(OWNER_A, "Рекс", ObservationType.STEPS, 100.0, "пізні кроки") }
        assertTrue(rawRows().none { it.ownerId == OWNER_B.userId })
    }

    @Test
    fun deleteAndUndoKeepEncryptedNoteOwnerEventIdGpsAndPhoto() = runBlocking {
        val photo = "observation_photos/aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee.png"
        repository.addRecord(
            OWNER_A, "Рекс", ObservationType.PULSE, 95.0, "BLE",
            latitude = 49.84, longitude = 24.03, photoPath = photo
        )
        add(OWNER_A, "Крокомір", ObservationType.STEPS)
        val originalRaw = rawRows().first()
        val original = repository.observeRecords(OWNER_A).first().single { it.id == originalRaw.id }

        val deleted = repository.deleteRecord(OWNER_A, original.id)
        assertEquals(original, deleted)
        assertEquals(1, rawRows().size)
        assertNull(repository.deleteRecord(OWNER_A, original.id))

        assertTrue(repository.restoreRecord(OWNER_A, deleted!!))
        assertEquals(originalRaw, rawRows().single { it.id == originalRaw.id })
        assertEquals(original, repository.observeRecords(OWNER_A).first().single { it.id == original.id })
    }

    @Test
    fun undoOfUnavailableNoteKeepsCiphertext() = runBlocking {
        val id = add(OWNER_A, "Буде пошкоджено")
        database.openHelper.writableDatabase.execSQL(
            "UPDATE observations SET note = 'v1:AAAA' WHERE id = ?", arrayOf<Any>(id)
        )
        val deleted = repository.deleteRecord(OWNER_A, id)!!
        assertFalse(deleted.noteAvailable)

        assertTrue(repository.restoreRecord(OWNER_A, deleted))
        assertEquals("v1:AAAA", rawRows().single().note)
    }

    @Test
    fun delayedUndoAfterLogoutOrAccountChangeIsRejected() = runBlocking {
        val id = add(OWNER_A, "A1")
        val deleted = repository.deleteRecord(OWNER_A, id)!!

        guard.active.value = OWNER_B
        assertDenied { repository.restoreRecord(OWNER_A, deleted) }
        // Інший власник не може відновити запис A.
        assertFalse(repository.restoreRecord(OWNER_B, deleted))
        assertTrue(rawRows().isEmpty())

        guard.active.value = null
        assertDenied { repository.restoreRecord(OWNER_A, deleted) }
        assertTrue(rawRows().isEmpty())
    }

    @Test
    fun sameClientEventIsSavedOnce() = runBlocking {
        val first = repository.addRecord(
            OWNER_A, "Рекс", ObservationType.PULSE, 90.0, "BLE", clientEventId = "ble-1"
        )
        val second = repository.addRecord(
            OWNER_A, "Рекс", ObservationType.PULSE, 90.0, "BLE", clientEventId = "ble-1"
        )
        assertEquals(first, second)
        assertEquals(1, rawRows().size)

        // Чужий client_event_id не дає доступу до запису іншого власника.
        guard.active.value = OWNER_B
        assertDenied {
            repository.addRecord(OWNER_B, "Рекс", ObservationType.PULSE, 90.0, "BLE", clientEventId = "ble-1")
        }
    }

    @Test
    fun observedListBecomesEmptyWhenSessionEnds() = runBlocking {
        add(OWNER_A, "A1")
        val flow = repository.observeRecords(OWNER_A)
        assertEquals(1, flow.first().size)
        guard.active.value = OWNER_B
        assertTrue(flow.first().isEmpty())
    }

    @Test
    fun accountSwitchWaitsForActiveWriteAndThenRejectsStaleOnes() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        guard.insideLease = {
            entered.complete(Unit)
            release.await()
        }

        val write = async(Dispatchers.IO) {
            repository.addRecord(OWNER_A, "Рекс", ObservationType.PULSE, 90.0, "BLE під час виходу")
        }
        entered.await()
        guard.insideLease = null
        val switch = async(Dispatchers.IO) { guard.switchTo(OWNER_B) }

        // Нові операції A відхиляються, поки перемикання чекає на розпочатий запис.
        withTimeout(5_000) {
            while (true) {
                try {
                    repository.deleteRecord(OWNER_A, 999L)
                    delay(5)
                } catch (expected: DataAccessDeniedException) {
                    break
                }
            }
        }
        assertFalse(switch.isCompleted)
        assertEquals(OWNER_A, guard.active.value)

        release.complete(Unit)
        write.await()
        switch.await()

        // Розпочатий запис завершився від імені A; від імені B нічого не записано.
        assertEquals(listOf(OWNER_A.userId), rawRows().map { it.ownerId })
        assertDenied { repository.addRecord(OWNER_A, "Рекс", ObservationType.STEPS, 10.0, "пізно") }
        assertTrue(repository.observeRecords(OWNER_B).first().isEmpty())
    }

    // ---------- Update ----------

    @Test
    fun editKeepsIdOwnerDateGpsPhotoAndEventId() = runBlocking {
        val photo = "observation_photos/12345678-1234-1234-1234-123456789abc.jpg"
        repository.addRecord(
            OWNER_A, "Рекс", ObservationType.PULSE, 90.0, "Стара примітка",
            latitude = 49.84, longitude = 24.03, photoPath = photo
        )
        val before = rawRows().single()

        assertTrue(
            repository.updateRecord(
                OWNER_A, before.id, "  Луна ", ObservationType.TEMPERATURE, 38.6, "Нова примітка"
            )
        )

        val after = rawRows().single()
        assertEquals(
            before.copy(petName = "Луна", type = "TEMPERATURE", value = 38.6, note = after.note),
            after
        )
        val shown = repository.observeRecords(OWNER_A).first().single()
        assertEquals("Нова примітка", shown.note)
        assertEquals(38.6, shown.value, 0.0)
        // Статистика бачить оновлене значення, а не новий запис.
        assertEquals(1, repository.observeRecords(OWNER_A).first().summary().observationCount)
    }

    @Test
    fun editedNoteIsEncryptedAndUnchangedNoteKeepsCiphertext() = runBlocking {
        val id = add(OWNER_A, "Примітка")
        val originalCipher = rawRows().single().note

        // Текст не змінено (лише пробіли) — шифротекст той самий.
        assertTrue(repository.updateRecord(OWNER_A, id, "Барсик", ObservationType.PULSE, 95.0, " Примітка "))
        assertEquals(originalCipher, rawRows().single().note)
        // null — примітку не чіпаємо.
        assertTrue(repository.updateRecord(OWNER_A, id, "Барсик", ObservationType.PULSE, 96.0, null))
        assertEquals(originalCipher, rawRows().single().note)

        assertTrue(repository.updateRecord(OWNER_A, id, "Барсик", ObservationType.PULSE, 96.0, "Секретна зміна"))
        val raw = rawRows().single()
        assertTrue(raw.noteEncrypted)
        assertTrue(raw.note.startsWith("v1:"))
        assertFalse(raw.note.contains("Секретна"))
        assertNotEquals(originalCipher, raw.note)
        assertEquals("Секретна зміна", repository.observeRecords(OWNER_A).first().single().note)
    }

    @Test
    fun editDoesNotOverwriteUnavailableNoteAndFailedEncryptionChangesNothing() = runBlocking {
        val id = add(OWNER_A, "Буде пошкоджено")
        database.openHelper.writableDatabase.execSQL(
            "UPDATE observations SET note = 'v1:AAAA' WHERE id = ?", arrayOf<Any>(id)
        )
        assertTrue(repository.updateRecord(OWNER_A, id, "Рекс", ObservationType.PULSE, 91.0, "Заміна"))
        assertEquals("v1:AAAA", rawRows().single().note)
        assertEquals(91.0, rawRows().single().value, 0.0)

        val second = add(OWNER_A, "Ціла")
        val before = rawRows().single { it.id == second }
        cipher.allowedEncryptions = 0
        try {
            repository.updateRecord(OWNER_A, second, "Інша", ObservationType.SLEEP, 8.0, "Нова")
            fail("Очікувалась NoteEncryptionException")
        } catch (expected: NoteEncryptionException) {
            // очікувано
        }
        // Транзакцію відкочено: жодне поле не змінилось.
        assertEquals(before, rawRows().single { it.id == second })
    }

    @Test
    fun foreignMissingAndStaleSessionEditsAreRejected() = runBlocking {
        val idA = add(OWNER_A, "A1")
        val beforeA = rawRows().single()

        // Запис A не знайдено від імені B.
        guard.active.value = OWNER_B
        assertFalse(repository.updateRecord(OWNER_B, idA, "Чужий", ObservationType.PULSE, 1.0, "x"))
        // Застарілий контекст A після входу B.
        assertDenied { repository.updateRecord(OWNER_A, idA, "Пізно", ObservationType.PULSE, 1.0, "x") }
        // Новий вхід того самого користувача — старий loginId відхилено.
        guard.active.value = OWNER_A.copy(loginId = "login-a-2")
        assertDenied { repository.updateRecord(OWNER_A, idA, "Пізно", ObservationType.PULSE, 1.0, "x") }
        guard.active.value = null
        assertDenied { repository.updateRecord(OWNER_A, idA, "Пізно", ObservationType.PULSE, 1.0, "x") }

        guard.active.value = OWNER_A
        assertFalse(repository.updateRecord(OWNER_A, idA + 100, "Немає", ObservationType.PULSE, 1.0, "x"))
        assertEquals(listOf(beforeA), rawRows())
    }

    @Test
    fun hardwareStepsRecordKeepsTypeAndValue() = runBlocking {
        val id = add(OWNER_A, "Крокомір", ObservationType.STEPS)

        try {
            repository.updateRecord(OWNER_A, id, "Рекс", ObservationType.STEPS, 5000.0, null)
            fail("Очікувалась відмова змінити значення кроків")
        } catch (expected: IllegalArgumentException) {
            // очікувано
        }
        assertTrue(repository.updateRecord(OWNER_A, id, "Луна", ObservationType.STEPS, 90.0, null))
        assertEquals("STEPS" to "Луна", rawRows().single().let { it.type to it.petName })
    }

    private suspend fun assertDenied(block: suspend () -> Unit) {
        try {
            block()
            fail("Очікувалась DataAccessDeniedException")
        } catch (expected: DataAccessDeniedException) {
            // очікувано
        }
    }
}
