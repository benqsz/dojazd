package app.dojazd.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.dojazd.data.Live
import app.dojazd.data.LiveRepository
import app.dojazd.provider.CityConfig
import app.dojazd.realtime.LiveTrips
import app.dojazd.realtime.VehiclePosition
import app.dojazd.routing.Journey
import app.dojazd.routing.Leg
import app.dojazd.ui.map.JourneyVehicle

/**
 * Where the vehicles of [journey]'s rides are now, by the live feed of [city];
 * fetched only while the screen asking for them is on screen. [trips] give their delays.
 */
@Composable
internal fun rememberJourneyVehicles(
    journey: Journey,
    city: CityConfig,
    live: LiveRepository,
    trips: LiveTrips?,
): List<JourneyVehicle> {
    val feed by remember(city) { live.vehicles(city) }.collectAsStateWithLifecycle(Live.Loading)
    return remember(feed, journey, trips) { journeyVehicles(journey, feed, trips) }
}

/** The vehicles running the rides of [journey], by the latest [feed]. */
internal fun journeyVehicles(
    journey: Journey?,
    feed: Live<List<VehiclePosition>>,
    trips: LiveTrips?,
): List<JourneyVehicle> {
    val positions = (feed as? Live.Ready)?.takeIf { it.isFresh() }?.value ?: return emptyList()
    val now = System.currentTimeMillis() / 1000
    return journey?.legs.orEmpty().filterIsInstance<Leg.Ride>().mapNotNull { ride ->
        val trip = ride.trip ?: return@mapNotNull null
        val vehicle =
            positions.firstOrNull { vehicle ->
                val running = vehicle.trip ?: return@firstOrNull false
                running.tripId == trip.gtfsId &&
                    (running.startDate == null || running.startDate?.toIntOrNull() == trip.serviceDate) &&
                    // A vehicle that has not reported for a while is no guide to where it is.
                    vehicle.timestamp.let { it == null || now - it <= VEHICLE_MAX_AGE_SECONDS }
            } ?: return@mapNotNull null
        JourneyVehicle(
            id = vehicle.id,
            line = ride.line,
            headsign = ride.headsign,
            position = vehicle.position,
            label = vehicle.label,
            measuredAt = vehicle.timestamp,
            delay = trips?.delay(trip.gtfsId, trip.serviceDate, vehicle.currentStopSequence),
        )
    }
}

private const val VEHICLE_MAX_AGE_SECONDS = 5 * 60
