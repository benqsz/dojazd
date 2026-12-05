package app.dojazd.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.dojazd.data.CityDataRepository
import app.dojazd.data.Live
import app.dojazd.data.LiveRepository
import app.dojazd.data.TimetableRepository
import app.dojazd.gtfs.serviceDayStart
import app.dojazd.model.GeoPoint
import app.dojazd.provider.CityConfig
import app.dojazd.realtime.Prediction
import app.dojazd.reminder.Reminders
import app.dojazd.routing.Leg
import app.dojazd.routing.WalkNetwork
import app.dojazd.ui.LoadingBox
import app.dojazd.ui.RouteEnds
import app.dojazd.ui.Screen
import app.dojazd.ui.WrappingTopBar
import app.dojazd.ui.map.JourneyMap
import app.dojazd.ui.map.MapFocus
import app.dojazd.ui.map.mapGround
import app.dojazd.ui.rememberJourneyVehicles
import app.dojazd.ui.sheet.MapBackButton
import app.dojazd.ui.sheet.MapWithSheet
import app.dojazd.ui.sheet.SheetStop
import app.dojazd.ui.sheet.mapCornerPadding
import app.dojazd.ui.sheet.mapTopInset
import app.dojazd.ui.sheet.rememberMapLookup
import app.dojazd.ui.sheet.rememberMapSheetState
import app.dojazd.ui.theme.Spacing
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate

/** What the map of a journey draws its walks and rides along, looked up before it is drawn so that it is drawn once. */
private class RouteGuides(
    /** Null when the city's streets are not known: walks are then drawn straight. */
    val walks: WalkNetwork?,
    /** The paths of the rides by their shape ids. */
    val shapes: Map<Long, List<GeoPoint>>,
)

/**
 * One journey the planner found. Where the city has a map, the journey is drawn
 * on it over the whole screen, with the vehicles of its rides where they are
 * now, and over the map a sheet says what the journey is at a glance and then
 * step by step; tapping a stop in the steps shows it on the map. Without a map,
 * the screen is the journey at a glance and its steps.
 */
