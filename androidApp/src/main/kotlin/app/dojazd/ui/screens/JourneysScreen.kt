package app.dojazd.ui.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.dojazd.R
import app.dojazd.data.CityDataRepository
import app.dojazd.data.FavouritesRepository
import app.dojazd.data.Live
import app.dojazd.data.LiveRepository
import app.dojazd.data.PlannerRepository
import app.dojazd.data.TimetableRepository
import app.dojazd.gtfs.GtfsTime
import app.dojazd.gtfs.LocalMoment
import app.dojazd.gtfs.serviceDayStart
import app.dojazd.model.GeoPoint
import app.dojazd.provider.CityConfig
import app.dojazd.realtime.Prediction
import app.dojazd.routing.Endpoint
import app.dojazd.routing.Journey
import app.dojazd.routing.Leg
import app.dojazd.ui.FavouriteButton
import app.dojazd.ui.JourneySearch
import app.dojazd.ui.JourneySearches
import app.dojazd.ui.LoadingBox
import app.dojazd.ui.MessageBox
import app.dojazd.ui.PlanPoint
import app.dojazd.ui.RouteEnds
import app.dojazd.ui.Screen
import app.dojazd.ui.SearchKey
import app.dojazd.ui.SectionHeader
import app.dojazd.ui.WrappingTopBar
import app.dojazd.ui.expiredTimetableNote
import app.dojazd.ui.favouriteJourney
import app.dojazd.ui.journeyKey
import app.dojazd.ui.theme.IconSize
import app.dojazd.ui.theme.Spacing
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.daysUntil
import kotlin.math.roundToInt

private const val CLOCK_REFRESH_MILLIS = 20_000L

