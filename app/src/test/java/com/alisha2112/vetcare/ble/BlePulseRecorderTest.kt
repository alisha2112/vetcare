package com.alisha2112.vetcare.ble

import com.alisha2112.vetcare.data.owner.DataOwner
import com.alisha2112.vetcare.data.model.ObservationType
import com.alisha2112.vetcare.data.model.VetObservation
import com.alisha2112.vetcare.data.repository.ObservationRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class BlePulseRecorderTest {

    private val OWNER = DataOwner(userId = 1L, loginId = "login-a")

    private data class SavedRecord(
        val petName: String,
        val type: ObservationType,
        val value: Double,
        val note: String
    )

    private class FakeRepository : ObservationRepository {
        val records = mutableListOf<SavedRecord>()
        var shouldFail = false
        var writeGate: CompletableDeferred<Unit>? = null
        val owners = mutableListOf<DataOwner>()
        val eventIds = mutableListOf<String>()

        override fun observeRecords(
            owner: DataOwner,
            type: ObservationType?
        ): Flow<List<VetObservation>> = flowOf(emptyList())

        override fun observeFiltered(
            owner: DataOwner,
            type: ObservationType?,
            query: String
        ): Flow<List<VetObservation>> = flowOf(emptyList())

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
            owners.add(owner)
            eventIds.add(clientEventId)
            writeGate?.await()

            if (shouldFail) {
                throw IllegalStateException("Database error")
            }

            records.add(
                SavedRecord(petName, type, value, note)
            )
            return records.size.toLong()
        }

        override suspend fun updateRecord(
            owner: DataOwner,
            id: Long,
            petName: String,
            type: ObservationType,
            value: Double,
            note: String?
        ) = false

        override suspend fun deleteRecord(
            owner: DataOwner,
            id: Long
        ): VetObservation? = null

        override suspend fun restoreRecord(
            owner: DataOwner,
            record: VetObservation
        ) = false
    }

    @Test
    fun savesCorrectPulseRecord() = runTest {
        val repository = FakeRepository()
        val recorder = BlePulseRecorder(repository)

        val result = recorder.save(
            OWNER,
            petName = "  Барсик  ",
            pulse = 75,
            deviceName = "BLE Sensor",
            measurementId = 1L
        )

        assertEquals(PulseSaveResult.Saved, result)
        assertEquals(1, repository.records.size)

        val saved = repository.records.single()

        assertEquals("Барсик", saved.petName)
        assertEquals(ObservationType.PULSE, saved.type)
        assertEquals(75.0, saved.value, 0.0)
        assertTrue(saved.note.contains("BLE Sensor"))
    }

    @Test
    fun rejectsInvalidMeasurements() = runTest {
        val repository = FakeRepository()
        val recorder = BlePulseRecorder(repository)

        val blankName = recorder.save(
            OWNER,
            "", 75, "Sensor", 1L
        )

        val missingPulse = recorder.save(
            OWNER,
            "Барсик", null, "Sensor", 2L
        )

        val invalidId = recorder.save(
            OWNER,
            "Барсик", 75, "Sensor", 0L
        )

        assertTrue(blankName is PulseSaveResult.Invalid)
        assertTrue(missingPulse is PulseSaveResult.Invalid)
        assertTrue(invalidId is PulseSaveResult.Invalid)
        assertTrue(repository.records.isEmpty())
    }

    @Test
    fun doesNotSaveSameMeasurementTwice() = runTest {
        val repository = FakeRepository()
        val recorder = BlePulseRecorder(repository)

        val first = recorder.save(
            OWNER,
            "Барсик", 75, "Sensor", 10L
        )

        val second = recorder.save(
            OWNER,
            "Барсик", 75, "Sensor", 10L
        )

        assertEquals(PulseSaveResult.Saved, first)
        assertEquals(PulseSaveResult.AlreadySaved, second)
        assertEquals(1, repository.records.size)
    }

    @Test
    fun samePulseWithNewMeasurementIdCanBeSaved() = runTest {
        val repository = FakeRepository()
        val recorder = BlePulseRecorder(repository)

        recorder.save(OWNER, "Барсик", 75, "Sensor", 10L)
        recorder.save(OWNER, "Барсик", 75, "Sensor", 11L)

        assertEquals(2, repository.records.size)
    }

    @Test
    fun failedWriteCanBeRetried() = runTest {
        val repository = FakeRepository()
        val recorder = BlePulseRecorder(repository)

        repository.shouldFail = true

        try {
            recorder.save(OWNER, "Барсик", 75, "Sensor", 20L)
            fail("Очікувалася помилка запису")
        } catch (expected: IllegalStateException) {
            // Помилка репозиторію має бути передана викликачу.
        }

        repository.shouldFail = false

        val result = recorder.save(
            OWNER,
            "Барсик", 75, "Sensor", 20L
        )

        assertEquals(PulseSaveResult.Saved, result)
        assertEquals(1, repository.records.size)
        // Повтор того самого вимірювання — той самий client_event_id.
        assertEquals(1, repository.eventIds.distinct().size)
        assertEquals(OWNER, repository.owners.last())
    }

    @Test
    fun concurrentRequestsSaveOnlyOneRecord() = runTest {
        val repository = FakeRepository()
        val recorder = BlePulseRecorder(repository)
        val gate = CompletableDeferred<Unit>()

        repository.writeGate = gate

        val first = async(start = CoroutineStart.UNDISPATCHED) {
            recorder.save(OWNER, "Барсик", 75, "Sensor", 30L)
        }

        val second = async(start = CoroutineStart.UNDISPATCHED) {
            recorder.save(OWNER, "Барсик", 75, "Sensor", 30L)
        }

        gate.complete(Unit)

        assertEquals(PulseSaveResult.Saved, first.await())
        assertEquals(
            PulseSaveResult.AlreadySaved,
            second.await()
        )
        assertEquals(1, repository.records.size)
    }
}
