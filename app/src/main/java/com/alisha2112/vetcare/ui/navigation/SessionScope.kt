package com.alisha2112.vetcare.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.lifecycle.HasDefaultViewModelProviderFactory
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel

/**
 * Сховища ViewModel, прив'язані до ключа області (наприклад, loginId).
 * Живуть в Activity-ViewModel, тому переживають поворот екрана,
 * але очищаються, щойно активною стає інша область.
 */
class ScopedViewModelStores : ViewModel() {

    private val stores = mutableMapOf<String, ViewModelStore>()

    fun storeFor(key: String): ViewModelStore = stores.getOrPut(key) { ViewModelStore() }

    /** Очищає всі області, крім [key]: їхні ViewModel отримують onCleared. */
    fun retainOnly(key: String) {
        val stale = stores.keys.filter { it != key }
        stale.forEach { stores.remove(it)?.clear() }
    }

    override fun onCleared() {
        stores.values.forEach { it.clear() }
        stores.clear()
    }
}

/**
 * Надає вмісту власний ViewModelStoreOwner для [scopeKey]. Усі ViewModel
 * (включно з NavController і його маршрутами) створюються в цій області
 * і знищуються разом з нею — дані попереднього акаунта не переносяться.
 */
@Composable
fun ViewModelScope(
    scopeKey: String,
    content: @Composable () -> Unit
) {
    val parent = checkNotNull(LocalViewModelStoreOwner.current) { "No ViewModelStoreOwner" }
    val stores: ScopedViewModelStores = viewModel(viewModelStoreOwner = parent)

    val owner = remember(scopeKey, stores) {
        ScopedOwner(stores.storeFor(scopeKey), parent as HasDefaultViewModelProviderFactory)
    }

    LaunchedEffect(scopeKey, stores) { stores.retainOnly(scopeKey) }

    CompositionLocalProvider(LocalViewModelStoreOwner provides owner) {
        content()
    }
}

private class ScopedOwner(
    override val viewModelStore: ViewModelStore,
    private val parent: HasDefaultViewModelProviderFactory
) : ViewModelStoreOwner, HasDefaultViewModelProviderFactory {

    // Фабрика Activity — це фабрика Hilt, тож @HiltViewModel працюють.
    override val defaultViewModelProviderFactory: ViewModelProvider.Factory
        get() = parent.defaultViewModelProviderFactory

    override val defaultViewModelCreationExtras: CreationExtras
        get() = parent.defaultViewModelCreationExtras
}
