package com.alisha2112.vetcare.data.owner

import android.content.Context
import com.alisha2112.vetcare.data.local.VetCareDatabase
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

sealed interface PreparationState {
    data object Idle : PreparationState
    data object Preparing : PreparationState
    data object Ready : PreparationState
    data object Failed : PreparationState
}

/**
 * Підготовка локальних даних перед відкриттям журналу:
 * міграція схеми Room → шифрування старих приміток →
 * очищення залишків відкритого тексту у WAL/вільних сторінках.
 *
 * Запускається керовано (без WorkManager) і не паралельно:
 * повторні [start] під час роботи ігноруються, після помилки
 * доступний [retry]. Стан Ready встановлюється лише тоді,
 * коли не залишилося жодної незашифрованої примітки.
 */
@Singleton
class LocalDataPreparation @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: VetCareDatabase,
    private val migrator: NoteEncryptionMigrator
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    private val _state = MutableStateFlow<PreparationState>(PreparationState.Idle)
    val state: StateFlow<PreparationState> = _state.asStateFlow()

    private val cleanupMarker: File
        get() = File(context.noBackupFilesDir, CLEANUP_MARKER)

    /** Ідемпотентний запуск: нічого не робить, якщо вже йде або завершено. */
    fun start() {
        if (_state.compareAndSet(PreparationState.Idle, PreparationState.Preparing)) {
            scope.launch { run() }
        }
    }

    fun retry() {
        if (_state.compareAndSet(PreparationState.Failed, PreparationState.Preparing)) {
            scope.launch { run() }
        }
    }

    private suspend fun run() = mutex.withLock {
        _state.value = try {
            withContext(Dispatchers.IO) { prepare() }
            PreparationState.Ready
        } catch (exception: CancellationException) {
            _state.value = PreparationState.Failed
            throw exception
        } catch (exception: Exception) {
            // Деталі не логуються: можуть містити фрагменти даних.
            PreparationState.Failed
        }
    }

    private suspend fun prepare() {
        // Перше відкриття бази виконує міграції схеми.
        database.openHelper.writableDatabase

        if (migrator.countPending() > 0) {
            // Маркер створюється ДО першого оновлення, щоб після
            // переривання очищення залишків виконалося при повторі.
            cleanupMarker.createNewFile()
        }

        val result = migrator.migrateAll()
        check(result.remaining == 0) { "Не всі примітки зашифровано" }

        if (cleanupMarker.exists()) {
            DatabaseResidueCleaner.clean(database)
            cleanupMarker.delete()
        }
    }

    private companion object {
        const val CLEANUP_MARKER = "notes_plaintext_cleanup_pending"
    }
}