/** Journeys between two points, leaving at or after a given time. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun JourneysScreen(
    request: Screen.Journeys,
    city: CityConfig,
    timetables: TimetableRepository,
    planner: PlannerRepository,
    cityData: CityDataRepository,
    live: LiveRepository,
    favourites: FavouritesRepository,
    searches: JourneySearches,
    onOpen: (Screen) -> Unit,
    onBack: () -> Unit,
) {
    val favourite = remember { favouriteJourney(city.id, request.from, request.to) }
    val favouriteJourneys by favourites.journeys.collectAsState()
    val isFavourite = remember(favouriteJourneys) { favouriteJourneys.any { it.sameAs(favourite) } }
    // "Now" is fixed when the screen first opens, so the list does not shift under the user.
    val start =
        rememberSaveable {
            if (request.epochDay != null && request.seconds != null) {
                longArrayOf(request.epochDay, request.seconds.toLong())
            } else {
                val now = LocalMoment.now(city.timezone)
                longArrayOf(now.date.toEpochDays(), now.secondsOfDay.toLong())
            }
        }
    val date = remember { LocalDate.fromEpochDays(start[0].toInt()) }
    val startSeconds = start[1].toInt()
    val from = remember { request.from.toEndpoint() }
    val to = remember { request.to.toEndpoint() }

    // Kept outside the screen, so that coming back from a journey finds the list as it was left.
    val search =
        remember {
            val key = SearchKey(city.id, timetables.status.value.stamp, request, start[0], startSeconds)
            searches.getOrPut(key) { JourneySearch(planner, cityData, city, date, from, to, startSeconds, request.arriveBy) }
        }
    val loadingEarlier = search.loadingEarlier
    // How far the list has been pulled down past its top, in pixels, while the finger is on it...
    var pulled by remember { mutableFloatStateOf(0f) }
    var pulling by remember { mutableStateOf(false) }

    // ...and where it rests once let go: above the loading circle while earlier journeys load, then back at the top.
    val resting = remember { Animatable(0f) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    val trips by remember(city) { live.trips(city) }.collectAsStateWithLifecycle(Live.Loading)
    val liveTrips = (trips as? Live.Ready)?.takeIf { it.isFresh() }?.value

    // A search found again on coming back has its journeys already; one left before it finished, or that failed, starts anew.
    LaunchedEffect(search) { if (search.needsStart) search.start() }

    val expired = expiredTimetableNote(timetables, city)

    // Live delays of the vehicles to get on, for journeys leaving today.
    val midnight = remember(date) { serviceDayStart(date, city.timezone) }

    fun predict(ride: Leg.Ride): Prediction? = ride.trip?.let { liveTrips?.prediction(it, midnight + ride.departure) }

    // Seconds since midnight of the searched date, for "in 5 min"; refreshed while the screen is open.
    val nowSeconds by rememberSecondsSince(date, city.timezone)

    val departure =
        stringResource(
            if (request.arriveBy) R.string.journeys_arrival else R.string.journeys_departure,
            dayLabel(date, LocalMoment.now(city.timezone).date.daysUntil(date)),
            GtfsTime.format(startSeconds),
        )
    Scaffold(
        topBar = {
            JourneysHeader(
                from = request.from.name,
                to = request.to.name,
                favourite = isFavourite,
                onFavouriteChange = { favourites.setFavourite(favourite, it) },
                onBack = onBack,
            )
        },
    ) { padding ->
        val current = search.results
        if (current == null) {
            // What was searched for is said while it is being looked up, not only once it is found.
            Column(Modifier.fillMaxSize().padding(padding)) {
                SectionHeader(departure, Modifier.padding(horizontal = Spacing.large, vertical = Spacing.small))
                LoadingBox()
            }
            return@Scaffold
        }

        fun loadLater() {
            scope.launch { search.loadLater() }
        }

        // Of the rides that arrive in time the last is the one asked for, so the list opens at it, not at the walk
        // listed after it; once, with the first results, as the user may then scroll away, load earlier journeys,
        // and come back to the list from a journey.
        var openedAtLast by rememberSaveable { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            if (request.arriveBy && !openedAtLast) {
                openedAtLast = true
                if (current.rides.isNotEmpty()) listState.scrollToItem(current.rides.lastIndex)
            }
        }

        fun loadEarlier() {
            scope.launch {
                val added = search.loadEarlier() ?: return@launch
                // Then the list settles back and glides to the journey just before those on screen.
                launch { resting.animateTo(0f) }
                if (added > 0) listState.animateScrollToItem(added - 1)
            }
        }

        // Reaching the end of the list, where the loading circle shows, loads later journeys. Looked at again when a
        // load ends: one left under way by the list as it was before a journey was opened ends without adding anything.
        val loadingLater = search.loadingLater
        LaunchedEffect(listState, current.searchedUntil, loadingLater) {
            if (loadingLater) return@LaunchedEffect
            snapshotFlow { listState.layoutInfo.visibleItemsInfo.any { it.key == LOADING_LATER } }
                .distinctUntilChanged()
                .filter { it }
                .collect { loadLater() }
        }

        // Pulling down at the top of the list and letting go loads earlier journeys. While pulling, a circle
        // fills up; letting go once it is full starts the loading, letting go before that does nothing.
        val onRelease by rememberUpdatedState(::loadEarlier)
        val threshold = with(LocalDensity.current) { PULL_THRESHOLD.toPx() }
        val pastTop =
            remember(threshold) {
                object : NestedScrollConnection {
                    override fun onPreScroll(
                        available: Offset,
                        source: NestedScrollSource,
                    ): Offset {
                        // Pushing back up first takes back the pull, before the list scrolls.
                        if (source != NestedScrollSource.UserInput || available.y >= 0f || !pulling || pulled <= 0f) return Offset.Zero
                        val taken = maxOf(available.y, -pulled)
                        pulled += taken
                        return Offset(0f, taken)
                    }

                    override fun onPostScroll(
                        consumed: Offset,
                        available: Offset,
                        source: NestedScrollSource,
                    ): Offset {
                        if (source != NestedScrollSource.UserInput || available.y <= 0f || loadingEarlier) return Offset.Zero
                        pulling = true
                        // Half the finger's way, so that the pull feels held back.
                        pulled = (pulled + available.y / 2).coerceAtMost(threshold * 1.5f)
                        return Offset(0f, available.y)
                    }

                    override suspend fun onPreFling(available: Velocity): Velocity {
                        if (!pulling) return Velocity.Zero
                        val wasPulled = pulled
                        // The list carries on from where the finger left it, without a jump.
                        resting.snapTo(wasPulled)
                        pulling = false
                        pulled = 0f
                        if (wasPulled >= threshold) {
                            onRelease()
                            scope.launch { resting.animateTo(threshold) }
                        } else {
                            scope.launch { resting.animateTo(0f) }
                        }
                        return available
                    }
                }
            }

        // Where the top of the list is: following the finger while pulling, resting while loading.
        val listTop = { if (pulling) pulled else resting.value }
        val indicatorSpace = with(LocalDensity.current) { (INDICATOR_SIZE + Spacing.small).toPx() }

        Column(Modifier.fillMaxSize().padding(padding)) {
            SectionHeader(departure, Modifier.padding(horizontal = Spacing.large, vertical = Spacing.small))
            Box(
                Modifier
                    .fillMaxSize()
                    // The circle comes out from behind the top edge rather than over the header above.
                    .clipToBounds(),
            ) {
                // In the gap the pulled list leaves, just above the first journey and never on it:
                // filling up while pulling, turning while loading.
                val indicator =
                    Modifier
                        .align(Alignment.TopCenter)
                        .offset { IntOffset(0, (listTop() - indicatorSpace).roundToInt()) }
                        .size(INDICATOR_SIZE)
                when {
                    loadingEarlier -> CircularProgressIndicator(indicator)
                    pulling && pulled > 0f -> CircularProgressIndicator(progress = { (pulled / threshold).coerceIn(0f, 1f) }, indicator)
                }
                LazyColumn(
                    state = listState,
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .nestedScroll(pastTop)
                            .offset { IntOffset(0, listTop().roundToInt()) },
                    contentPadding = PaddingValues(horizontal = Spacing.large, vertical = Spacing.small),
                    verticalArrangement = Arrangement.spacedBy(Spacing.medium),
                ) {
                    if (current.journeys.isEmpty()) {
                        item { MessageBox(expired ?: stringResource(R.string.journeys_none), Modifier.fillParentMaxHeight(0.5f)) }
                    }
                    items(current.journeys, key = ::journeyKey) { journey ->
                        JourneyCard(
                            journey = journey,
                            // Gone when the first vehicle has left, by live data where there is any.
                            departed = hasDeparted(journey, nowSeconds, ::predict),
                            nowSeconds = nowSeconds,
                            predict = ::predict,
                            onClick = {
                                // Told apart in short by where it goes between, on which day, and how.
                                val id = Integer.toHexString(listOf(request.from, request.to, start[0], journeyKey(journey)).hashCode())
                                onOpen(Screen.Journey(journey, request.from, request.to, start[0], id))
                            },
                        )
                    }
                    // When walking is the only answer, later vehicles would all be slower than it: there is nothing to load.
                    if (current.searchedUntil != null && (current.rides.isNotEmpty() || current.walk == null)) {
                        item(key = LOADING_LATER) { LoadingRow() }
                    }
                }
            }
        }
    }
}

/**
 * The bar over the journeys: where from and where to, each on a line of its own
 * and never cut short, however long the names, and the star that keeps the
 * journey between them as a favourite.
 */
