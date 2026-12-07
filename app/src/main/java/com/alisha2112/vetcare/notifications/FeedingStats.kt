package com.alisha2112.vetcare.notifications

import com.alisha2112.vetcare.data.model.ObservationType
import com.alisha2112.vetcare.data.model.VetObservation
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

data class DailyFeedingProgress(
    val eatenGrams: Double,
    val normGrams: Double
) {
    val percent: Int
        get() = if (normGrams <= 0) 0 else ((eatenGrams / normGrams) * 100).toInt().coerceIn(0, 100)
    val reached: Boolean get() = normGrams > 0 && eatenGrams >= normGrams
}

data class DaySummaryData(
    val feedGrams: Double,
    val averagePulse: Double?,
    val sleepHours: Double?,
    val observationCount: Int
)

/** Значення поза порогами, які задав користувач. */
data class ThresholdAlert(
    val recordId: Long,
    val type: ObservationType,
    val value: Double
)

/**
 * Чисті розрахунки для фонових задач. Записи вже обмежені власником
 * (ObservationRepository); тут — фільтр за твариною і локальною датою.
 */
object FeedingStats {

    // Такий самий формат, як у recordedAt (локальна дата створення запису).
    private val DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy")

    fun dateKey(date: LocalDate): String = date.format(DATE_FORMAT)

    private fun List<VetObservation>.ofPetOn(petName: String, date: LocalDate): List<VetObservation> {
        val pet = petName.trim()
        val key = dateKey(date)
        return filter { it.recordedAt == key && it.petName.trim().equals(pet, ignoreCase = true) }
    }

    fun feedingProgress(
        records: List<VetObservation>,
        petName: String,
        date: LocalDate,
        normGrams: Double
    ) = DailyFeedingProgress(
        eatenGrams = records.ofPetOn(petName, date)
            .filter { it.type == ObservationType.FEEDING }
            .sumOf { it.value },
        normGrams = normGrams
    )

    fun daySummary(records: List<VetObservation>, petName: String, date: LocalDate): DaySummaryData {
        val day = records.ofPetOn(petName, date)
        val pulses = day.filter { it.type == ObservationType.PULSE }.map { it.value }
        return DaySummaryData(
            feedGrams = day.filter { it.type == ObservationType.FEEDING }.sumOf { it.value },
            averagePulse = pulses.takeIf { it.isNotEmpty() }?.average(),
            // Записи впорядковано від новіших: береться останній сон за день.
            sleepHours = day.firstOrNull { it.type == ObservationType.SLEEP }?.value,
            observationCount = day.size
        )
    }

    fun thresholdAlerts(
        records: List<VetObservation>,
        settings: NotificationSettings,
        date: LocalDate,
        afterRecordId: Long
    ): List<ThresholdAlert> {
        if (!settings.alertsEnabled || settings.petName.isBlank()) return emptyList()
        return records.ofPetOn(settings.petName, date)
            .filter { it.id > afterRecordId }
            .mapNotNull { record ->
                val (min, max) = when (record.type) {
                    ObservationType.TEMPERATURE -> settings.temperatureMin to settings.temperatureMax
                    ObservationType.PULSE -> settings.pulseMin to settings.pulseMax
                    else -> return@mapNotNull null
                }
                val outside = (min != null && record.value < min) || (max != null && record.value > max)
                if (outside) ThresholdAlert(record.id, record.type, record.value) else null
            }
    }
}

/**
 * Час щоденного підсумку. WorkManager не гарантує точну хвилину:
 * розраховується лише орієнтовна затримка до найближчих [time] за
 * локальним часовим поясом (з урахуванням переходу на літній час).
 */
object DailySummarySchedule {

    val SUMMARY_TIME: LocalTime = LocalTime.of(21, 0)

    /** Найближчий момент [time] строго після [now] у часовому поясі [now]. */
    fun nextRun(now: ZonedDateTime, time: LocalTime = SUMMARY_TIME): ZonedDateTime {
        // atZone коректно зсуває час, що потрапив у «пропущену» годину DST.
        val today = now.toLocalDate().atTime(time).atZone(now.zone)
        return if (today.isAfter(now)) today else now.toLocalDate().plusDays(1).atTime(time).atZone(now.zone)
    }

    fun delayUntilNext(now: ZonedDateTime, time: LocalTime = SUMMARY_TIME): Duration =
        Duration.between(now, nextRun(now, time))
}
