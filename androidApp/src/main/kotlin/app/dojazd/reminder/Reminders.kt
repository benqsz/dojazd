package app.dojazd.reminder

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.edit
import androidx.core.net.toUri
import app.dojazd.DojazdApplication
import app.dojazd.MainActivity
import app.dojazd.R
import app.dojazd.data.AppSettings
import app.dojazd.inLanguage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * One reminder to set off on a journey: a notification [leadMinutes] before the
 * moment to leave. A journey can have several, each with its own lead. What the
 * notification says is kept here as facts, and put into words when it is shown.
 */
@Serializable
data class Reminder(
    /** Which journey this is for (see `Screen.Journey.id`). */
    val journeyId: String,
    val leadMinutes: Int,
    /** When to set off, in epoch seconds, by the timetable. */
    val setOff: Long,
    /** Where the journey goes. */
    val to: String,
    /** The first vehicle to get on: its line, where, and when by the clock. All null for a journey on foot. */
    val line: String? = null,
    val stop: String? = null,
    val departs: String? = null,
) {
    val id: String get() = "$journeyId/$leadMinutes"

    /** When the notification is due, in epoch seconds. */
    val at: Long get() = setOff - leadMinutes * SECONDS_PER_MINUTE
}

/**
 * The reminders to set off, kept on the phone and handed to the system as
 * alarms. They are worked out from the timetable when they are set and go off
 * without the app or the network: a delay that comes up later does not move them.
 *
 * The alarms are exact ones, as an alarm the system may hold back for minutes
 * is no reminder to catch a vehicle by. They need the user's leave (see
 * [canBeExact]), without which no reminder can be set. Alarms
 * are lost when the phone restarts and when the app is stopped by force, so
 * they are set again at every start of the app, and of the phone while there
 * are any (see [restore] and [listen]).
 */
