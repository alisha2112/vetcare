package com.alisha2112.vetcare.data.owner

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.alisha2112.vetcare.createTestDataStoreContext
import com.alisha2112.vetcare.data.local.ObservationEntity
import com.alisha2112.vetcare.data.local.VetCareDatabase
import com.alisha2112.vetcare.di.SecureDeleteCallback
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Міграція шифрування старих приміток, явне перенесення записів
 * без власника та стан підготовки локальних даних.
 */
@RunWith(AndroidJUnit4::class)
class LocalDataProtectionTest {

    private lateinit var database: VetCareDatabase
    private val key = TestNotesKey()
    private val cipher = FlakyCipher(key.cipher)
    private val guard = TestAccessGuard(OWNER_A)

    private val legacyNotes = (1..7).map { "Стара примітка №$it, «лапки», 🐾" } + ""

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            InstrumentationRegistry.getInstrumentation().targetContext,
            VetCareDatabase::class.java
        ).addCallback(SecureDeleteCallback).build()

        runBlocking {
            legacyNotes.forEach { note ->
                database.observationDao().insert(
                    ObservationEntity(
                        petName = "Луна", type = "SLEEP", value = 8.0,
                        note = note, recordedAt = "20.10.2026"
                    )
                )
            }
        }
    }

    @After
    fun tearDown() {
        database.close()
        key.delete()
    }

    private fun migrator(batch: FlakyCipher = cipher) =
        NoteEncryptionMigrator(database, database.observationDao(), batch)

    private fun storedNotes(): List<Pair<String, Boolean>> =
        database.query("SELECT note, note_encrypted FROM observations ORDER BY id", null).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0) to (c.getInt(1) == 1)) }
        }

    private fun assertAllEncryptedAndDecryptable() {
        val stored = storedNotes()
        assertTrue(stored.all { (note, encrypted) -> encrypted && note.startsWith("v1:") })
        assertEquals(legacyNotes, stored.map { key.cipher.decrypt(it.first) })
    }

    @Test
    fun legacyNotesAreEncryptedInBatchesAndRerunDoesNothing() = runBlocking {
        val result = migrator().migrateAll(batchSize = 3)
        assertEquals(NoteMigrationResult(encrypted = legacyNotes.size, remaining = 0), result)
        assertAllEncryptedAndDecryptable()

        val before = storedNotes()
        assertEquals(NoteMigrationResult(0, 0), migrator().migrateAll(batchSize = 3))
        assertEquals(before, storedNotes())
    }

    @Test
    fun interruptedMigrationKeepsDataAndResumes() = runBlocking {
        cipher.allowedEncryptions = 4
        val partial = migrator().migrateAll(batchSize = 3)
        assertEquals(4, partial.encrypted)
        assertEquals(legacyNotes.size - 4, partial.remaining)

        // Незашифровані рядки не змінені й не втрачені.
        val stored = storedNotes()
        assertEquals(legacyNotes.size, stored.size)
        assertEquals(legacyNotes.drop(4), stored.filterNot { it.second }.map { it.first })

        cipher.allowedEncryptions = Int.MAX_VALUE
        assertEquals(0, migrator().migrateAll(batchSize = 3).remaining)
        assertAllEncryptedAndDecryptable()
    }

    @Test
    fun concurrentRunsDoNotDoubleEncrypt() = runBlocking {
        val first = migrator()
        val second = migrator() // окремий екземпляр — інший Mutex
        val results = listOf(
            async(Dispatchers.IO) { first.migrateAll(batchSize = 2) },
            async(Dispatchers.IO) { second.migrateAll(batchSize = 2) }
        ).awaitAll()

        assertEquals(legacyNotes.size, results.sumOf { it.encrypted })
        assertAllEncryptedAndDecryptable()
    }

    @Test
    fun preparationFailsOnEncryptionErrorAndSucceedsOnRetry() = runBlocking {
        cipher.allowedEncryptions = 0
        val preparation = LocalDataPreparation(createTestDataStoreContext(), database, migrator())

        preparation.start()
        withTimeout(10_000) { preparation.state.first { it == PreparationState.Failed } }
        assertEquals(legacyNotes, storedNotes().map { it.first })

        cipher.allowedEncryptions = Int.MAX_VALUE
        preparation.retry()
        withTimeout(10_000) { preparation.state.first { it == PreparationState.Ready } }
        assertAllEncryptedAndDecryptable()

        // Повторний start після Ready нічого не запускає.
        preparation.start()
        assertEquals(PreparationState.Ready, preparation.state.value)
    }

    @Test
    fun claimIsExplicitAtomicAndNotRepeated() = runBlocking {
        val claimer = LegacyRecordsClaimer(database, database.observationDao(), guard)
        assertEquals(legacyNotes.size, claimer.countUnowned(OWNER_A))

        // «Пізніше»: нічого не змінюється, пропозиція доступна наступному входу.
        guard.active.value = OWNER_B
        assertEquals(legacyNotes.size, claimer.countUnowned(OWNER_B))

        guard.active.value = OWNER_A
        assertEquals(legacyNotes.size, claimer.claim(OWNER_A))
        assertEquals(0, claimer.claim(OWNER_A))

        guard.active.value = OWNER_B
        assertEquals(0, claimer.countUnowned(OWNER_B))
        assertEquals(0, claimer.claim(OWNER_B))
        assertEquals(legacyNotes.size, database.observationDao().observeByOwner(OWNER_A.userId).first().size)
        assertTrue(database.observationDao().observeByOwner(OWNER_B.userId).first().isEmpty())
    }

    @Test
    fun staleOrConcurrentClaimDoesNotBindTwice() = runBlocking {
        val claimer = LegacyRecordsClaimer(database, database.observationDao(), guard)

        guard.active.value = OWNER_B
        try {
            claimer.claim(OWNER_A)
            fail("Очікувалась DataAccessDeniedException")
        } catch (expected: DataAccessDeniedException) {
            // очікувано
        }
        assertEquals(legacyNotes.size, database.observationDao().countUnowned())

        val results = List(4) { async(Dispatchers.IO) { claimer.claim(OWNER_B) } }.awaitAll()
        assertEquals(listOf(legacyNotes.size, 0, 0, 0), results.sortedDescending())
    }
}
