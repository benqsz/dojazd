package app.dojazd.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.annotation.StringRes
import androidx.glance.appwidget.updateAll
import app.dojazd.DojazdApplication
import app.dojazd.MainActivity
import app.dojazd.R
import app.dojazd.data.AppSettings
import app.dojazd.data.DepartureBoard
import app.dojazd.data.Live
import app.dojazd.data.LiveRepository
import app.dojazd.data.StopRef
import app.dojazd.data.TimetableRepository
import app.dojazd.data.departureBoard
import app.dojazd.data.stopIds
import app.dojazd.provider.CityConfig
import app.dojazd.provider.CityRegistry
import app.dojazd.realtime.LiveTrips
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.LocalDate

internal val Context.widgets: DepartureWidgets get() = (applicationContext as DojazdApplication).container.widgets

/**
 * What one widget shows, as facts. They are put into words when the widget is
 * drawn, in the language it is drawn in, so a change of language needs nothing
 * worked out again.
 */
internal sealed interface WidgetBoard {
    /** No stop has been chosen for the widget yet. */
    data object Unset : WidgetBoard

    /** The departures of the stop called [title] cannot be shown, for [reason]. */
    data class Unavailable(
        val title: String,
        val reason: Reason,
    ) : WidgetBoard

    /** The timetable has run out: [since] was its last day of service. */
    data class Expired(
        val title: String,
        val since: LocalDate,
    ) : WidgetBoard

    /** The next departures from the stop called [title]. */
    class Departures(
        val title: String,
        /** True when live data is among the times. */
        val live: Boolean,
        val board: DepartureBoard,
    ) : WidgetBoard {
        /** How many seconds from when this was worked out its first departure leaves; null when there is none. */
        val nextIn: Int? get() = board.departures.firstOrNull()?.let { it.time - board.now.secondsOfDay }
    }

    enum class Reason(
        @param:StringRes val text: Int,
        /** True when choosing the stop again is what helps. */
        val chooseAgain: Boolean,
    ) {
        /** The stop is in another city than the one the app is set to. */
        OTHER_CITY(R.string.widget_other_city, chooseAgain = true),

        /** The city's timetable is not on the phone. */
        NO_TIMETABLE(R.string.widget_no_timetable, chooseAgain = false),

        /** The timetable no longer has the stop. */
        STOP_GONE(R.string.widget_stop_gone, chooseAgain = true),
    }
}

/**
 * The widgets on the home screen that show the departures from a stop: which
 * stop each one shows, and what it shows of it now.
 *
 * A widget shows the timetable, worked out on the phone, and live times where
 * the user has live data on. Those are fetched for it when the user taps its
 * refresh button and, on its own, about every quarter of an hour, which is as
 * often as Android lets work in the background run (see [WidgetWork]).
 */
