package com.alisha2112.vetcare

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.alisha2112.vetcare.notifications.NotificationHelper
import com.alisha2112.vetcare.notifications.SessionWorkCoordinator
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

/**
 * WorkManager ініціалізується на вимогу з HiltWorkerFactory
 * (стандартний ініціалізатор вимкнено в маніфесті).
 */
@HiltAndroidApp
class VetCareApplication : Application(), Configuration.Provider {

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    @Inject
    lateinit var notificationHelper: NotificationHelper

    @Inject
    lateinit var sessionWorkCoordinator: SessionWorkCoordinator

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    override fun onCreate() {
        super.onCreate()
        notificationHelper.ensureChannels()
        sessionWorkCoordinator.start()
    }
}
