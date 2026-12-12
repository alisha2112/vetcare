package com.alisha2112.vetcare.ui.notifications

import android.Manifest
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkInfo
import com.alisha2112.vetcare.notifications.NotificationSettings
import com.alisha2112.vetcare.notifications.work.ScheduledWorkStatus
import com.alisha2112.vetcare.ui.components.PermissionCard
import com.alisha2112.vetcare.ui.components.rememberPermissionsState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val notificationPermissions =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        listOf(Manifest.permission.POST_NOTIFICATIONS)
    } else {
        emptyList()
    }

/** Компактний розділ профілю «Сповіщення та нагадування». */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun NotificationSettingsSection(
    viewModel: NotificationSettingsViewModel,
    onMessage: (String) -> Unit
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val pets by viewModel.knownPets.collectAsStateWithLifecycle()
    val status by viewModel.workStatus.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    val permission = rememberPermissionsState(notificationPermissions)

    LaunchedEffect(message) {
        message?.let {
            onMessage(it)
            viewModel.messageShown()
        }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("Сповіщення та нагадування", style = MaterialTheme.typography.titleMedium)

            PermissionCard(
                title = "Дозвіл на сповіщення",
                description = "Потрібен для нагадувань про годування, попереджень і підсумку дня.",
                state = permission
            )
            if (permission.granted) {
                Text("Дозвіл на сповіщення надано", style = MaterialTheme.typography.bodySmall)
            }

            val current = settings ?: return@Column
            FeedingFields(current, pets, onSave = viewModel::update)

            SwitchRow("Нагадування про годування", current.remindersEnabled, enabled = current.feedingConfigured) { checked ->
                viewModel.update { it.copy(remindersEnabled = checked) }
            }
            if (!current.feedingConfigured) {
                Text(
                    "Вкажіть тварину, денну норму та порцію, щоб увімкнути нагадування.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
            Text("Інтервал перевірки", style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NotificationSettings.INTERVALS.forEach { minutes ->
                    FilterChip(
                        selected = current.intervalMinutes == minutes,
                        onClick = { viewModel.update { it.copy(intervalMinutes = minutes) } },
                        label = { Text(if (minutes < 60) "$minutes хв" else "${minutes / 60} год") }
                    )
                }
            }
            WorkStatusText("Нагадування", status?.reminders)

            ThresholdFields(current, onSave = viewModel::update)

            SwitchRow("Щоденний підсумок (~21:00)", current.dailySummaryEnabled, enabled = current.petName.isNotBlank()) { checked ->
                viewModel.update { it.copy(dailySummaryEnabled = checked) }
            }
            WorkStatusText("Підсумок", status?.summary)

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = viewModel::sendTest) { Text("Тестове сповіщення") }
                OutlinedButton(onClick = viewModel::checkNow, enabled = current.feedingConfigured) {
                    Text("Перевірити зараз")
                }
            }
            Text(
                "Час виконання орієнтовний: Android може відкладати фонові задачі " +
                    "(економія заряду, режим Doze).",
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun FeedingFields(
    settings: NotificationSettings,
    pets: List<String>,
    onSave: ((NotificationSettings) -> NotificationSettings) -> Unit
) {
    var pet by rememberSaveable(settings.petName) { mutableStateOf(settings.petName) }
    var norm by rememberSaveable(settings.dailyNormGrams) { mutableStateOf(settings.dailyNormGrams.asInput()) }
    var portion by rememberSaveable(settings.portionGrams) { mutableStateOf(settings.portionGrams.asInput()) }

    val normValue = norm.toPositiveOrNull()
    val portionValue = portion.toPositiveOrNull()
    val valid = pet.isNotBlank() && pet.trim().length <= 50 && normValue != null && portionValue != null

    OutlinedTextField(
        value = pet,
        onValueChange = { pet = it.take(50) },
        label = { Text("Тварина") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
    if (pets.isNotEmpty()) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            pets.take(6).forEach { name ->
                FilterChip(selected = pet.trim() == name, onClick = { pet = name }, label = { Text(name) })
            }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        NumberField("Денна норма, г", norm, { norm = it }, Modifier.weight(1f))
        NumberField("Порція, г", portion, { portion = it }, Modifier.weight(1f))
    }
    Button(
        enabled = valid,
        onClick = {
            onSave {
                it.copy(petName = pet.trim(), dailyNormGrams = normValue!!, portionGrams = portionValue!!)
            }
        }
    ) { Text("Зберегти параметри годування") }
}

@Composable
private fun ThresholdFields(
    settings: NotificationSettings,
    onSave: ((NotificationSettings) -> NotificationSettings) -> Unit
) {
    var tMin by rememberSaveable(settings.temperatureMin) { mutableStateOf(settings.temperatureMin.asInput()) }
    var tMax by rememberSaveable(settings.temperatureMax) { mutableStateOf(settings.temperatureMax.asInput()) }
    var pMin by rememberSaveable(settings.pulseMin) { mutableStateOf(settings.pulseMin.asInput()) }
    var pMax by rememberSaveable(settings.pulseMax) { mutableStateOf(settings.pulseMax.asInput()) }

    SwitchRow("Попередження за порогами", settings.alertsEnabled, enabled = settings.petName.isNotBlank()) { checked ->
        onSave { it.copy(alertsEnabled = checked) }
    }
    Text(
        "Пороги задаєте ви (наприклад, за рекомендацією ветеринара). " +
            "Застосунок не підставляє медичних норм.",
        style = MaterialTheme.typography.bodySmall
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        NumberField("Темп. мін, °C", tMin, { tMin = it }, Modifier.weight(1f))
        NumberField("Темп. макс, °C", tMax, { tMax = it }, Modifier.weight(1f))
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        NumberField("Пульс мін", pMin, { pMin = it }, Modifier.weight(1f))
        NumberField("Пульс макс", pMax, { pMax = it }, Modifier.weight(1f))
    }
    val parsed = listOf(tMin, tMax, pMin, pMax).map { it.toPositiveOrNull() }
    val formatOk = listOf(tMin, tMax, pMin, pMax).zip(parsed).all { (text, value) -> text.isBlank() || value != null }
    val orderOk = ordered(parsed[0], parsed[1]) && ordered(parsed[2], parsed[3])
    if (!orderOk) Text("Мінімум має бути меншим за максимум", color = MaterialTheme.colorScheme.error)
    Button(
        enabled = formatOk && orderOk,
        onClick = {
            onSave {
                it.copy(
                    temperatureMin = parsed[0], temperatureMax = parsed[1],
                    pulseMin = parsed[2], pulseMax = parsed[3]
                )
            }
        }
    ) { Text("Зберегти пороги") }
}

@Composable
internal fun SwitchRow(title: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(title, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled || checked)
    }
}

@Composable
private fun NumberField(label: String, value: String, onChange: (String) -> Unit, modifier: Modifier) {
    OutlinedTextField(
        value = value,
        onValueChange = { onChange(it.replace(',', '.').take(8)) },
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = modifier
    )
}

@Composable
private fun WorkStatusText(title: String, status: ScheduledWorkStatus?) {
    val state = when (status?.state) {
        null, WorkInfo.State.CANCELLED -> "вимкнено"
        WorkInfo.State.ENQUEUED -> "заплановано"
        WorkInfo.State.RUNNING -> "виконується"
        WorkInfo.State.BLOCKED -> "очікує"
        WorkInfo.State.SUCCEEDED -> "виконано"
        WorkInfo.State.FAILED -> "помилка"
    }
    val next = status?.nextRunMillis?.let {
        " · наступний запуск ≈ " + SimpleDateFormat("dd.MM HH:mm", Locale("uk")).format(Date(it))
    } ?: ""
    Text("$title: $state$next", style = MaterialTheme.typography.bodySmall)
}

private fun ordered(min: Double?, max: Double?) = min == null || max == null || min < max

private fun String.toPositiveOrNull(): Double? =
    trim().toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 && it < 100_000 }

private fun Double.asInput(): String =
    if (this <= 0) "" else if (this % 1.0 == 0.0) toLong().toString() else toString()

private fun Double?.asInput(): String = this?.asInput() ?: ""
