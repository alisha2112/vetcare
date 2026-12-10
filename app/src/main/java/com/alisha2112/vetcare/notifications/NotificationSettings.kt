package com.alisha2112.vetcare.notifications

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.alisha2112.vetcare.di.AccountPreferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Налаштування сповіщень одного облікового запису.
 * Пороги задає користувач; застосунок не підставляє медичні норми
 * (тим паче людські) — без порогів попередження не надсилаються.
 */
data class NotificationSettings(
    val petName: String = "",
    val dailyNormGrams: Double = 0.0,
    val portionGrams: Double = 0.0,
    val remindersEnabled: Boolean = false,
    val intervalMinutes: Int = DEFAULT_INTERVAL,
    val alertsEnabled: Boolean = false,
    val temperatureMin: Double? = null,
    val temperatureMax: Double? = null,
    val pulseMin: Double? = null,
    val pulseMax: Double? = null,
    val dailySummaryEnabled: Boolean = false
) {
    /** Нагадування мають сенс лише з твариною, нормою та порцією. */
    val feedingConfigured: Boolean
        get() = petName.isNotBlank() && dailyNormGrams > 0 && portionGrams > 0

    companion object {
        val INTERVALS = listOf(15, 30, 60, 120)
        const val DEFAULT_INTERVAL = 60
    }
}

/** Службовий стан фонових задач акаунта (не показується як налаштування). */
data class NotificationRuntimeState(
    val snoozedUntilMillis: Long = 0L,
    val lastAlertedRecordId: Long = 0L,
    val lastSummaryDate: String? = null
)

/**
 * Зберігання в DataStore `vetcare_account_prefs` з ключами за userId:
 * налаштування одного акаунта не видно іншому.
 */
@Singleton
class NotificationSettingsRepository @Inject constructor(
    @AccountPreferencesDataStore private val dataStore: DataStore<Preferences>
) {

    fun settings(userId: Long): Flow<NotificationSettings> =
        dataStore.data.map { it.readSettings(userId) }

    suspend fun current(userId: Long): NotificationSettings = settings(userId).first()

    suspend fun update(userId: Long, transform: (NotificationSettings) -> NotificationSettings) {
        dataStore.edit { prefs ->
            val updated = transform(prefs.readSettings(userId))
            prefs.writeSettings(userId, updated)
        }
    }

    suspend fun runtime(userId: Long): NotificationRuntimeState =
        dataStore.data.first().let { prefs ->
            NotificationRuntimeState(
                snoozedUntilMillis = prefs[longKey("snoozed_until", userId)] ?: 0L,
                lastAlertedRecordId = prefs[longKey("last_alert_id", userId)] ?: 0L,
                lastSummaryDate = prefs[stringKey("summary_date", userId)]
            )
        }

    suspend fun setSnoozedUntil(userId: Long, millis: Long) {
        dataStore.edit { it[longKey("snoozed_until", userId)] = millis }
    }

    suspend fun setLastAlertedRecordId(userId: Long, id: Long) {
        dataStore.edit { prefs ->
            val key = longKey("last_alert_id", userId)
            if ((prefs[key] ?: 0L) < id) prefs[key] = id
        }
    }

    /**
     * Атомарно позначає підсумок за [date] надісланим.
     * @return false, якщо підсумок за цю дату вже було надіслано (дедуплікація).
     */
    suspend fun markSummarySent(userId: Long, date: String): Boolean {
        var marked = false
        dataStore.edit { prefs ->
            val key = stringKey("summary_date", userId)
            if (prefs[key] != date) {
                prefs[key] = date
                marked = true
            }
        }
        return marked
    }

    private fun Preferences.readSettings(userId: Long) = NotificationSettings(
        petName = this[stringKey("pet", userId)] ?: "",
        dailyNormGrams = this[doubleKey("norm", userId)] ?: 0.0,
        portionGrams = this[doubleKey("portion", userId)] ?: 0.0,
        remindersEnabled = this[boolKey("reminders", userId)] ?: false,
        intervalMinutes = (this[intKey("interval", userId)] ?: NotificationSettings.DEFAULT_INTERVAL)
            .takeIf { it in NotificationSettings.INTERVALS } ?: NotificationSettings.DEFAULT_INTERVAL,
        alertsEnabled = this[boolKey("alerts", userId)] ?: false,
        temperatureMin = this[doubleKey("temp_min", userId)],
        temperatureMax = this[doubleKey("temp_max", userId)],
        pulseMin = this[doubleKey("pulse_min", userId)],
        pulseMax = this[doubleKey("pulse_max", userId)],
        dailySummaryEnabled = this[boolKey("summary", userId)] ?: false
    )

    private fun androidx.datastore.preferences.core.MutablePreferences.writeSettings(
        userId: Long,
        s: NotificationSettings
    ) {
        this[stringKey("pet", userId)] = s.petName.trim()
        this[doubleKey("norm", userId)] = s.dailyNormGrams
        this[doubleKey("portion", userId)] = s.portionGrams
        this[boolKey("reminders", userId)] = s.remindersEnabled
        this[intKey("interval", userId)] = s.intervalMinutes
        this[boolKey("alerts", userId)] = s.alertsEnabled
        setOrRemove(doubleKey("temp_min", userId), s.temperatureMin)
        setOrRemove(doubleKey("temp_max", userId), s.temperatureMax)
        setOrRemove(doubleKey("pulse_min", userId), s.pulseMin)
        setOrRemove(doubleKey("pulse_max", userId), s.pulseMax)
        this[boolKey("summary", userId)] = s.dailySummaryEnabled
    }

    private fun androidx.datastore.preferences.core.MutablePreferences.setOrRemove(
        key: Preferences.Key<Double>,
        value: Double?
    ) {
        if (value == null) remove(key) else this[key] = value
    }

    private fun stringKey(name: String, userId: Long) = stringPreferencesKey("notif_${name}_$userId")
    private fun doubleKey(name: String, userId: Long) = doublePreferencesKey("notif_${name}_$userId")
    private fun boolKey(name: String, userId: Long) = booleanPreferencesKey("notif_${name}_$userId")
    private fun intKey(name: String, userId: Long) = intPreferencesKey("notif_${name}_$userId")
    private fun longKey(name: String, userId: Long) = longPreferencesKey("notif_${name}_$userId")
}