class DepartureWidgets(
    private val context: Context,
    scope: CoroutineScope,
    private val registry: CityRegistry,
    private val settings: AppSettings,
    private val timetables: TimetableRepository,
    private val live: LiveRepository,
) {
    private val store = WidgetStore(context)
    private val provider = ComponentName(context, DeparturesWidgetReceiver::class.java)

    private val drawn = MutableStateFlow<Map<Int, WidgetBoard>>(emptyMap())

    /** What each widget shows, by the id the home screen gave it. A widget not in here has not been worked out since the app started. */
    internal val boards: StateFlow<Map<Int, WidgetBoard>> = drawn.asStateFlow()

    private val awaited = MutableStateFlow(false)

    /** True from the tap on a refresh button until the departures it asked for are there. */
    internal val refreshing: StateFlow<Boolean> = awaited.asStateFlow()

    /** One refresh at a time. */
    private val work = Mutex()

    /** The live data fetched last and the city it is of, kept for as long as it is fresh. */
    private var fetched: Pair<String, Live.Ready<LiveTrips>>? = null

    /** What the boards were last worked out from. */
    private var workedOutFrom: Inputs? = null

    /** What of the app's state the widgets depend on. */
    private data class Inputs(
        val live: Boolean,
        val cityId: String?,
        val language: String?,
        val timetable: String?,
    )

    init {
        scope.launch {
            // An app stopped by force loses what it had scheduled, and nothing but the app starting brings it back.
            if (hasWidgets()) WidgetWork.start(context)
            // What the widgets show follows the app's settings and its timetable at once, not at the next refresh.
            var before: Inputs? = null
            combine(live.enabled, settings.cityId, settings.language, timetables.status.map { it.stamp }, ::Inputs)
                .distinctUntilChanged()
                .collect { now ->
                    val was = before
                    before = now
                    // Not at the start of the app, when nothing has changed yet, and not for a change the widgets brought
                    // about themselves by opening the timetable. Live data switched on is fetched right away.
                    if (was != null && hasWidgets()) refresh(fetchLive = now.live && !was.live) { workedOutFrom != now }
                }
        }
    }

    private fun hasWidgets() = AppWidgetManager.getInstance(context).getAppWidgetIds(provider).isNotEmpty()

    /** False on a home screen that cannot be asked to take a widget; one can still be put there by hand. */
    val canPin: Boolean get() = AppWidgetManager.getInstance(context).isRequestPinAppWidgetSupported

    /** Asks the home screen for a widget that shows [stop]. Where it goes, and whether, is then between the user and the home screen. */
    fun pin(stop: StopRef) {
        val chosen = Intent(context, WidgetPinReceiver::class.java).putExtra(EXTRA_STOP, stop.toJson())
        // The home screen writes the id of the new widget into this intent, so it must be free to change it.
        val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val whenPlaced = PendingIntent.getBroadcast(context, 0, chosen, PendingIntent.FLAG_UPDATE_CURRENT or mutable)
        AppWidgetManager.getInstance(context).requestPinAppWidget(provider, null, whenPlaced)
    }

    /** The stop [intent] carries from [pin], or null when it carries none. */
    internal fun pinned(intent: Intent): StopRef? = intent.getStringExtra(EXTRA_STOP)?.let(StopRef::fromJson)

    /** Makes the widget [appWidgetId] show [stop], and fetches its departures. */
    internal fun configure(
        appWidgetId: Int,
        stop: StopRef,
    ) {
        store.set(appWidgetId, stop)
        WidgetWork.start(context)
        WidgetWork.refresh(context, fetchLive = true)
    }

    /** The widgets [appWidgetIds] were taken off the home screen. */
    internal fun forget(appWidgetIds: IntArray) {
        store.remove(appWidgetIds)
        drawn.value -= appWidgetIds.toSet()
    }

    /** The home screen was restored from another phone: the widgets [old] are now [new], place by place. */
    internal fun moved(
        old: IntArray,
        new: IntArray,
    ) = store.move(old, new)

    /** Opens the app at the departures of the widget [appWidgetId]'s stop. */
    internal fun openApp(appWidgetId: Int): Intent =
        Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(EXTRA_WIDGET, appWidgetId)

    /** The stop of the widget that [intent] opened the app from; null when the app was opened any other way. */
    fun stopOpenedBy(intent: Intent): StopRef? {
        // Coming back through the list of recent apps brings the old intent along, long after the tap it was for.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return null
        val appWidgetId = intent.getIntExtra(EXTRA_WIDGET, AppWidgetManager.INVALID_APPWIDGET_ID)
        return if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) null else store.stop(appWidgetId)
    }

    /** Says on the widgets that a refresh is on its way. */
    internal suspend fun announceRefresh() {
        awaited.value = true
        DeparturesWidget().updateAll(context)
    }

    /** Works out anew what every widget shows (see [compute]) and has the home screen draw it. */
    internal suspend fun refresh(
        fetchLive: Boolean,
        needed: () -> Boolean = { true },
    ) {
        if (compute(fetchLive, needed)) DeparturesWidget().updateAll(context)
    }

    /**
     * Works out what every widget shows now. With [fetchLive], live data is
     * fetched first, when the user has it on; without, what was fetched last is
     * used while it is fresh, and the timetable alone after that.
     *
     * [needed] is asked once no other refresh is running, and nothing is worked
     * out when it says no: what was asked for may have come with the refresh
     * that was waited for. False then.
     */
    internal suspend fun compute(
        fetchLive: Boolean,
        needed: () -> Boolean = { true },
    ): Boolean =
        work.withLock {
            if (!needed()) return@withLock false
            try {
                val stops = AppWidgetManager.getInstance(context).getAppWidgetIds(provider).associateWith(store::stop)
                val city = settings.cityId.value?.let(registry::byId)
                if (fetchLive && city != null && stops.values.any { it?.cityId == city.id }) {
                    when (val trips = live.tripsNow(city)) {
                        is Live.Ready -> fetched = city.id to trips

                        Live.Off -> fetched = null

                        // A fetch that failed leaves what the one before it brought, for as long as that is fresh.
                        else -> Unit
                    }
                }
                // Once stale, the delays of a whole city are only memory held.
                fetched = fetched?.takeIf { (cityId, trips) -> cityId == city?.id && trips.isFresh() && settings.data.value.liveWanted }
                val trips = fetched?.second?.value
                val boards = stops.mapValues { (_, stop) -> board(stop, city, trips) }
                drawn.value = boards
                workedOutFrom =
                    Inputs(settings.data.value.liveWanted, settings.cityId.value, settings.language.value, timetables.status.value.stamp)
                // The list is right until its first departure has left; the regular refresh comes soon enough for anything later.
                val nextIn = boards.values.mapNotNull { (it as? WidgetBoard.Departures)?.nextIn }.minOrNull()
                if (nextIn != null && nextIn < WidgetWork.REFRESH_SECONDS) WidgetWork.tickIn(context, nextIn + AFTER_DEPARTURE_SECONDS)
                true
            } finally {
                // Only the refresh a tap asked for ends the wait for it, not one from the timetable alone that came in between.
                if (fetchLive) awaited.value = false
            }
        }

    private suspend fun board(
        stop: StopRef?,
        city: CityConfig?,
        trips: LiveTrips?,
    ): WidgetBoard {
        stop ?: return WidgetBoard.Unset
        if (city == null || city.id != stop.cityId) return WidgetBoard.Unavailable(stop.title, WidgetBoard.Reason.OTHER_CITY)
        if (!timetables.ensureOpen(city)) return WidgetBoard.Unavailable(stop.title, WidgetBoard.Reason.NO_TIMETABLE)
        val stopIds = timetables.stopIds(stop)
        if (stopIds.isEmpty()) return WidgetBoard.Unavailable(stop.title, WidgetBoard.Reason.STOP_GONE)
        val board =
            timetables.departureBoard(city, stopIds, trips, ROWS, alerts = false)
                ?: return WidgetBoard.Unavailable(stop.title, WidgetBoard.Reason.NO_TIMETABLE)
        // As in the app: a timetable that has run out lists nothing, which without a word looks like a night without departures.
        if (board.departures.isEmpty()) {
            timetables.status.value
                .expiredSince(board.now.date)
                ?.let { return WidgetBoard.Expired(stop.title, it) }
        }
        return WidgetBoard.Departures(stop.title, live = trips != null, board)
    }

    internal companion object {
        /** The extra of an intent that opens the app, naming the widget it was opened from. */
        const val EXTRA_WIDGET = "app.dojazd.widget"

        /** The extra that carries the stop chosen for a widget the home screen was asked to take. */
        private const val EXTRA_STOP = "app.dojazd.widget.stop"

        /** More than a widget of any size shows without scrolling, so that scrolling it finds some more. */
        private const val ROWS = 12

        /** A departure stays on the list this long after its time: a vehicle is seldom gone on the second. */
        private const val AFTER_DEPARTURE_SECONDS = 30
    }
}
