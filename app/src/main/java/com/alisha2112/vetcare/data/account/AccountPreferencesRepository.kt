package com.alisha2112.vetcare.data.account

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.alisha2112.vetcare.di.AccountPreferencesDataStore
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * Локальна характеристика профілю. Не надає жодних прав доступу
 * і не впливає на серверні права.
 */
enum class ProfileRole(val title: String) {
    OWNER("Власник тварини"),
    VETERINARIAN("Ветеринар")
}

/** Налаштування, що належать конкретному акаунту (ключ містить userId). */
@Singleton
class AccountPreferencesRepository @Inject constructor(
    @AccountPreferencesDataStore private val dataStore: DataStore<Preferences>
) {

    fun observeRole(userId: Long): Flow<ProfileRole> =
        dataStore.data
            .catch { exception ->
                if (exception is IOException) emit(emptyPreferences()) else throw exception
            }
            .map { preferences ->
                ProfileRole.entries.firstOrNull { it.name == preferences[roleKey(userId)] }
                    ?: ProfileRole.OWNER
            }
            .distinctUntilChanged()

    suspend fun setRole(userId: Long, role: ProfileRole) {
        dataStore.edit { it[roleKey(userId)] = role.name }
    }

    private fun roleKey(userId: Long) = stringPreferencesKey("role_$userId")
}
