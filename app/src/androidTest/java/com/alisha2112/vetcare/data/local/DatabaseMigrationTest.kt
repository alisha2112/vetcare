package com.alisha2112.vetcare.data.local

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.alisha2112.vetcare.data.model.ObservationType
import com.alisha2112.vetcare.data.owner.LegacyRecordsClaimer
import com.alisha2112.vetcare.data.owner.NoteEncryptionMigrator
import com.alisha2112.vetcare.data.owner.OWNER_A
import com.alisha2112.vetcare.data.owner.TestAccessGuard
import com.alisha2112.vetcare.data.owner.TestNotesKey
import com.alisha2112.vetcare.data.repository.RoomObservationRepository
import com.alisha2112.vetcare.di.DatabaseModule
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Перевірка міграцій Room 1 → 2 → 3 → 4 на окремій тестовій базі
 * (реальна база vetcare.db не використовується).
 */
@RunWith(AndroidJUnit4::class)
class DatabaseMigrationTest {

    private val testDb = "migration-test.db"

    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @get:Rule
    val helper = MigrationTestHelper(
        instrumentation,
        VetCareDatabase::class.java
    )

    // Тестова база не залишається в каталозі застосунку.
    @After
    fun deleteTestDatabase() {
        val context = instrumentation.targetContext
        val lockFile = java.io.File(context.getDatabasePath(testDb).path + ".lck")
        context.deleteDatabase(testDb)
        lockFile.delete()
    }

    private fun SupportSQLiteDatabase.insertV1(
        id: Long,
        petName: String,
        type: String,
        value: Double,
        note: String,
        recordedAt: String
    ) {
        execSQL(
            "INSERT INTO observations (id, pet_name, type, value, note, recorded_at) " +
                    "VALUES (?, ?, ?, ?, ?, ?)",
            arrayOf<Any>(id, petName, type, value, note, recordedAt)
        )
    }

    private fun SupportSQLiteDatabase.insertV1Samples() {
        insertV1(1, "Луна", "SLEEP", 8.5, "Спокійний сон", "20.10.2026")
        insertV1(2, "Рекс", "PULSE", 92.0, "", "21.10.2026")
        insertV1(5, "Мурка", "FEEDING", 120.0, "Корм, \"кома\"", "22.10.2026")
    }

    private fun SupportSQLiteDatabase.columnNames(): List<String> =
        query("PRAGMA table_info(observations)").use { cursor ->
            val nameIndex = cursor.getColumnIndexOrThrow("name")
            buildList {
                while (cursor.moveToNext()) add(cursor.getString(nameIndex))
            }
        }

    private fun SupportSQLiteDatabase.assertV1DataPreserved() {
        query(
            "SELECT id, pet_name, type, value, note, recorded_at " +
                    "FROM observations ORDER BY id"
        ).use { cursor ->
            assertEquals(3, cursor.count)

            cursor.moveToNext()
            assertEquals(1L, cursor.getLong(0))
            assertEquals("Луна", cursor.getString(1))
            assertEquals("SLEEP", cursor.getString(2))
            assertEquals(8.5, cursor.getDouble(3), 0.0)
            assertEquals("Спокійний сон", cursor.getString(4))
            assertEquals("20.10.2026", cursor.getString(5))

            cursor.moveToNext()
            assertEquals(2L, cursor.getLong(0))
            assertEquals("Рекс", cursor.getString(1))
            assertEquals("", cursor.getString(4))

            cursor.moveToNext()
            assertEquals(5L, cursor.getLong(0))
            assertEquals("Корм, \"кома\"", cursor.getString(4))
        }
    }

