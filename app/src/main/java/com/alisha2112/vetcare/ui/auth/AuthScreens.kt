package com.alisha2112.vetcare.ui.auth

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.alisha2112.vetcare.data.auth.SessionState
import kotlinx.serialization.Serializable

@Serializable data object LoginRoute
@Serializable data object RegisterRoute

/** Нейтральний екран під час відновлення сесії: без форми входу. */
@Composable
fun SessionLoadingScreen() {
    Surface(Modifier.fillMaxSize()) {
        Box(contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = "VetCare",
                    style = MaterialTheme.typography.headlineLarge,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.size(16.dp))
                CircularProgressIndicator(
                    modifier = Modifier.semantics { contentDescription = "Завантаження сесії" }
                )
            }
        }
    }
}

/**
 * Logout не завершено: збережену сесію не вдалося інвалідувати.
 * Новий вхід заблоковано, доступний лише повтор очищення.
 */
@Composable
fun CleanupPendingScreen(
    inProgress: Boolean,
    onRetry: () -> Unit
) {
    Surface(Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically)
        ) {
            Text(
                text = "Вихід не завершено",
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.semantics { heading() }
            )
            ErrorCard(
                "Сесію завершено на цьому екрані, але захищені дані входу на пристрої " +
                    "не вдалося очистити. Повторіть очищення. До його завершення " +
                    "вхід в інший акаунт недоступний."
            )
            Button(
                onClick = onRetry,
                enabled = !inProgress,
                modifier = Modifier.fillMaxWidth()
            ) {
                if (inProgress) ButtonProgress() else Text("Повторити очищення")
            }
        }
    }
}

/** Неавторизована частина: окремий граф входу та реєстрації. */
@Composable
fun AuthFlow(
    reason: SessionState.Unauthenticated.Reason,
    onRetryRestore: () -> Unit
) {
    val navController = rememberNavController()

    Surface(Modifier.fillMaxSize()) {
        NavHost(
            navController = navController,
            startDestination = LoginRoute,
            modifier = Modifier.safeDrawingPadding()
        ) {
            composable<LoginRoute> {
                LoginScreen(
                    reason = reason,
                    onRetryRestore = onRetryRestore,
                    onOpenRegister = {
                        navController.navigate(RegisterRoute) { launchSingleTop = true }
                    }
                )
            }

            composable<RegisterRoute> {
                RegisterScreen(
                    onBackToLogin = {
                        if (!navController.popBackStack<LoginRoute>(inclusive = false)) {
                            navController.navigate(LoginRoute)
                        }
                    }
                )
            }
        }
    }
}