@Composable
fun JourneyScreen(
    screen: Screen.Journey,
    city: CityConfig,
    timetables: TimetableRepository,
    cityData: CityDataRepository,
    live: LiveRepository,
    reminders: Reminders,
    onBack: () -> Unit,
) {
    val journey = screen.journey
    val date = remember(screen.epochDay) { LocalDate.fromEpochDays(screen.epochDay.toInt()) }
    val trips by remember(city) { live.trips(city) }.collectAsStateWithLifecycle(Live.Loading)
    val liveTrips = (trips as? Live.Ready)?.takeIf { it.isFresh() }?.value
    // Live delays of the vehicles to get on.
    val midnight = remember(date) { serviceDayStart(date, city.timezone) }

    fun predict(ride: Leg.Ride): Prediction? = ride.trip?.let { liveTrips?.prediction(it, midnight + ride.departure) }

    // Seconds since midnight of the journey's date, for "in 5 min"; refreshed while the screen is open.
    val nowSeconds by rememberSecondsSince(date, city.timezone)
    val departed = hasDeparted(journey, nowSeconds, ::predict)
    // A journey that begins or ends on board starts at the very stop, not in the middle of all its stands.
    val origin = (journey.legs.first() as? Leg.Ride)?.from?.location ?: GeoPoint(screen.from.lat, screen.from.lon)
    val destination = (journey.legs.last() as? Leg.Ride)?.to?.location ?: GeoPoint(screen.to.lat, screen.to.lon)
    val rows = timelineRows(journey, MapFocus(destination, screen.to.name), ::predict)
    val listState = rememberLazyListState()
    val mapLookup by rememberMapLookup(city, cityData)
    // The reminder to set off: in the corner across from the way back, over the map or in the top bar.
    val reminder: @Composable (Boolean, Modifier) -> Unit = { overMap, modifier ->
        JourneyReminder(screen.id, journey, screen.to.name, midnight, nowSeconds, reminders, overMap, modifier)
    }

    // Until it is known whether the city's map opens, there is nothing to lay out.
    if (city.map != null && mapLookup == null) {
        LoadingBox()
        return
    }
    val map = mapLookup?.map
    // Without a map, the screen is the journey alone.
    if (map == null) {
        val background = MaterialTheme.colorScheme.background
        Scaffold(
            topBar = {
                WrappingTopBar(onBack, actions = { reminder(false, Modifier) }) { RouteEnds(screen.from.name, screen.to.name) }
            },
            containerColor = background,
        ) { padding ->
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                state = listState,
                contentPadding = PaddingValues(bottom = Spacing.large),
            ) {
                item(key = SUMMARY) { JourneySummary(journey, departed, nowSeconds, ::predict, Modifier.padding(Spacing.large)) }
                timeline(rows, background, onPlaceClick = null)
            }
        }
        return
    }

    val guides by produceState<RouteGuides?>(initialValue = null, journey, city.id) {
        val ids =
            journey.legs
                .filterIsInstance<Leg.Ride>()
                .mapNotNull { it.shapeId }
                .distinct()
        val shapes = timetables.query { timetable -> ids.associateWith(timetable::shape) }.orEmpty()
        value = RouteGuides(cityData.walks(city), shapes)
    }
    val vehicles = rememberJourneyVehicles(journey, city, live, liveTrips)
    val sheet = rememberMapSheetState()
    val scope = rememberCoroutineScope()
    // The stop or place last tapped in the steps, which the map brings into view.
    var focus by remember { mutableStateOf<MapFocus?>(null) }
    val sheetColor = MaterialTheme.colorScheme.surfaceContainerLow

    MapWithSheet(
        state = sheet,
        modifier = Modifier.fillMaxSize(),
        map = { bottomInset ->
            Box(Modifier.fillMaxSize()) {
                val shown = guides
                if (shown == null) {
                    Box(Modifier.fillMaxSize().background(mapGround()))
                } else {
                    JourneyMap(
                        map = map,
                        journey = journey,
                        origin = origin,
                        destination = destination,
                        originName = screen.from.name,
                        destinationName = screen.to.name,
                        walks = shown.walks,
                        shapes = shown.shapes,
                        vehicles = vehicles,
                        timezone = city.timezone,
                        modifier = Modifier.fillMaxSize(),
                        bottomInset = bottomInset,
                        topInset = mapTopInset(),
                        focus = focus,
                    )
                }
                // The screen's only way back besides the system's.
                MapBackButton(onBack)
                reminder(true, Modifier.align(Alignment.TopEnd).mapCornerPadding())
            }
        },
        // With the sheet down, when to leave and by which lines stay in view under the map.
        header = {
            JourneySummary(
                journey = journey,
                departed = departed,
                nowSeconds = nowSeconds,
                predict = ::predict,
                modifier = Modifier.padding(start = Spacing.large, end = Spacing.large, bottom = Spacing.large),
            )
        },
    ) {
        LazyColumn(
            modifier = Modifier.weight(1f, fill = false),
            state = listState,
            contentPadding = PaddingValues(bottom = Spacing.large),
        ) {
            // A tapped stop is shown on the map once the sheet is halfway down, with its row brought up the list as far as it goes.
            timeline(rows, sheetColor) { place ->
                val index = rows.indexOfFirst { it.place === place }
                scope.launch {
                    try {
                        if (index >= 0) sheet.scrollIntoView(listState, index, SheetStop.Half)
                        sheet.animateTo(SheetStop.Half)
                    } finally {
                        // Even when the sheet is stopped on its way; a new focus each time, so that the same stop is brought back into view.
                        focus = MapFocus(place.point, place.name)
                    }
                }
            }
        }
    }
}

private const val SUMMARY = "summary"
