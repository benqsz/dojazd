package app.dojazd.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit

/**
 * When the widgets are brought up to date while nothing of the app is on screen.
 *
 * - With live data, every [REFRESH_SECONDS]: the shortest Android runs
 *   repeating work at.
 * - At once, when the user taps a widget's refresh button or chooses its stop.
 * - From the timetable alone, without the network, a little after the first
 *   departure listed has left. The alarm for that does not wake the phone: a
 *   phone asleep shows no widget, and the alarm goes off as soon as it wakes.
 */
internal object WidgetWork {
    /** How often the widgets are refreshed with live data, in seconds. */
    const val REFRESH_SECONDS = 15 * 60

    /** Starts the regular refresh, unless it runs already. Called whenever there is a widget to keep up to date. */
    fun start(context: Context) {
        val request =
            PeriodicWorkRequestBuilder<RefreshWorker>(REFRESH_SECONDS.toLong(), TimeUnit.SECONDS)
                .setInputData(workDataOf(FETCH_LIVE to true))
                .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(REGULAR, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    /** Stops everything, once the last widget has left the home screen. */
    fun stop(context: Context) {
        val manager = WorkManager.getInstance(context)
        manager.cancelUniqueWork(REGULAR)
        manager.cancelUniqueWork(ONCE)
        context.getSystemService(AlarmManager::class.java).cancel(tick(context))
    }

    /** Works the widgets out again from the timetable [seconds] from now, or the next time the phone is awake after that. */
    fun tickIn(
        context: Context,
        seconds: Int,
    ) {
        val at = SystemClock.elapsedRealtime() + seconds.coerceAtLeast(MIN_TICK_SECONDS) * MILLIS
        context.getSystemService(AlarmManager::class.java).set(AlarmManager.ELAPSED_REALTIME, at, tick(context))
    }

    /** Brings the widgets up to date now, fetching live data first when [fetchLive] says so. */
    fun refresh(
        context: Context,
        fetchLive: Boolean,
    ) {
        val request = OneTimeWorkRequestBuilder<RefreshWorker>().setInputData(workDataOf(FETCH_LIVE to fetchLive)).build()
        // A refresh with live data asked for while one without waits takes its place, never the other way round.
        val policy = if (fetchLive) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP
        WorkManager.getInstance(context).enqueueUniqueWork(ONCE, policy, request)
    }

    private fun tick(context: Context): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            0,
            Intent(context, TickReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    /** The alarm of [tickIn] going off. The work itself is handed on, as a receiver has only moments to do its own. */
    class TickReceiver : BroadcastReceiver() {
        override fun onReceive(
            context: Context,
            intent: Intent,
        ) = refresh(context, fetchLive = false)
    }

    /** Brings every widget up to date, fetching live data first when its input says so. */
    class RefreshWorker(
        context: Context,
        parameters: WorkerParameters,
    ) : CoroutineWorker(context, parameters) {
        override suspend fun doWork(): Result {
            applicationContext.widgets.refresh(fetchLive = inputData.getBoolean(FETCH_LIVE, false))
            return Result.success()
        }
    }

    private const val REGULAR = "widgets-regular"
    private const val ONCE = "widgets-once"
    private const val FETCH_LIVE = "fetch-live"

    /** Not more often than this, however close together the departures are. */
    private const val MIN_TICK_SECONDS = 60
    private const val MILLIS = 1000L
}
