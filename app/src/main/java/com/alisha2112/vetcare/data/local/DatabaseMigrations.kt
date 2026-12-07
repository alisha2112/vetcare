
package com.alisha2112.vetcare.data.local
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

object DatabaseMigrations {

    val MIGRATION_1_2 = object : Migration(1, 2) {

        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "ALTER TABLE observations " +
                        "ADD COLUMN latitude REAL"
            )

            db.execSQL(
                "ALTER TABLE observations " +
                        "ADD COLUMN longitude REAL"
            )
        }
    }

    val MIGRATION_2_3 = object : Migration(2, 3) {

        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "ALTER TABLE observations " +
                        "ADD COLUMN photo_path TEXT"
            )
        }
    }

    /**
     * v4: власник запису, ознака шифрування примітки та
     * ідентифікатор клієнтської події. Наявні записи отримують
     * owner_id = NULL і note_encrypted = 0 (шифруються окремо,
     * після міграції схеми); жодні дані не видаляються.
     */
    val MIGRATION_3_4 = object : Migration(3, 4) {

        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE observations ADD COLUMN owner_id INTEGER")
            db.execSQL(
                "ALTER TABLE observations " +
                        "ADD COLUMN note_encrypted INTEGER NOT NULL DEFAULT 0"
            )
            db.execSQL("ALTER TABLE observations ADD COLUMN client_event_id TEXT")
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS index_observations_owner_id " +
                        "ON observations (owner_id)"
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS index_observations_client_event_id " +
                        "ON observations (client_event_id)"
            )
        }
    }

    val ALL = arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
}
