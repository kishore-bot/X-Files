package com.xfiles.android.reminders

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.xfiles.android.R
import com.xfiles.android.widget.WidgetActions
import com.xfiles.fily.FilyReminders
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Lets the worker and the application (not Hilt entry points) reach the user's reminders. */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface ReminderEntryPoint {
    fun reminders(): FilyReminders
}

private const val WORK = "reminders"
private const val CHANNEL = "reminders"
private const val NOTICE_ID = 7301
private const val MORNING_HOUR = 9

private fun reminders(context: Context): FilyReminders =
    EntryPointAccessors.fromApplication(context.applicationContext, ReminderEntryPoint::class.java).reminders()

/** Runs the daily check only while there are reminders. Off the start-up path, on its own IO coroutine. */
internal fun Application.keepRemindersScheduled() {
    CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
        var scheduled = false
        reminders(this@keepRemindersScheduled).all.map { it.isNotEmpty() }.distinctUntilChanged().collect { any ->
            if (any) {
                // Around 9 in the morning. Android may run it later to save battery, so no exact-alarm permission is needed.
                val now = LocalDateTime.now()
                val today = now.toLocalDate().atTime(MORNING_HOUR, 0)
                val next = if (now.isBefore(today)) today else today.plusDays(1)
                val daily = PeriodicWorkRequestBuilder<ReminderWorker>(1, TimeUnit.DAYS)
                    .setInitialDelay(Duration.between(now, next).toMinutes(), TimeUnit.MINUTES)
                    .build()
                WorkManager.getInstance(this@keepRemindersScheduled).enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, daily)
                scheduled = true
            } else if (scheduled) {
                WorkManager.getInstance(this@keepRemindersScheduled).cancelUniqueWork(WORK)
                scheduled = false
            }
        }
    }
}

/** Posts one notification when any reminder reached 30, 7 or 1 days before its date, or the day itself. */
class ReminderWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val reminders = reminders(applicationContext)
        val today = LocalDate.now().toEpochDay()
        val due = reminders.dueNotices(today)
        // While notifications are off nothing is marked as shown, so the notice comes once they are turned on.
        if (due.isEmpty() || !post(due.size)) return Result.success()
        // The app changes reminders on the main thread; doing the same here keeps the saves in order.
        withContext(Dispatchers.Main) { reminders.markNoticed(due, today) }
        return Result.success()
    }

    /** The text never names the file: it would show on the lock screen, and past the app lock. */
    private fun post(count: Int): Boolean {
        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Document reminders", NotificationManager.IMPORTANCE_DEFAULT)
                .apply { description = "When a document you asked about is about to expire or fall due." },
        )
        if (!manager.areNotificationsEnabled() ||
            manager.getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE
        ) {
            return false
        }
        val open = PendingIntent.getActivity(
            applicationContext, NOTICE_ID, WidgetActions.button(applicationContext, WidgetActions.REMINDERS),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notice = Notification.Builder(applicationContext, CHANNEL)
            .setSmallIcon(R.drawable.ic_widget_open)
            .setContentTitle(if (count == 1) "A document date is coming up" else "$count document dates are coming up")
            .setContentText("Open Xfiles to see the details.")
            .setCategory(Notification.CATEGORY_REMINDER)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        manager.notify(NOTICE_ID, notice)
        return true
    }
}
