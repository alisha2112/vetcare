package com.alisha2112.vetcare.notifications

import com.alisha2112.vetcare.data.model.ObservationType
import com.alisha2112.vetcare.data.model.VetObservation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime

class FeedingStatsTest {

    private val today = LocalDate.of(2026, 12, 7)
    private val kyiv = ZoneId.of("Europe/Kyiv")

    private fun record(
        id: Long,
        pet: String,
        type: ObservationType,
        value: Double,
        date: LocalDate = today
    ) = VetObservation(id, pet, type, value, "", FeedingStats.dateKey(date))

    private val records = listOf(
        record(7, "Рекс", ObservationType.FEEDING, 120.0),
        record(6, " рекс ", ObservationType.FEEDING, 80.0),
        record(5, "Луна", ObservationType.FEEDING, 500.0),
        record(4, "Рекс", ObservationType.FEEDING, 300.0, today.minusDays(1)),
        record(3, "Рекс", ObservationType.PULSE, 80.0),
        record(2, "Рекс", ObservationType.PULSE, 100.0),
        record(1, "Рекс", ObservationType.SLEEP, 9.5)
    )

    @Test
    fun dailyProgressCountsOnlyFeedingOfPetOnDate() {
        val progress = FeedingStats.feedingProgress(records, "Рекс", today, normGrams = 400.0)
        assertEquals(200.0, progress.eatenGrams, 0.0)
        assertEquals(50, progress.percent)
        assertFalse(progress.reached)

        assertTrue(FeedingStats.feedingProgress(records, "Луна", today, 400.0).reached)
        assertEquals(100, FeedingStats.feedingProgress(records, "Луна", today, 400.0).percent)
        assertEquals(0.0, FeedingStats.feedingProgress(records, "Рекс", today.plusDays(1), 400.0).eatenGrams, 0.0)
    }

    @Test
    fun daySummaryUsesPetAndDate() {
        val summary = FeedingStats.daySummary(records, "Рекс", today)
        assertEquals(200.0, summary.feedGrams, 0.0)
        assertEquals(90.0, summary.averagePulse!!, 0.0)
        assertEquals(9.5, summary.sleepHours!!, 0.0)
        assertNull(FeedingStats.daySummary(records, "Луна", today).averagePulse)
    }

    @Test
    fun alertsOnlyForUserThresholdsAndNewRecords() {
        val settings = NotificationSettings(petName = "Рекс", alertsEnabled = true, pulseMax = 90.0)
        val alerts = FeedingStats.thresholdAlerts(records, settings, today, afterRecordId = 0)
        assertEquals(listOf(2L), alerts.map { it.recordId })
        assertTrue(FeedingStats.thresholdAlerts(records, settings, today, afterRecordId = 2).isEmpty())
        // Без порогів — жодних «норм» за замовчуванням.
        assertTrue(FeedingStats.thresholdAlerts(records, settings.copy(pulseMax = null), today, 0).isEmpty())
        assertTrue(FeedingStats.thresholdAlerts(records, settings.copy(alertsEnabled = false), today, 0).isEmpty())
    }

    @Test
    fun summaryDelayBeforeAndAfterNinePm() {
        val morning = ZonedDateTime.of(2026, 12, 7, 9, 30, 0, 0, kyiv)
        assertEquals(Duration.ofHours(11).plusMinutes(30), DailySummarySchedule.delayUntilNext(morning))

        val exactly = ZonedDateTime.of(2026, 12, 7, 21, 0, 0, 0, kyiv)
        assertEquals(today.plusDays(1), DailySummarySchedule.nextRun(exactly).toLocalDate())

        val late = ZonedDateTime.of(2026, 12, 7, 23, 0, 0, 0, kyiv)
        assertEquals(Duration.ofHours(22), DailySummarySchedule.delayUntilNext(late))
    }

    @Test
    fun summaryDelayAccountsForDaylightSavingTransitions() {
        // 29.03.2026: перехід на літній час (03:00 → 04:00) — доба коротша на годину.
        val beforeSpring = ZonedDateTime.of(LocalDateTime.of(2026, 3, 28, 22, 0), kyiv)
        assertEquals(Duration.ofHours(22), DailySummarySchedule.delayUntilNext(beforeSpring))
        assertEquals(21, DailySummarySchedule.nextRun(beforeSpring).hour)

        // 25.10.2026: повернення на зимовий час — доба довша на годину.
        val beforeAutumn = ZonedDateTime.of(LocalDateTime.of(2026, 10, 24, 22, 0), kyiv)
        assertEquals(Duration.ofHours(24), DailySummarySchedule.delayUntilNext(beforeAutumn))
        assertEquals(21, DailySummarySchedule.nextRun(beforeAutumn).hour)
    }
}
