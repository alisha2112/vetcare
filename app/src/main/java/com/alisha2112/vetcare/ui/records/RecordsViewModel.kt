package com.alisha2112.vetcare.ui.records

import com.alisha2112.vetcare.data.owner.DataAccessDeniedException
import com.alisha2112.vetcare.data.owner.DataAccessGuard
import com.alisha2112.vetcare.data.owner.DataOwner
import kotlinx.coroutines.flow.flowOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.alisha2112.vetcare.data.model.ObservationType
import com.alisha2112.vetcare.data.model.VetObservation
import com.alisha2112.vetcare.data.repository.ObservationRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import com.alisha2112.vetcare.notifications.work.ReminderScheduler
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import android.net.Uri
import com.alisha2112.vetcare.data.export.ObservationCsvExporter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

data class AddObservationUiState(
    val isSaving: Boolean = false,
    val saved: Boolean = false,
    val error: String? = null
)
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@HiltViewModel
class RecordsViewModel @Inject constructor(
    private val repository: ObservationRepository,
    private val csvExporter: ObservationCsvExporter,
    private val accessGuard: DataAccessGuard,
    private val reminderScheduler: ReminderScheduler
) : ViewModel() {

    // Власник захоплюється один раз: ViewModel створюється в області
    // конкретного входу, тож стан ніколи не містить записів іншого акаунта.
    private val owner: DataOwner? = accessGuard.current()

    private val _addState =
        MutableStateFlow(AddObservationUiState())

    val addState = _addState.asStateFlow()

    fun clearAddResult() {
        if (!_addState.value.isSaving) {
            _addState.value = AddObservationUiState()
        }
    }
    private val _selectedType =
        MutableStateFlow<ObservationType?>(null)

    val selectedType: StateFlow<ObservationType?> =
        _selectedType.asStateFlow()

    private val _searchQuery = MutableStateFlow("")

    val searchQuery: StateFlow<String> =
        _searchQuery.asStateFlow()

    val allRecords: StateFlow<List<VetObservation>> =
        (owner?.let { repository.observeRecords(it) } ?: flowOf(emptyList())).stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            emptyList()
        )

    val filteredRecords: StateFlow<List<VetObservation>> =
        combine(
            selectedType,
            searchQuery
        ) { type, query ->
            type to query.trim()
        }.flatMapLatest { (type, query) ->
            owner?.let { repository.observeFiltered(it, type, query) }
                ?: flowOf(emptyList())
        }.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            emptyList()
        )
    private val _isExporting = MutableStateFlow(false)

    val isExporting: StateFlow<Boolean> =
        _isExporting.asStateFlow()

    fun selectType(type: ObservationType?) {
        _selectedType.value = type
    }

    fun updateSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun clearSearchQuery() {
        _searchQuery.value = ""
    }

    fun addRecord(
        petName: String,
        type: ObservationType,
        value: Double,
        note: String,
        latitude: Double? = null,
        longitude: Double? = null,
        photoPath: String? = null
    ) {
        if (
            _addState.value.isSaving ||
            _addState.value.saved
        ) return

        if (
            petName.isBlank() ||
            !value.isFinite() ||
            value <= 0
        ) {
            _addState.value = AddObservationUiState(
                error = "Перевірте введені дані"
            )
            return
        }

        val validCoordinates =
            (latitude == null && longitude == null) ||
                    (
                            latitude != null &&
                                    longitude != null &&
                                    latitude in -90.0..90.0 &&
                                    longitude in -180.0..180.0
                            )

        if (!validCoordinates) {
            _addState.value = AddObservationUiState(
                error = "Некоректні GPS-координати"
            )
            return
        }

        _addState.value = AddObservationUiState(
            isSaving = true
        )

        val currentOwner = owner
        if (currentOwner == null) {
            _addState.value = AddObservationUiState(error = NO_ACCESS)
            return
        }

        viewModelScope.launch {
            try {
                repository.addRecord(
                    owner = currentOwner,
                    petName = petName,
                    type = type,
                    value = value,
                    note = note,
                    latitude = latitude,
                    longitude = longitude,
                    photoPath = photoPath
                )

                _addState.value = AddObservationUiState(
                    saved = true
                )

                // Пороги перевіряються одразу, а не лише періодичною задачею.
                if (type == ObservationType.TEMPERATURE || type == ObservationType.PULSE) {
                    runCatching { reminderScheduler.checkThresholds(currentOwner) }
                }

            } catch (exception: CancellationException) {
                _addState.value = AddObservationUiState()
                throw exception

            } catch (exception: DataAccessDeniedException) {
                _addState.value = AddObservationUiState(error = NO_ACCESS)

            } catch (exception: Exception) {
                _addState.value = AddObservationUiState(
                    error = "Не вдалося зберегти спостереження. " +
                            "Спробуйте ще раз."
                )
            }
        }
    }

    private val _editState = MutableStateFlow(AddObservationUiState())

    /** Стан редагування: окремий від створення, щоб діалоги не впливали один на одного. */
    val editState = _editState.asStateFlow()

    fun clearEditResult() {
        if (!_editState.value.isSaving) {
            _editState.value = AddObservationUiState()
        }
    }

    /**
     * Зберігає зміни запису [id]. [note] = null — примітку не змінювати.
     * Повторні натискання під час збереження ігноруються; сповіщення
     * про пороги не надсилаються повторно (редагування не є новою подією).
     */
    fun updateRecord(
        id: Long,
        petName: String,
        type: ObservationType,
        value: Double,
        note: String?
    ) {
        if (_editState.value.isSaving || _editState.value.saved) return

        if (petName.isBlank() || !value.isFinite() || value <= 0) {
            _editState.value = AddObservationUiState(error = "Перевірте введені дані")
            return
        }

        val currentOwner = owner
        if (currentOwner == null) {
            _editState.value = AddObservationUiState(error = NO_ACCESS)
            return
        }

        _editState.value = AddObservationUiState(isSaving = true)

        viewModelScope.launch {
            _editState.value = try {
                val updated = repository.updateRecord(
                    owner = currentOwner,
                    id = id,
                    petName = petName,
                    type = type,
                    value = value,
                    note = note
                )
                if (updated) {
                    AddObservationUiState(saved = true)
                } else {
                    AddObservationUiState(error = "Запис не знайдено або видалено")
                }
            } catch (exception: CancellationException) {
                _editState.value = AddObservationUiState()
                throw exception
            } catch (exception: DataAccessDeniedException) {
                AddObservationUiState(error = NO_ACCESS)
            } catch (exception: IllegalArgumentException) {
                AddObservationUiState(error = "Перевірте введені дані")
            } catch (exception: Exception) {
                AddObservationUiState(
                    error = "Не вдалося зберегти зміни. Спробуйте ще раз."
                )
            }
        }
    }

    fun deleteRecord(
        id: Long,
        onDeleted: (VetObservation?) -> Unit
    ) {
        val currentOwner = owner ?: return
        viewModelScope.launch {
            val deleted = try {
                repository.deleteRecord(currentOwner, id)
            } catch (exception: DataAccessDeniedException) {
                null
            }
            onDeleted(deleted)
        }
    }

    fun restoreRecord(record: VetObservation) {
        val currentOwner = owner ?: return
        viewModelScope.launch {
            try {
                repository.restoreRecord(currentOwner, record)
            } catch (exception: DataAccessDeniedException) {
                // Сесію завершено — відкладене Undo не виконується.
            }
        }
    }

    fun exportCsv(
        onReady: (Uri) -> Unit,
        onError: (String) -> Unit
    ) {
        if (_isExporting.value) return
        val currentOwner = owner ?: run {
            onError(NO_ACCESS)
            return
        }

        _isExporting.value = true

        viewModelScope.launch {
            try {
                // Отримуємо всі записи, а не filteredRecords
                val records = repository
                    .observeRecords(currentOwner)
                    .first()

                if (records.isEmpty()) {
                    onError("Немає записів для експорту")
                    return@launch
                }

                val uri = csvExporter.export(currentOwner, records)

                // Запізнілий результат не поширюється, якщо сесія вже змінилась.
                if (accessGuard.isActive(currentOwner)) {
                    onReady(uri)
                }

            } catch (exception: CancellationException) {
                throw exception

            } catch (exception: DataAccessDeniedException) {
                // Сесію завершено під час експорту — нічого не показуємо.

            } catch (exception: Exception) {
                onError(
                    "Не вдалося експортувати CSV-файл"
                )

            } finally {
                _isExporting.value = false
            }
        }
    }

    private companion object {
        const val NO_ACCESS = "Немає доступу до журналу: сесію завершено"
    }
}
