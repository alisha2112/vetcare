package com.alisha2112.vetcare.data.export

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import com.alisha2112.vetcare.data.model.VetObservation
import com.alisha2112.vetcare.data.owner.DataAccessDeniedException
import com.alisha2112.vetcare.data.owner.DataAccessGuard
import com.alisha2112.vetcare.data.owner.DataOwner
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Експорт CSV у тимчасовий файл для поширення через FileProvider.
 *
 * Кожен експорт — у новому каталозі `exports/<сесія>/<uuid>/`, тож URI
 * ніколи не перевикористовується: отримувач старого URI не відкриє
 * пізніший файл (зокрема іншого власника). Файл пишеться під орендою
 * сесії, тому logout дочекається запису, а очищення після нього
 * гарантовано видалить файл.
 */
@Singleton
class ObservationCsvExporter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val guard: DataAccessGuard
) {

    /** @throws DataAccessDeniedException якщо сесія [owner] уже неактуальна. */
    suspend fun export(
        owner: DataOwner,
        records: List<VetObservation>
    ): Uri = guard.withAccess(owner) {
        withContext(Dispatchers.IO) {
            // Попередні експорти цього ж входу більше не потрібні.
            val sessionDirectory = sessionDirectory(owner.loginId)
            sessionDirectory.deleteRecursively()

            val exportDirectory = File(sessionDirectory, UUID.randomUUID().toString())
            if (!exportDirectory.mkdirs()) {
                throw IOException("Не вдалося створити папку експорту")
            }

            val csvFile = File(exportDirectory, FILE_NAME)
            csvFile.writeText(
                text = toCsv(records),
                charset = Charsets.UTF_8
            )

            FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                csvFile
            )
        }
    }

    fun toCsv(records: List<VetObservation>): String =
        buildString {
            appendLine(
                "id,petName,type,value,note,recordedAt"
            )

            records.forEach { record ->
                val columns = listOf(
                    record.id.toString(),
                    record.petName,
                    record.type.name,
                    record.value.toString(),
                    // Недоступна примітка не експортується (ні шифротекст, ні заглушка).
                    if (record.noteAvailable) record.note else "",
                    record.recordedAt
                )

                appendLine(
                    columns.joinToString(",") { column ->
                        escapeCsv(column)
                    }
                )
            }
        }

    /**
     * Видаляє тимчасові CSV-файли всіх сесій, крім [currentLoginId]
     * (викликається після завершення/зміни сесії). Актуальний експорт
     * нового входу не зачіпається. Копії, вже передані в інші
     * застосунки, відкликати неможливо.
     */
    suspend fun clearExportsExcept(currentLoginId: String?) = withContext(Dispatchers.IO) {
        val keep = currentLoginId?.let { sessionDirectory(it).name }
        exportsRoot().listFiles()
            ?.filter { it.name != keep }
            ?.forEach { it.deleteRecursively() }
    }

    private fun exportsRoot() = File(context.filesDir, "exports")

    // Ім'я каталогу — хеш loginId (сам ідентифікатор входу у файловій системі не зберігається).
    private fun sessionDirectory(loginId: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(loginId.toByteArray())
        val name = digest.take(8).joinToString("") { "%02x".format(it) }
        return File(exportsRoot(), name)
    }

    private companion object {
        const val FILE_NAME = "vetcare_observations.csv"
    }

    private fun escapeCsv(value: String): String {
        val needsQuotes = value.any {
            it == ',' ||
                    it == '"' ||
                    it == '\n' ||
                    it == '\r'
        }

        if (!needsQuotes) return value

        return "\"" +
                value.replace("\"", "\"\"") +
                "\""
    }
}
