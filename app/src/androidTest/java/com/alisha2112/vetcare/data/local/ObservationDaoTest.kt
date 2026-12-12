package com.alisha2112.vetcare.data.local

import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ObservationDaoTest {

    private lateinit var database: VetCareDatabase
    private lateinit var dao: ObservationDao

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            InstrumentationRegistry.getInstrumentation().targetContext,
            VetCareDatabase::class.java
        ).build()
        dao = database.observationDao()
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun entity(
        owner: Long?,
        type: String = "PULSE",
        note: String = "v1:test",
        eventId: String? = null
    ) = ObservationEntity(
        petName = "Рекс",
        type = type,
        value = 1.0,
        note = note,
        recordedAt = "01.11.2026",
        ownerId = owner,
        noteEncrypted = owner != null,
        clientEventId = eventId
    )

    @Test
    fun ownerQueriesAreIsolatedNewestFirstAndHideUnowned() = runBlocking {
        val a1 = dao.insert(entity(1L, "PULSE"))
        val a2 = dao.insert(entity(1L, "FEEDING"))
        val b1 = dao.insert(entity(2L, "PULSE"))
        dao.insert(entity(null, "PULSE"))

        assertEquals(listOf(a2, a1), dao.observeByOwner(1L).first().map { it.id })
        assertEquals(listOf(a1), dao.observeByOwner(1L, "PULSE").first().map { it.id })
        assertEquals(listOf(b1), dao.observeByOwner(2L).first().map { it.id })

        assertNull(dao.findById(b1, ownerId = 1L))
        assertEquals(0, dao.deleteById(b1, ownerId = 1L))
        assertEquals(1, dao.deleteById(b1, ownerId = 2L))
    }

    @Test
    fun claimBindsOnlyUnownedRows() = runBlocking {
        dao.insert(entity(2L))
        dao.insert(entity(null))
        dao.insert(entity(null))

        assertEquals(2, dao.countUnowned())
        assertEquals(2, dao.claimUnowned(1L))
        assertEquals(0, dao.countUnowned())
        // Повторне перенесення нічого не змінює; запис власника 2 не переприв'язано.
        assertEquals(0, dao.claimUnowned(3L))
        assertEquals(1, dao.observeByOwner(2L).first().size)
        assertEquals(2, dao.observeByOwner(1L).first().size)
    }

    @Test
    fun clientEventIdIsUniqueButNullable() = runBlocking {
        dao.insert(entity(1L, eventId = "evt-1"))
        dao.insert(entity(1L, eventId = null))
        dao.insert(entity(null, eventId = null))
        try {
            dao.insert(entity(2L, eventId = "evt-1"))
            fail("Очікувалось порушення UNIQUE")
        } catch (expected: SQLiteConstraintException) {
            // очікувано
        }
        assertEquals(1L, dao.findByClientEventId("evt-1")!!.ownerId)
    }

    @Test
    fun updateChangesOnlyEditableFieldsOfOwnRecord() = runBlocking {
        val original = entity(1L, eventId = "evt-edit").copy(
            latitude = 49.84, longitude = 24.03, photoPath = "observation_photos/p.jpg"
        )
        val id = dao.insert(original)

        val updated = dao.updateEditable(
            id = id, ownerId = 1L, petName = "Луна", type = "TEMPERATURE",
            value = 38.5, note = "v1:new", noteEncrypted = true
        )

        assertEquals(1, updated)
        assertEquals(
            original.copy(
                id = id, petName = "Луна", type = "TEMPERATURE", value = 38.5, note = "v1:new"
            ),
            dao.findById(id, 1L)
        )
        // Редагування не створює новий рядок.
        assertEquals(1, dao.observeByOwner(1L).first().size)
    }

    @Test
    fun updateOfForeignOrMissingRecordChangesNothing() = runBlocking {
        val id = dao.insert(entity(2L))
        val before = dao.findById(id, 2L)

        assertEquals(0, dao.updateEditable(id, 1L, "Чужий", "PULSE", 2.0, "v1:x", true))
        assertEquals(0, dao.updateEditable(id + 100, 2L, "Немає", "PULSE", 2.0, "v1:x", true))
        assertEquals(before, dao.findById(id, 2L))
    }

    @Test
    fun conditionalEncryptionUpdateIsAppliedOnce() = runBlocking {
        val id = dao.insert(entity(null, note = "Відкрита примітка"))

        assertEquals(1, dao.countPlainNotes())
        assertEquals(0, dao.markNoteEncrypted(id, "Інший текст", "v1:x"))
        assertEquals(1, dao.markNoteEncrypted(id, "Відкрита примітка", "v1:first"))
        // Повтор не шифрує вдруге.
        assertEquals(0, dao.markNoteEncrypted(id, "Відкрита примітка", "v1:second"))
        assertEquals(0, dao.countPlainNotes())
        assertTrue(dao.findPlainNotes(0L, 10).isEmpty())
    }
}