    @Test
    fun migrate1To2_keepsDataAndAddsNullCoordinates() {
        helper.createDatabase(testDb, 1).use { db ->
            db.insertV1Samples()
            assertFalse(db.columnNames().contains("latitude"))
        }

        // validateDroppedTables + перевірка схеми за 2.json.
        helper.runMigrationsAndValidate(
            testDb, 2, true, DatabaseMigrations.MIGRATION_1_2
        ).use { db ->
            assertTrue(db.columnNames().containsAll(listOf("latitude", "longitude")))
            db.assertV1DataPreserved()

            db.query(
                "SELECT COUNT(*) FROM observations " +
                        "WHERE latitude IS NULL AND longitude IS NULL"
            ).use { cursor ->
                cursor.moveToFirst()
                assertEquals(3, cursor.getInt(0))
            }
        }
    }

    @Test
    fun migrate2To3_keepsCoordinatesAndAddsNullPhotoPath() {
        helper.createDatabase(testDb, 2).use { db ->
            db.execSQL(
                "INSERT INTO observations " +
                        "(id, pet_name, type, value, note, recorded_at, latitude, longitude) " +
                        "VALUES (1, 'Рекс', 'TEMPERATURE', 38.6, 'З GPS', '23.10.2026', 50.4501, 30.5234)"
            )
            db.execSQL(
                "INSERT INTO observations " +
                        "(id, pet_name, type, value, note, recorded_at, latitude, longitude) " +
                        "VALUES (2, 'Луна', 'SLEEP', 7.0, 'Без GPS', '23.10.2026', NULL, NULL)"
            )
        }

        helper.runMigrationsAndValidate(
            testDb, 3, true, DatabaseMigrations.MIGRATION_2_3
        ).use { db ->
            assertTrue(db.columnNames().contains("photo_path"))

            db.query(
                "SELECT id, pet_name, latitude, longitude, photo_path " +
                        "FROM observations ORDER BY id"
            ).use { cursor ->
                assertEquals(2, cursor.count)

                cursor.moveToNext()
                assertEquals(1L, cursor.getLong(0))
                assertEquals("Рекс", cursor.getString(1))
                assertEquals(50.4501, cursor.getDouble(2), 1e-9)
                assertEquals(30.5234, cursor.getDouble(3), 1e-9)
                assertTrue(cursor.isNull(4))

                cursor.moveToNext()
                assertEquals(2L, cursor.getLong(0))
                assertTrue(cursor.isNull(2))
                assertTrue(cursor.isNull(3))
                assertTrue(cursor.isNull(4))
            }
        }
    }

    @Test
    fun migrate3To4_keepsAllFieldsAndAddsOwnerEncryptionAndEventColumns() {
        helper.createDatabase(testDb, 3).use { db ->
            db.execSQL(
                "INSERT INTO observations " +
                        "(id, pet_name, type, value, note, recorded_at, latitude, longitude, photo_path) " +
                        "VALUES (3, 'Рекс', 'PULSE', 92.0, 'Примітка v3', '24.10.2026', " +
                        "50.4501, 30.5234, 'observation_photos/a.jpg')"
            )
            db.execSQL(
                "INSERT INTO observations (id, pet_name, type, value, note, recorded_at) " +
                        "VALUES (9, 'Луна', 'SLEEP', 7.5, '', '25.10.2026')"
            )
        }

        // Перевірка схеми за 4.json (стовпці, DEFAULT, індекси).
        helper.runMigrationsAndValidate(
            testDb, 4, true, DatabaseMigrations.MIGRATION_3_4
        ).use { db ->
            db.query(
                "SELECT id, pet_name, type, value, note, recorded_at, latitude, longitude, " +
                        "photo_path, owner_id, note_encrypted, client_event_id " +
                        "FROM observations ORDER BY id"
            ).use { c ->
                assertEquals(2, c.count)
                c.moveToNext()
                assertEquals(3L, c.getLong(0))
                assertEquals("Рекс", c.getString(1))
                assertEquals("PULSE", c.getString(2))
                assertEquals(92.0, c.getDouble(3), 0.0)
                assertEquals("Примітка v3", c.getString(4))
                assertEquals("24.10.2026", c.getString(5))
                assertEquals(50.4501, c.getDouble(6), 1e-9)
                assertEquals(30.5234, c.getDouble(7), 1e-9)
                assertEquals("observation_photos/a.jpg", c.getString(8))
                assertTrue(c.isNull(9))
                assertEquals(0, c.getInt(10))
                assertTrue(c.isNull(11))

                c.moveToNext()
                assertEquals(9L, c.getLong(0))
                assertTrue(c.isNull(6))
                assertTrue(c.isNull(8))
                assertTrue(c.isNull(9))
            }
            db.query(
                "SELECT name FROM sqlite_master WHERE type = 'index' " +
                        "AND tbl_name = 'observations' ORDER BY name"
            ).use { c ->
                val names = buildList { while (c.moveToNext()) add(c.getString(0)) }
                assertTrue(names.containsAll(listOf(
                    "index_observations_client_event_id",
                    "index_observations_owner_id"
                )))
            }
        }
    }