@Composable
fun LoginScreen(
    reason: SessionState.Unauthenticated.Reason,
    onRetryRestore: () -> Unit,
    onOpenRegister: () -> Unit,
    viewModel: LoginViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    FormColumn {
        Text(
            text = "VetCare",
            style = MaterialTheme.typography.headlineLarge,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.semantics { heading() }
        )
        Text(
            text = "Вхід в акаунт",
            style = MaterialTheme.typography.titleMedium
        )

        reason.toUserMessage()?.let { message ->
            InfoCard(message)
            if (reason == SessionState.Unauthenticated.Reason.STORAGE_UNAVAILABLE) {
                OutlinedButton(onClick = onRetryRestore, modifier = Modifier.fillMaxWidth()) {
                    Text("Повторити відновлення сесії")
                }
            }
        }

        OutlinedTextField(
            value = state.username,
            onValueChange = viewModel::onUsernameChange,
            label = { Text("Логін") },
            singleLine = true,
            enabled = !state.isLoading,
            isError = state.fieldErrors.username != null,
            supportingText = state.fieldErrors.username?.let { { Text(it) } },
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Ascii,
                imeAction = ImeAction.Next,
                autoCorrectEnabled = false
            ),
            modifier = Modifier.fillMaxWidth()
        )

        PasswordField(
            value = state.password,
            onValueChange = viewModel::onPasswordChange,
            label = "Пароль",
            visible = state.passwordVisible,
            onToggleVisibility = viewModel::togglePasswordVisibility,
            error = state.fieldErrors.password,
            enabled = !state.isLoading,
            imeAction = ImeAction.Done,
            onImeAction = viewModel::submit
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .toggleable(
                    value = state.rememberMe,
                    enabled = !state.isLoading,
                    role = Role.Switch,
                    onValueChange = viewModel::onRememberMeChange
                )
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text("Запам'ятати мене")
                Text(
                    text = if (state.rememberMe) {
                        "Сесію буде збережено в зашифрованому вигляді на пристрої"
                    } else {
                        "Сесія діятиме лише до закриття застосунку"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(checked = state.rememberMe, onCheckedChange = null)
        }

        state.errorMessage?.let { ErrorCard(it) }

        Button(
            onClick = viewModel::submit,
            enabled = !state.isLoading,
            modifier = Modifier.fillMaxWidth()
        ) {
            if (state.isLoading) ButtonProgress("Виконується вхід") else Text("Увійти")
        }

        TextButton(
            onClick = onOpenRegister,
            enabled = !state.isLoading,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Немає акаунта? Демонстраційна реєстрація")
        }

        Text(
            text = "Навчальний сервер DummyJSON. Для входу використовуйте тестового " +
                "користувача з документації DummyJSON (наприклад, логін emilys).",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
fun RegisterScreen(
    onBackToLogin: () -> Unit,
    viewModel: RegisterViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val result = state.result

    FormColumn {
        Text(
            text = "Демонстраційна реєстрація",
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.semantics { heading() }
        )

        if (result != null) {
            InfoCard(
                "Сервер DummyJSON прийняв запит і повернув ідентифікатор ${result.serverId} " +
                    "для користувача «${result.username}». Це лише імітація: новий акаунт " +
                    "не зберігається на сервері постійно, тому увійти ним неможливо. " +
                    "Для входу використовуйте тестового користувача DummyJSON."
            )
            Button(onClick = onBackToLogin, modifier = Modifier.fillMaxWidth()) {
                Text("Повернутися до входу")
            }
            return@FormColumn
        }

        Text(
            text = "DummyJSON лише імітує створення користувача.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        val enabled = !state.isLoading
        RegisterTextField(state.firstName, "Ім'я", state.fieldErrors.firstName, enabled) {
            viewModel.onFieldChange(RegisterField.FIRST_NAME, it)
        }
        RegisterTextField(state.lastName, "Прізвище", state.fieldErrors.lastName, enabled) {
            viewModel.onFieldChange(RegisterField.LAST_NAME, it)
        }
        RegisterTextField(
            state.username, "Логін", state.fieldErrors.username, enabled,
            keyboardType = KeyboardType.Ascii
        ) {
            viewModel.onFieldChange(RegisterField.USERNAME, it)
        }
        RegisterTextField(
            state.email, "Email", state.fieldErrors.email, enabled,
            keyboardType = KeyboardType.Email
        ) {
            viewModel.onFieldChange(RegisterField.EMAIL, it)
        }
        PasswordField(
            value = state.password,
            onValueChange = { viewModel.onFieldChange(RegisterField.PASSWORD, it) },
            label = "Пароль",
            visible = state.passwordVisible,
            onToggleVisibility = viewModel::togglePasswordVisibility,
            error = state.fieldErrors.password,
            enabled = enabled,
            imeAction = ImeAction.Next
        )
        PasswordField(
            value = state.confirmPassword,
            onValueChange = { viewModel.onFieldChange(RegisterField.CONFIRM_PASSWORD, it) },
            label = "Підтвердження пароля",
            visible = state.passwordVisible,
            onToggleVisibility = viewModel::togglePasswordVisibility,
            error = state.fieldErrors.confirmPassword,
            enabled = enabled,
            imeAction = ImeAction.Done,
            onImeAction = viewModel::submit
        )

        state.errorMessage?.let { ErrorCard(it) }

        Button(
            onClick = viewModel::submit,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth()
        ) {
            if (state.isLoading) ButtonProgress("Надсилання запиту") else Text("Зареєструватися")
        }

        TextButton(onClick = onBackToLogin, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
            Text("Повернутися до входу")
        }
    }
}

// ---------- Спільні елементи форм ----------

@Composable
private fun FormColumn(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        content()
    }
}

@Composable
private fun RegisterTextField(
    value: String,
    label: String,
    error: String?,
    enabled: Boolean,
    keyboardType: KeyboardType = KeyboardType.Text,
    onValueChange: (String) -> Unit
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = true,
        enabled = enabled,
        isError = error != null,
        supportingText = error?.let { { Text(it) } },
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = ImeAction.Next),
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun PasswordField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    visible: Boolean,
    onToggleVisibility: () -> Unit,
    error: String?,
    enabled: Boolean,
    imeAction: ImeAction,
    onImeAction: () -> Unit = {}
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = true,
        enabled = enabled,
        isError = error != null,
        supportingText = error?.let { { Text(it) } },
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Password,
            imeAction = imeAction,
            autoCorrectEnabled = false
        ),
        keyboardActions = KeyboardActions(onAny = { onImeAction() }),
        trailingIcon = {
            TextButton(
                onClick = onToggleVisibility,
                modifier = Modifier.semantics {
                    contentDescription = if (visible) "Приховати пароль" else "Показати пароль"
                }
            ) {
                Text(if (visible) "Сховати" else "Показати")
            }
        },
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun ButtonProgress(description: String = "Виконується") {
    CircularProgressIndicator(
        modifier = Modifier
            .size(20.dp)
            .semantics { contentDescription = description },
        strokeWidth = 2.dp,
        color = LocalContentColor.current
    )
}

@Composable
private fun InfoCard(message: String) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite },
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
    ) {
        Text(
            text = message,
            modifier = Modifier.padding(16.dp),
            color = MaterialTheme.colorScheme.onSecondaryContainer
        )
    }
}

@Composable
private fun ErrorCard(message: String) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Assertive },
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
    ) {
        Text(
            text = message,
            modifier = Modifier.padding(16.dp),
            color = MaterialTheme.colorScheme.onErrorContainer
        )
    }
}
