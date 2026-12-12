package com.alisha2112.vetcare.ui.access

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

/** Явне підтвердження перенесення записів без власника до поточного акаунта. */
@Composable
fun LegacyClaimDialog(
    count: Int,
    username: String,
    inProgress: Boolean,
    onConfirm: () -> Unit,
    onPostpone: () -> Unit
) {
    AlertDialog(
        // Закриття поза діалогом не прив'язує записи — це рівнозначно «Пізніше».
        onDismissRequest = { if (!inProgress) onPostpone() },
        title = { Text("Старі спостереження") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Знайдено $count спостережень, створених до впровадження " +
                        "облікових записів. Бажаєте прив'язати їх до поточного акаунта?"
                )
                Text(
                    text = "Поточний акаунт: $username",
                    style = MaterialTheme.typography.titleSmall
                )
                Text(
                    text = "Це одноразове перенесення локальних даних на цьому " +
                        "пристрої: записи стануть видимими лише для цього акаунта. " +
                        "Якщо відкласти, записи залишаться без змін і прихованими, " +
                        "а пропозицію буде показано під час наступного входу.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        },
        confirmButton = {
            Button(onClick = onConfirm, enabled = !inProgress) {
                Text("Прив'язати записи")
            }
        },
        dismissButton = {
            TextButton(onClick = onPostpone, enabled = !inProgress) {
                Text("Пізніше")
            }
        }
    )
}
