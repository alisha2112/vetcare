package com.alisha2112.vetcare.ui.access

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * ЄДИНА точка тимчасового обмеження доступу до спільних локальних даних.
 *
 * Room v3 ще не прив'язує записи до акаунтів, тому до етапу 4 заблоковано:
 * журнал, деталі, статистику, карти, маршрут дня, фото та запис
 * вимірювань BLE/крокоміра. Після Room v4 та ізоляції даних досить
 * встановити [LOCKED] = false (і прибрати цей механізм).
 */
object SharedDataAccess {
    const val LOCKED: Boolean = true
}

/**
 * Показує [content] лише коли спільні дані доступні. Інакше — пояснення.
 * Обгортає маршрути цілком, тож обхід через Back, старі маршрути
 * чи відновлену навігацію неможливий: заблокований вміст не компонується.
 */
@Composable
fun SharedDataGate(
    featureName: String,
    onBack: (() -> Unit)? = null,
    content: @Composable () -> Unit
) {
    if (SharedDataAccess.LOCKED) {
        SharedDataLockedContent(featureName = featureName, onBack = onBack)
    } else {
        content()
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

@Composable
fun SharedDataLockedNotice(modifier: Modifier = Modifier) {
    Card(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "Тимчасово недоступно",
                style = MaterialTheme.typography.titleMedium
            )
            Text(
                text = "Локальні спостереження поки не розділені між акаунтами. " +
                    "Щоб дані одного користувача не побачив інший, журнал, " +
                    "статистика, карти, фото, маршрут дня та запис вимірювань " +
                    "тимчасово вимкнені. Їх буде відновлено після оновлення " +
                    "локальної бази даних.",
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}
