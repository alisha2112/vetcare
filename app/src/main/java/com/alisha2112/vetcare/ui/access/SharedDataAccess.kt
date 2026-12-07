package com.alisha2112.vetcare.ui.access

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.alisha2112.vetcare.data.owner.PreparationState

/**
 * ЄДИНА точка контролю доступу до локальних даних в інтерфейсі.
 * Надається лише всередині авторизованої частини застосунку;
 * за замовчуванням (поза сесією) доступ закрито.
 */
@Immutable
data class LocalDataAccess(
    val state: PreparationState,
    val onRetry: () -> Unit
) {
    val ready: Boolean get() = state == PreparationState.Ready
}

val LocalDataAccessState = staticCompositionLocalOf {
    LocalDataAccess(PreparationState.Failed, onRetry = {})
}

/**
 * Показує [content] лише коли дані поточного акаунта підготовлено.
 * Обгортає маршрути цілком: до завершення підготовки вміст не компонується.
 */
@Composable
fun SharedDataGate(
    featureName: String,
    onBack: (() -> Unit)? = null,
    content: @Composable () -> Unit
) {
    val access = LocalDataAccessState.current
    if (access.ready) {
        content()
    } else {
        SharedDataLockedContent(featureName = featureName, onBack = onBack)
    }
}

@Composable
fun SharedDataLockedContent(
    featureName: String,
    onBack: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            text = featureName,
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.semantics { heading() }
        )

        SharedDataLockedNotice()

        if (onBack != null) {
            OutlinedButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) {
                Text("Назад")
            }
        }
    }
}

/** Стан підготовки: завантаження або помилка з повтором. */
@Composable
fun SharedDataLockedNotice(modifier: Modifier = Modifier) {
    val access = LocalDataAccessState.current
    Card(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            when (access.state) {
                PreparationState.Failed -> {
                    Text(
                        text = "Не вдалося підготувати локальні дані",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = "Записи збережено без змін. Журнал, статистика, карти, " +
                            "маршрут дня та запис вимірювань стануть доступні " +
                            "після успішної підготовки.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Button(onClick = access.onRetry) {
                        Text("Повторити")
                    }
                }

                else -> {
                    Text(
                        text = "Підготовка локальних даних…",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = "Оновлюємо базу та шифруємо примітки. " +
                            "Це відбувається один раз і не видаляє записів.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    CircularProgressIndicator()
                }
            }
        }
    }
}
