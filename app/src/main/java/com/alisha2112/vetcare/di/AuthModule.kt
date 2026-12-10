package com.alisha2112.vetcare.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStoreFile
import com.alisha2112.vetcare.data.auth.AuthRepository
import com.alisha2112.vetcare.data.auth.DataStoreSessionStorage
import com.alisha2112.vetcare.data.auth.DummyJsonAuthRepository
import com.alisha2112.vetcare.data.auth.SessionStorage
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Qualifier
import javax.inject.Singleton

/** Окремий DataStore `vetcare_session` лише для зашифрованої сесії. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class SessionDataStore

/** DataStore `vetcare_account_prefs`: налаштування окремо за userId. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class AccountPreferencesDataStore

@Module
@InstallIn(SingletonComponent::class)
abstract class AuthModule {

    @Binds
    @Singleton
    abstract fun bindSessionStorage(implementation: DataStoreSessionStorage): SessionStorage

    @Binds
    @Singleton
    abstract fun bindAuthRepository(implementation: DummyJsonAuthRepository): AuthRepository

    companion object {
        @Provides
        @Singleton
        @SessionDataStore
        fun provideSessionDataStore(
            @ApplicationContext context: Context
        ): DataStore<Preferences> =
            PreferenceDataStoreFactory.create(
                // Пошкоджений файл не повинен ламати запуск: сесія просто зникає.
                corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
                produceFile = { context.preferencesDataStoreFile("vetcare_session") }
            )

        @Provides
        @Singleton
        @AccountPreferencesDataStore
        fun provideAccountPreferencesDataStore(
            @ApplicationContext context: Context
        ): DataStore<Preferences> =
            PreferenceDataStoreFactory.create(
                corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
                produceFile = { context.preferencesDataStoreFile("vetcare_account_prefs") }
            )
    }
}
