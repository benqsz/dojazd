package app.dojazd.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.dojazd.data.CityDataRepository
import app.dojazd.data.PlannerRepository
import app.dojazd.data.TimetableRepository
import app.dojazd.provider.CityConfig
import app.dojazd.routing.Endpoint
import app.dojazd.routing.Journey
import app.dojazd.routing.Leg
import kotlinx.coroutines.delay
import kotlinx.datetime.LocalDate

/**
 * What has been found so far; [searchedUntil] is where a search for later journeys continues.
 * Walking all the way, when offered, is kept apart in [walk] and listed once. [start] is
 * the time searched from, or with [arriveBy], the time to arrive by.
 */
internal class Results(
    val rides: List<Journey>,
    val walk: Journey?,
    val searchedUntil: Int?,
    val start: Int,
    val arriveBy: Boolean = false,
) {
    val journeys: List<Journey> =
        run {
            val firstVehicle = rides.mapNotNull { journey -> journey.legs.firstOrNull { it is Leg.Ride }?.departure }.minOrNull()
            when {
                walk == null -> rides

                // With nothing else to offer, even a long walk is an answer.
                rides.isEmpty() -> listOf(walk)

                walk.arrival - walk.departure >= WALK_MAX_SECONDS -> rides

                // Listed by when they leave, and the walk can leave last of all.
                arriveBy -> rides + walk

                // Something leaves soon: that comes first, walking right after it.
                firstVehicle != null && firstVehicle - start <= SOON_SECONDS -> listOf(rides.first(), walk) + rides.drop(1)

                else -> rides + walk
            }
        }
}

/** Walking all the way is offered only when it is shorter than this... */
private const val WALK_MAX_SECONDS = 15 * 60

/** ...and listed second when a vehicle comes within this, otherwise last. */
private const val SOON_SECONDS = 10 * 60

/** What a search is kept under in [JourneySearches]: what was asked for, in which timetable, and from when. */
internal data class SearchKey(
    val cityId: String,
    /** When the timetable searched was imported (see [TimetableRepository.Status.stamp]). */
    val timetable: String?,
    val request: Screen.Journeys,
    val epochDay: Long,
    val seconds: Int,
)

/**
 * The searches behind the lists of journeys still open, kept apart from the
 * screens so that a list comes back as it was left, with the journeys loaded
 * earlier and later, when the user returns to it from a journey. A list closed
 * takes its search with it (see [forget]); of those open, only the few used last
 * are kept.
 */
class JourneySearches {
    // In the order they were last used, the oldest first.
    private val kept = LinkedHashMap<SearchKey, JourneySearch>(MAX_KEPT_SEARCHES + 1, LOAD_FACTOR, true)

    internal fun getOrPut(
        key: SearchKey,
        create: () -> JourneySearch,
    ): JourneySearch =
        kept.getOrPut(key, create).also {
            while (kept.size > MAX_KEPT_SEARCHES) kept.remove(kept.keys.first())
        }

    /** Lets go of the searches behind the list of [request], once it is closed: asked for again, it is searched anew. */
    fun forget(request: Screen.Journeys) {
        kept.keys.removeAll { it.request == request }
    }
}

private const val MAX_KEPT_SEARCHES = 4
private const val LOAD_FACTOR = 0.75f

/**
 * One search for journeys and what it has found so far. It starts at the time
 * asked for; journeys leaving later or earlier are added when the user reaches
 * for them, and those already listed stay where they are. With [arriveBy] the
 * time is the one to arrive by: the search finds the last journeys that make it,
 * and only earlier ones can be added.
 */