class Reminders(
    private val context: Context,
    scope: CoroutineScope,
    private val settings: AppSettings,
) {
    private val prefs = context.getSharedPreferences("reminders", Context.MODE_PRIVATE)
    private val alarms = context.getSystemService(AlarmManager::class.java)
    private val notifications = context.getSystemService(NotificationManager::class.java)

    // Read when first asked for, which at the start of the app is off the main thread (see below).
    private val kept by lazy { MutableStateFlow(load()) }

    /** Every reminder still to come. */
    val all: StateFlow<List<Reminder>> get() = kept

    init {
        scope.launch {
            // There from the start, so that the reminders can be found in the system's settings before the first goes off.
            ensureChannel(words())
            restore()
            listen(kept.value.isNotEmpty())
        }
    }

    /** The context to take texts from, in the language chosen in the app. */
    private fun words() = context.inLanguage(settings.language.value)

    /** False until the user lets the app set exact alarms, which reminders cannot do without. */
    val canBeExact: Boolean get() = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()

    /** False when the user has the app's notifications switched off, so that a reminder would not be seen. */
    val canNotify: Boolean get() = notifications.areNotificationsEnabled()

    /**
     * Makes the reminders of the journey [journeyId] exactly [reminders]: those
     * it had and no longer has are dropped, the others set. None at all removes them.
     */
    @Synchronized
    fun set(
        journeyId: String,
        reminders: List<Reminder>,
    ) {
        val (old, others) = kept.value.partition { it.journeyId == journeyId }
        old.filter { before -> reminders.none { it.id == before.id } }.forEach(::cancel)
        // Stored first, which switches the receiver on before there is an alarm for it.
        store(others + reminders)
        reminders.forEach(::schedule)
    }

    /**
     * Sets every alarm again, as the system keeps none across a restart, and
     * lets go of the reminders that were due meanwhile. One that was due while
     * the phone was off is shown now, when it is not too late for it (see [showInTime]).
     */
    @Synchronized
    fun restore() {
        val now = System.currentTimeMillis() / MILLIS
        val (past, coming) = kept.value.partition { it.at <= now }
        past.forEach(::showInTime)
        coming.forEach(::schedule)
        if (past.isNotEmpty()) store(coming)
    }

    /** The alarm of the reminder [id] went off: it is shown, and done with. */
    @Synchronized
    fun fire(id: String) {
        val reminder = kept.value.firstOrNull { it.id == id } ?: return
        showInTime(reminder)
        store(kept.value - reminder)
    }

    /**
     * Shows [reminder] unless the moment to set off is well behind: an alarm the
     * system held back that long, or a phone switched on that late, would only
     * tell the user to leave for a vehicle that has gone.
     */
    private fun showInTime(reminder: Reminder) {
        if (System.currentTimeMillis() / MILLIS <= reminder.setOff + LATE_SECONDS) show(reminder)
    }

    private fun schedule(reminder: Reminder) {
        val at = reminder.at * MILLIS
        val alarm = alarm(reminder)
        // Without leave to set exact alarms there is no alarm: the reminder stays kept, and is set once leave is given.
        if (!canBeExact) return
        try {
            // Waking the phone, and going off in its deepest sleep too: a reminder that waits for the screen comes too late.
            alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, alarm)
        } catch (e: SecurityException) {
            // Leave was taken back in between: as above.
        }
    }

    private fun cancel(reminder: Reminder) = alarms.cancel(alarm(reminder))

    /** What the system is asked to send when [reminder] is due. The same for the same reminder, so that it can be taken back. */
    private fun alarm(reminder: Reminder): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            0,
            Intent(context, ReminderReceiver::class.java).setAction(ACTION_FIRE).setData("$SCHEME:${reminder.id}".toUri()),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun show(reminder: Reminder) {
        val words = words()
        // Again, as its name follows the language.
        ensureChannel(words)
        // By the clock as it is now, not by the lead asked for: an alarm held back by the system still says the truth.
        val minutes = ((reminder.setOff - System.currentTimeMillis() / MILLIS + SECONDS_PER_MINUTE - 1) / SECONDS_PER_MINUTE).toInt()
        val title =
            if (minutes > 0) words.getString(R.string.reminder_title_in, minutes) else words.getString(R.string.reminder_title_now)
        val text =
            if (reminder.line != null && reminder.stop != null && reminder.departs != null) {
                words.getString(R.string.reminder_text_ride, reminder.to, reminder.line, reminder.stop, reminder.departs)
            } else {
                words.getString(R.string.reminder_text_walk, reminder.to)
            }
        val open =
            PendingIntent.getActivity(
                context,
                0,
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        val notification =
            Notification
                .Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_notifications)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setCategory(Notification.CATEGORY_REMINDER)
                .setContentIntent(open)
                .setAutoCancel(true)
                .setTimeoutAfter((reminder.setOff * MILLIS - System.currentTimeMillis()).coerceAtLeast(0) + STAYS_MILLIS)
                .build()
        // One notification per journey: a later reminder of the same journey takes the place of an earlier one.
        notifications.notify(reminder.journeyId.hashCode(), notification)
    }

    /** The channel the reminders are shown in, named in the language of [words]. Making it anew changes nothing but the name. */
    private fun ensureChannel(words: Context) =
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, words.getString(R.string.reminder_channel), NotificationManager.IMPORTANCE_HIGH),
        )

    private fun store(reminders: List<Reminder>) {
        if (reminders.isEmpty() != kept.value.isEmpty()) listen(reminders.isNotEmpty())
        kept.value = reminders
        prefs.edit { putString(KEY, json.encodeToString(serializer, reminders)) }
    }

    /**
     * Switches the receiver of the alarms on or off. It is off while there is no
     * reminder, so that the app is not started at every start of the phone to set
     * alarms it does not have.
     */
    private fun listen(on: Boolean) =
        context.packageManager.setComponentEnabledSetting(
            ComponentName(context, ReminderReceiver::class.java),
            if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP,
        )

    private fun load(): List<Reminder> =
        try {
            prefs.getString(KEY, null)?.let { json.decodeFromString(serializer, it) }.orEmpty()
        } catch (e: SerializationException) {
            emptyList()
        } catch (e: IllegalArgumentException) {
            emptyList()
        }

    /** Receives the alarms of the reminders, and the news that they have to be set again. */
    class ReminderReceiver : BroadcastReceiver() {
        override fun onReceive(
            context: Context,
            intent: Intent,
        ) {
            val reminders = (context.applicationContext as DojazdApplication).container.reminders
            when (intent.action) {
                ACTION_FIRE -> intent.data?.schemeSpecificPart?.let(reminders::fire)

                // The phone has started, or leave to set exact alarms was given: every alarm is set anew.
                else -> reminders.restore()
            }
        }
    }

    internal companion object {
        /** The longest lead a reminder can be given, in minutes. */
        const val MAX_LEAD_MINUTES = 180

        private const val KEY = "reminders"
        private const val CHANNEL = "reminders"
        private const val ACTION_FIRE = "app.dojazd.reminder.FIRE"
        private const val SCHEME = "dojazd-reminder"
        private const val MILLIS = 1000L

        /** A reminder that comes later than this after the moment to set off is not shown. */
        private const val LATE_SECONDS = 5 * 60L

        /** How long a reminder stays up after the moment to set off, unless dismissed. */
        private const val STAYS_MILLIS = 30 * 60 * MILLIS

        private val json = Json { ignoreUnknownKeys = true }
        private val serializer = ListSerializer(Reminder.serializer())
    }
}

private const val SECONDS_PER_MINUTE = 60L