    @Test
    fun migrate1To4_fullChainThenEncryptClaimAndUse() = runBlocking {
        helper.createDatabase(testDb, 1).use { db ->
            db.insertV1Samples()
        }

        helper.runMigrationsAndValidate(
            testDb, 4, true, *DatabaseMigrations.ALL
        ).use { db ->
            db.assertV1DataPreserved()
        }

        val database = openMigratedDatabase()
        val key = TestNotesKey()
        try {
            val dao = database.observationDao()
            val guard = TestAccessGuard(OWNER_A)
            val repository = RoomObservationRepository(dao, database, key.cipher, guard)

            // До явного перенесення старі записи нікому не видно.
            assertTrue(repository.observeRecords(OWNER_A).first().isEmpty())

            assertEquals(0, NoteEncryptionMigrator(database, dao, key.cipher).migrateAll().remaining)
            assertEquals(3, LegacyRecordsClaimer(database, dao, guard).claim(OWNER_A))

            val records = repository.observeRecords(OWNER_A).first()
            assertEquals(listOf(5L, 2L, 1L), records.map { it.id })
            val sleep = records.single { it.id == 1L }
            assertEquals("Луна", sleep.petName)
            assertEquals(ObservationType.SLEEP, sleep.type)
            assertEquals(8.5, sleep.value, 0.0)
            assertEquals("Спокійний сон", sleep.note)
            assertEquals("20.10.2026", sleep.recordedAt)
            assertNull(sleep.latitude)
            assertNull(sleep.photoPath)
            assertEquals("Корм, \"кома\"", records.single { it.id == 5L }.note)

            // Нові записи та видалення/відновлення після міграції.
            repository.addRecord(
                OWNER_A, "Бім", ObservationType.PULSE, 88.0, "З GPS",
                latitude = 49.8397, longitude = 24.0297,
                photoPath = "observation_photos/11111111-2222-3333-4444-555555555555.jpg"
            )
            repository.addRecord(OWNER_A, "Бім", ObservationType.STEPS, 1234.0, "Крокомір")
            assertEquals(5, repository.observeRecords(OWNER_A).first().size)
            assertEquals(1, repository.observeRecords(OWNER_A, ObservationType.STEPS).first().size)

            val old = repository.deleteRecord(OWNER_A, 2L)
            assertNotNull(old)
            assertTrue(repository.restoreRecord(OWNER_A, old!!))
            assertEquals(old, repository.observeRecords(OWNER_A).first().single { it.id == 2L })
        } finally {
            key.delete()
        }
    }

    @Test
    fun newInstallHasNoAutomaticDemoRecords() = runBlocking {
        deleteTestDatabase()
        val database = openMigratedDatabase()
        database.openHelper.writableDatabase.query("SELECT COUNT(*) FROM observations").use {
            it.moveToFirst()
            assertEquals(0, it.getInt(0))
        }
    }

    // Та сама конфігурація, що й у застосунку (міграції, callback), але окремий файл.
    private fun openMigratedDatabase(): VetCareDatabase =
        DatabaseModule.buildDatabase(instrumentation.targetContext, testDb)
            .also { helper.closeWhenFinished(it) }
}
