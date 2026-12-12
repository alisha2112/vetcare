package com.alisha2112.vetcare.data.owner

import com.alisha2112.vetcare.data.local.VetCareDatabase

/**
 * Прибирання залишків відкритого тексту після шифрування приміток:
 * перенесення WAL у основний файл зі скороченням WAL до нуля та
 * VACUUM (перебудова файлу без вільних сторінок; разом із
 * PRAGMA secure_delete звільнений вміст перезаписується).
 *
 * Обмеження: це не шифрування всієї бази. Фізичні копії на флеш-пам'яті
 * (wear-leveling), резервні копії ОС, раніше експортовані CSV та
 * інші копії поза застосунком цим методом не видаляються.
 */
object DatabaseResidueCleaner {

    fun clean(database: VetCareDatabase) {
        val db = database.openHelper.writableDatabase
        checkpoint(db)
        db.execSQL("VACUUM")
        checkpoint(db)
    }

    private fun checkpoint(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
    }
}
