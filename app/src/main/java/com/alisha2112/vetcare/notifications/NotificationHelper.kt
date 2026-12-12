package com.alisha2112.vetcare.notifications

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.alisha2112.vetcare.MainActivity
import com.alisha2112.vetcare.R
import com.alisha2112.vetcare.data.model.ObservationType
import com.alisha2112.vetcare.data.owner.DataOwner
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Канали та побудова сповіщень VetCare. Не містить примітки записів;
 * на заблокованому екрані показується загальна версія без клички тварини.
 */
@Singleton
open class NotificationHelper @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val manager = NotificationManagerCompat.from(context)

    fun ensureChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val system = context.getSystemService(NotificationManager::class.java)
        listOf(
            NotificationChannel(CHANNEL_REMINDERS, "Нагадування про годування", NotificationManager.IMPORTANCE_DEFAULT),
            NotificationChannel(CHANNEL_ALERTS, "Попередження за порогами", NotificationManager.IMPORTANCE_HIGH),
            NotificationChannel(CHANNEL_PROGRESS, "Прогрес годування", NotificationManager.IMPORTANCE_LOW),
            NotificationChannel(CHANNEL_SUMMARY, "Щоденний підсумок", NotificationManager.IMPORTANCE_DEFAULT)
        ).forEach(system::createNotificationChannel)
    }

    /** Дозвіл (Android 13+) і загальне ввімкнення сповіщень застосунку. */
    open fun canPost(): Boolean {
        val permission = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        return permission && manager.areNotificationsEnabled()
    }

    /** @return false, якщо сповіщення заборонені (без винятків і повторів). */
    @SuppressLint("MissingPermission") // перевірено в canPost()
    private fun post(id: Int, builder: NotificationCompat.Builder): Boolean {
        if (!canPost()) return false
        return try {
            manager.notify(id, builder.build())
            true
        } catch (exception: SecurityException) {
            false
        }
    }

    private fun base(channel: String, title: String, text: String) =
        NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_stat_vetcare)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openAppIntent())
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(
                NotificationCompat.Builder(context, channel)
                    .setSmallIcon(R.drawable.ic_stat_vetcare)
                    .setContentTitle("VetCare")
                    .setContentText("Нове сповіщення")
                    .build()
            )

    open fun showFeedingReminder(owner: DataOwner, petName: String, progress: DailyFeedingProgress, portion: Double): Boolean {
        // Унікальний ідентифікатор події: повторне натискання тієї самої дії не створить дубль.
        val eventId = UUID.randomUUID().toString()
        val builder = base(
            CHANNEL_REMINDERS,
            "Час годувати: $petName",
            "Сьогодні ${grams(progress.eatenGrams)} з ${grams(progress.normGrams)} г. Порція: ${grams(portion)} г"
        )
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setProgress(100, progress.percent, false)
            .addAction(0, "Нагодувала", actionIntent(FeedingActionReceiver.ACTION_FED, owner, eventId))
            .addAction(0, "Нагадати пізніше", actionIntent(FeedingActionReceiver.ACTION_SNOOZE, owner, eventId))
        return post(ID_REMINDER, builder)
    }

    open fun showFeedingProgress(petName: String, progress: DailyFeedingProgress): Boolean {
        val text = if (progress.reached) "Денну норму виконано" else "${progress.percent}% денної норми"
        val builder = base(
            CHANNEL_PROGRESS,
            "Годування $petName: ${grams(progress.eatenGrams)} / ${grams(progress.normGrams)} г",
            text
        )
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setProgress(100, progress.percent, false)
        return post(ID_PROGRESS, builder)
    }

    open fun showThresholdAlert(petName: String, alert: ThresholdAlert): Boolean {
        val what = when (alert.type) {
            ObservationType.TEMPERATURE -> "Температура ${alert.value} °C"
            else -> "Пульс ${alert.value.toInt()} уд/хв"
        }
        val builder = base(
            CHANNEL_ALERTS,
            "Поза вашими порогами: $petName",
            "$what — поза межами, заданими в налаштуваннях. Це не медична оцінка."
        ).setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
        return post(ID_ALERT_BASE + (alert.recordId % 1000).toInt(), builder)
    }

    open fun showDailySummary(petName: String, date: String, summary: DaySummaryData): Boolean {
        val pulse = summary.averagePulse?.let { String.format(Locale.US, "%.0f уд/хв", it) } ?: "—"
        val sleep = summary.sleepHours?.let { "$it год" } ?: "—"
        val text = "Годування: ${grams(summary.feedGrams)} г · пульс: $pulse · сон: $sleep"
        val builder = base(CHANNEL_SUMMARY, "Підсумок дня $date: $petName", text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
        return post(ID_SUMMARY, builder)
    }

    open fun showTest(): Boolean =
        post(ID_TEST, base(CHANNEL_REMINDERS, "VetCare", "Тестове сповіщення: усе працює"))

    open fun cancelReminder() = manager.cancel(ID_REMINDER)

    /** Після logout/зміни акаунта жодне сповіщення попередньої сесії не лишається. */
    open fun cancelAll() = manager.cancelAll()

    private fun actionIntent(action: String, owner: DataOwner, eventId: String): PendingIntent {
        val intent = Intent(context, FeedingActionReceiver::class.java)
            .setAction(action)
            .putExtra(FeedingActionReceiver.EXTRA_USER_ID, owner.userId)
            .putExtra(FeedingActionReceiver.EXTRA_LOGIN_ID, owner.loginId)
            .putExtra(FeedingActionReceiver.EXTRA_EVENT_ID, eventId)
        // Явний intent, immutable; унікальний requestCode — окремий PendingIntent на дію й подію.
        return PendingIntent.getBroadcast(
            context,
            (action + eventId).hashCode(),
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    private fun openAppIntent(): PendingIntent =
        PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE
        )

    private fun grams(value: Double): String =
        if (value % 1.0 == 0.0) value.toLong().toString() else String.format(Locale.US, "%.1f", value)

    companion object {
        const val CHANNEL_REMINDERS = "feeding_reminders"
        const val CHANNEL_ALERTS = "threshold_alerts"
        const val CHANNEL_PROGRESS = "feeding_progress"
        const val CHANNEL_SUMMARY = "daily_summary"

        const val ID_REMINDER = 1001
        const val ID_PROGRESS = 1002
        const val ID_SUMMARY = 1003
        const val ID_TEST = 1004
        const val ID_ALERT_BASE = 2000
    }
}
