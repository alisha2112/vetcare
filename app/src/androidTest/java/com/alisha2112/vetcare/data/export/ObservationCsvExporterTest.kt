package com.alisha2112.vetcare.data.export

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.alisha2112.vetcare.data.model.ObservationType
import com.alisha2112.vetcare.data.model.VetObservation
import com.alisha2112.vetcare.data.owner.DataAccessDeniedException
import com.alisha2112.vetcare.data.owner.OWNER_A
import com.alisha2112.vetcare.data.owner.OWNER_B
import com.alisha2112.vetcare.data.owner.TestAccessGuard
import android.net.Uri
import java.io.FileNotFoundException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ObservationCsvExporterTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val guard = TestAccessGuard(OWNER_A)

    private val exporter by lazy {
        ObservationCsvExporter(context, guard)
    }

    private val sample = VetObservation(
        id = 1L, petName = "Рекс", type = ObservationType.PULSE,
        value = 90.0, note = "Примітка", recordedAt = "29.10.2026"
    )

    private fun readable(uri: Uri): Boolean =
        try {
            context.contentResolver.openInputStream(uri)?.use { it.read() }
            true
        } catch (expected: FileNotFoundException) {
            false
        }

    @Test
    fun emptyListProducesOnlyHeader() {
        val csv = exporter.toCsv(emptyList())

        assertEquals(
            "id,petName,type,value,note,recordedAt\n",
            csv
        )
    }

    @Test
    fun csvEscapesCommasQuotesAndNewLines() {
        val record = VetObservation(
            id = 1L,
            petName = "Луна, \"Зірка\"",
            type = ObservationType.TEMPERATURE,
            value = 38.5,
            note = "Рядок 1,\nРядок \"2\"",
            recordedAt = "29.10.2026"
        )

        val csv = exporter.toCsv(listOf(record))

        assertTrue(
            csv.startsWith(
                "id,petName,type,value,note,recordedAt\n"
            )
        )

        assertTrue(
            csv.contains("\"Луна, \"\"Зірка\"\"\"")
        )

        assertTrue(
            csv.contains(
                "\"Рядок 1,\nРядок \"\"2\"\"\""
            )
        )

        assertTrue(csv.contains("TEMPERATURE"))
        assertTrue(csv.contains("38.5"))
        assertTrue(csv.contains("29.10.2026"))
    }

    @Test
    fun unavailableNoteIsExportedEmptyWithoutCiphertextOrPlaceholder() {
        val record = VetObservation(
            id = 2L,
            petName = "Рекс",
            type = ObservationType.PULSE,
            value = 90.0,
            note = "Примітка недоступна",
            recordedAt = "29.10.2026",
            noteAvailable = false
        )

        val csv = exporter.toCsv(listOf(record))

        assertTrue(csv.endsWith("2,Рекс,PULSE,90.0,,29.10.2026\n"))
        assertFalse(csv.contains("недоступна"))
        assertFalse(csv.contains("v1:"))
    }

    // Працює з тимчасовими файлами експорту застосунку (лише CSV-кеш).
    @Test
    fun exportUrisAreUniqueAndCleanupKeepsOnlyCurrentAccount() = runBlocking {
        val a1 = exporter.export(OWNER_A, listOf(sample))
        val a2 = exporter.export(OWNER_A, listOf(sample))
        // Новий експорт — новий URI; старий URI більше нічого не відкриває.
        assertNotEquals(a1, a2)
        assertFalse(readable(a1))
        assertTrue(readable(a2))

        guard.switchTo(OWNER_B)
        try {
            exporter.export(OWNER_A, listOf(sample))
            fail("Запізнілий експорт A має бути відхилено")
        } catch (expected: DataAccessDeniedException) {
            // очікувано
        }
        val b = exporter.export(OWNER_B, listOf(sample))

        // Очищення після зміни сесії: файл A видалено, актуальний експорт B — ні.
        exporter.clearExportsExcept(OWNER_B.loginId)
        assertFalse(readable(a2))
        assertTrue(readable(b))

        exporter.clearExportsExcept(null)
        assertFalse(readable(b))
    }
}
