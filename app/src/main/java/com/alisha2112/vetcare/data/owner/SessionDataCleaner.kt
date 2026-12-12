package com.alisha2112.vetcare.data.owner

import com.alisha2112.vetcare.data.auth.SessionManager
import com.alisha2112.vetcare.data.auth.SessionState
import com.alisha2112.vetcare.data.export.ObservationCsvExporter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Після завершення або зміни сесії видаляє тимчасові файли,
 * прив'язані до попереднього входу (експортований CSV).
 */
@Singleton
class SessionDataCleaner @Inject constructor(
    private val sessionManager: SessionManager,
    private val csvExporter: ObservationCsvExporter
) {
    private val started = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun start() {
        if (!started.compareAndSet(false, true)) return
        scope.launch {
            sessionManager.state
                .map { (it as? SessionState.Authenticated)?.loginId }
                .distinctUntilChanged()
                // Викликається після публікації нового стану: експорти попередньої
                // сесії вже записані (оренда), тож їх гарантовано буде видалено.
                .collect {
                    // Актуальний вхід читається в момент очищення, а не з події:
                    // запізніле очищення не видалить експорт нового акаунта.
                    val current = (sessionManager.state.value as? SessionState.Authenticated)?.loginId
                    runCatching { csvExporter.clearExportsExcept(current) }
                }
        }
    }
}
