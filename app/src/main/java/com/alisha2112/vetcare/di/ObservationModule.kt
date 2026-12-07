package com.alisha2112.vetcare.di

import android.content.Context
import androidx.work.WorkManager
import com.alisha2112.vetcare.notifications.work.BackgroundSessionAccess
import com.alisha2112.vetcare.notifications.work.DefaultBackgroundSessionAccess
import dagger.Provides
import dagger.hilt.android.qualifiers.ApplicationContext
import com.alisha2112.vetcare.data.owner.DataAccessGuard
import com.alisha2112.vetcare.data.owner.SessionDataAccessGuard
import com.alisha2112.vetcare.data.repository.ObservationRepository
import com.alisha2112.vetcare.data.repository.RoomObservationRepository
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class ObservationModule {
    @Binds
    @Singleton
    abstract fun bindRepository(
        implementation: RoomObservationRepository
    ): ObservationRepository

    @Binds
    abstract fun bindDataAccessGuard(
        implementation: SessionDataAccessGuard
    ): DataAccessGuard

    @Binds
    abstract fun bindBackgroundSessionAccess(
        implementation: DefaultBackgroundSessionAccess
    ): BackgroundSessionAccess

    companion object {
        // Лінивий доступ (Provider): WorkManager не ініціалізується під час старту Application.
        @Provides
        fun provideWorkManager(@ApplicationContext context: Context): WorkManager =
            WorkManager.getInstance(context)
    }
}
