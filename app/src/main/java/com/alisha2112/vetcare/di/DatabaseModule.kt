package com.alisha2112.vetcare.di

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.alisha2112.vetcare.data.local.DatabaseMigrations
import com.alisha2112.vetcare.data.local.ObservationDao
import com.alisha2112.vetcare.data.local.VetCareDatabase
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    const val DATABASE_NAME = "vetcare.db"

    // Автоматичні демонстраційні записи більше не створюються:
    // нові записи з'являються лише від авторизованого власника.
    @Provides
    @Singleton
    fun provideDatabase(
        @ApplicationContext context: Context
    ): VetCareDatabase = buildDatabase(context, DATABASE_NAME)

    /** Єдина конфігурація бази (також для тестів з окремим [name]). */
    fun buildDatabase(context: Context, name: String): VetCareDatabase =
        Room.databaseBuilder(
            context,
            VetCareDatabase::class.java,
            name
        )
            .addMigrations(*DatabaseMigrations.ALL)
            .addCallback(SecureDeleteCallback)
            .build()

    @Provides
    fun provideObservationDao(
        database: VetCareDatabase
    ): ObservationDao = database.observationDao()
}

/**
 * Звільнені сторінки SQLite перезаписуються нулями, щоб старий
 * відкритий текст приміток не залишався у вільних сторінках файлу.
 */
object SecureDeleteCallback : RoomDatabase.Callback() {
    override fun onOpen(db: SupportSQLiteDatabase) {
        db.query("PRAGMA secure_delete = ON").use { it.moveToFirst() }
    }
}