@Composable
private fun JourneysHeader(
    from: String,
    to: String,
    favourite: Boolean,
    onFavouriteChange: (Boolean) -> Unit,
    onBack: () -> Unit,
) {
    WrappingTopBar(onBack, actions = { FavouriteButton(favourite, onFavouriteChange) }) { RouteEnds(from, to) }
}

/** How far the list has to be pulled down before letting go loads earlier journeys. */
private val PULL_THRESHOLD = 72.dp

private val INDICATOR_SIZE = 36.dp

@Composable
private fun LoadingRow() {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(Modifier.padding(Spacing.small))
    }
}

private const val LOADING_LATER = "loading-later"

private fun PlanPoint.toEndpoint() = Endpoint(GeoPoint(lat, lon), stopIds)

/** Seconds from midnight of [date] to now in [timezone], as [secondsSince], refreshed while on screen. */
@Composable
internal fun rememberSecondsSince(
    date: LocalDate,
    timezone: String,
): State<Int> =
    produceState(initialValue = secondsSince(date, timezone), date, timezone) {
        while (true) {
            delay(CLOCK_REFRESH_MILLIS)
            value = secondsSince(date, timezone)
        }
    }

/** Seconds from midnight of [date] to now; negative before that day, above a day's worth after it. */
private fun secondsSince(
    date: LocalDate,
    timezone: String,
): Int {
    val now = LocalMoment.now(timezone)
    return date.daysUntil(now.date) * DAY_SECONDS + now.secondsOfDay
}
