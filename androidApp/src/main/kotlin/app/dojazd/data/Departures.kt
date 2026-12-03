package app.dojazd.data

import app.dojazd.gtfs.LocalMoment
import app.dojazd.gtfs.serviceDayStart
import app.dojazd.provider.CityConfig
import app.dojazd.realtime.LiveBoard
import app.dojazd.realtime.LiveDeparture
import app.dojazd.realtime.LiveTrips
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** The departures from a stop still to come at [now], with what live data adds to them. */
class DepartureBoard(
    val now: LocalMoment,
    val departures: List<LiveDeparture>,
    /** Every line among the departures looked at, shown or not: the lines a service alert at the stop can be about. */
    val lineIds: Set<Long>,
)

/**
 * The next [shown] departures from [stopIds] in [city], in the order they are
 * expected, with [liveTrips] applied when there are any. Null when no
 * timetable is open.
 *
 * Far more departures are looked at than shown, for the vehicles running late
 * and for [DepartureBoard.lineIds]. A caller that needs neither, having no live
 * data and no alerts to match, sets [alerts] to false and has only those
 * shown looked up.
 */
suspend fun TimetableRepository.departureBoard(
    city: CityConfig,
    stopIds: List<Long>,
    liveTrips: LiveTrips?,
    shown: Int,
    alerts: Boolean = true,
): DepartureBoard? {
    val now = LocalMoment.now(city.timezone)
    val midnight = serviceDayStart(now.date, city.timezone)
    // Without live data a departure that is due is gone; with it, a late one may still come.
    val from = if (liveTrips != null) now.secondsOfDay - LATE_WINDOW_SECONDS else now.secondsOfDay
    val limit = if (liveTrips != null || alerts) QUERY_LIMIT else shown
    return query { it.upcomingDepartures(stopIds, now.date, from, limit = limit) }?.let { departures ->
        DepartureBoard(
            now = now,
            departures = LiveBoard.merge(departures, liveTrips, midnight, now.secondsOfDay, shown),
            lineIds = departures.mapTo(HashSet()) { it.line.id },
        )
    }
}

/**
 * A stop, or the boarding points of one, named in a way that outlives the
 * timetable it was chosen in: the row ids screens use change with every
 * import, the ids of the operator's feed do not. What lives outside the app's
 * screens, such as a widget on the home screen, remembers its stop this way.
 */
@Serializable
data class StopRef(
    val cityId: String,
    /** What the stop is called where it is shown. */
    val title: String,
    /** The name the boarding points share, by which they are found again should the feed renumber them. */
    val name: String,
    /** `stop_id` of each boarding point in the timetable feed. */
    val gtfsIds: List<String>,
) {
    /** This stop as text, for keeping it or handing it on; [fromJson] reads it back. */
    fun toJson(): String = Json.encodeToString(serializer(), this)

    companion object {
        /** The stop [text] holds, or null when it holds none this version of the app can read. */
        fun fromJson(text: String): StopRef? =
            try {
                Json.decodeFromString(serializer(), text)
            } catch (e: SerializationException) {
                null
            }
    }
}

/** [stopIds] of the open timetable, shown as [title], as a [StopRef]; null when no timetable is open or none of the stops is in it. */
suspend fun TimetableRepository.stopRef(
    city: CityConfig,
    title: String,
    stopIds: List<Long>,
): StopRef? =
    query { timetable -> stopIds.mapNotNull(timetable::stop) }
        ?.takeIf { it.isNotEmpty() }
        ?.let { stops -> StopRef(city.id, title, stops.first().name, stops.map { it.gtfsId }.filter { it.isNotEmpty() }) }

/** The rows of [ref]'s boarding points in the open timetable; empty when it has none of them, or none is open. */
suspend fun TimetableRepository.stopIds(ref: StopRef): List<Long> =
    query { timetable ->
        ref.gtfsIds
            .mapNotNull { timetable.stopByGtfsId(it)?.id }
            // A feed that has renumbered its stops still has them under their name.
            .ifEmpty { timetable.boardingStops().filter { it.name == ref.name }.map { it.id } }
    }.orEmpty()

/** Late vehicles are looked for among departures timetabled up to this long ago... */
private const val LATE_WINDOW_SECONDS = 30 * 60

/** ...of which a busy stop can have many. */
private const val QUERY_LIMIT = 300