internal class JourneySearch(
    private val planner: PlannerRepository,
    private val cityData: CityDataRepository,
    private val city: CityConfig,
    private val date: LocalDate,
    private val from: Endpoint,
    private val to: Endpoint,
    private val startSeconds: Int,
    private val arriveBy: Boolean = false,
) {
    var results by mutableStateOf<Results?>(null)
        private set
    var loadingLater by mutableStateOf(false)
        private set
    var loadingEarlier by mutableStateOf(false)
        private set

    /** The earliest time searched so far; asking for earlier journeys searches the hour before it. */
    private var searchedFrom = startSeconds

    /** Whether the last [start] could not search at all, as the timetable could not be read: its empty list is not an answer to keep. */
    private var failed = false

    /** Whether [start] is still to be called: before the first search, and again after one that could not be made. */
    val needsStart: Boolean get() = results == null || failed

    suspend fun start() {
        val plan = planner.plan(date, from, to, startSeconds, cityData.walks(city), arriveBy)
        failed = plan == null
        val journeys = plan?.journeys.orEmpty()
        searchedFrom = plan?.searchedFrom ?: startSeconds
        results =
            Results(
                rides = journeys.filter { it.rides > 0 },
                walk = journeys.firstOrNull { it.rides == 0 },
                searchedUntil = plan?.searchedUntil,
                start = startSeconds,
                arriveBy = arriveBy,
            )
    }

    /** Adds the journeys leaving after the last time searched. */
    suspend fun loadLater() {
        val current = results ?: return
        val until = current.searchedUntil ?: return
        if (loadingLater) return
        loadingLater = true
        try {
            val started = System.currentTimeMillis()
            val plan = planner.plan(date, from, to, until + 1, cityData.walks(city))
            waitAtLeast(started)
            // Walking all the way is listed once.
            val later = plan?.journeys.orEmpty().filter { it.rides > 0 }
            val latest = results ?: current
            results = Results(distinctJourneys(latest.rides + later), latest.walk, plan?.searchedUntil, latest.start, latest.arriveBy)
        } finally {
            loadingLater = false
        }
    }

    /**
     * Adds the journeys of the hour before the earliest time searched, above
     * those listed. Returns how many it added, or null when there was nothing to do.
     */
    suspend fun loadEarlier(): Int? {
        val current = results ?: return null
        if (loadingEarlier || searchedFrom <= 0) return null
        loadingEarlier = true
        try {
            val started = System.currentTimeMillis()
            val firstRide = current.rides.firstOrNull()?.departure ?: searchedFrom
            val earlierFrom = (searchedFrom - EARLIER_WINDOW_SECONDS).coerceAtLeast(0)
            val plan = planner.plan(date, from, to, earlierFrom, cityData.walks(city))
            waitAtLeast(started)
            // This search is one for journeys leaving from a time on, so those of it that come too late are left out here.
            val earlier =
                plan?.journeys.orEmpty().filter {
                    it.rides > 0 && it.departure < firstRide && (!arriveBy || it.arrival <= startSeconds)
                }
            val latest = results ?: current
            // The journeys on screen are kept in place by their keys as the new ones go in above them.
            results = Results(distinctJourneys(earlier + latest.rides), latest.walk, latest.searchedUntil, latest.start, latest.arriveBy)
            searchedFrom = earlierFrom
            return earlier.size
        } finally {
            loadingEarlier = false
        }
    }
}

/** Lets a loading circle show for a moment at least, even when the search is quick, so that it reads as loading. */
internal suspend fun waitAtLeast(started: Long) {
    val remaining = MIN_LOADING_MILLIS - (System.currentTimeMillis() - started)
    if (remaining > 0) delay(remaining)
}

private const val MIN_LOADING_MILLIS = 700L

/** What tells journeys apart in the list: when and with which vehicles they go. */
internal fun journeyKey(journey: Journey): String =
    journey.legs.joinToString("|") { leg ->
        when (leg) {
            is Leg.Ride -> "${leg.line.id}:${leg.departure}:${leg.from.id}"
            is Leg.Walk -> "w:${leg.departure}:${leg.arrival}"
        }
    }

/** [journeys] with the same journey listed only once, as searches over neighbouring times can both find it. */
internal fun distinctJourneys(journeys: List<Journey>): List<Journey> = journeys.distinctBy(::journeyKey)

/** How far back each pull for earlier journeys looks. */
private const val EARLIER_WINDOW_SECONDS = 3_600
