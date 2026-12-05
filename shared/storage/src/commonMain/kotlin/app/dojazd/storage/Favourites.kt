package app.dojazd.storage

import app.dojazd.model.GeoPoint
import app.dojazd.model.VehicleType
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** A location saved by the user, such as home or work. Never leaves the device. */
@Serializable
data class Place(
    val id: String,
    /** What the user calls the place: "Home", "Gym". */
    val name: String,
    /** Which of the app's place icons the user chose, such as "home" or "work"; empty for the plain one. */
    val icon: String = "",
    /** What was picked when the place was saved: an address or the name of a stop. Shown as it is, never edited. */
    val address: String = "",
    val location: GeoPoint,
)

/** One end of a favourite journey. */
@Serializable
data class JourneyEnd(
    val name: String,
    /** Where it is; both zero for [Kind.LOCATION], which is found anew each time. */
    val lat: Double = 0.0,
    val lon: Double = 0.0,
    val kind: Kind = Kind.POINT,
) {
    /**
     * How the end is found again: a stop by its name, as its ids change with the
     * timetable, the user's location by asking the phone, anything else by where it is.
     */
    @Serializable
    enum class Kind { STOP, LOCATION, POINT }

    /** False for a point without a position, which is nowhere to go from or to. */
    val isFindable: Boolean get() = kind != Kind.POINT || lat != 0.0 || lon != 0.0

    /** True when [other] stands for the same end of a journey. */
    fun sameAs(other: JourneyEnd): Boolean = kind == other.kind && (kind == Kind.LOCATION || name == other.name)
}

/** A journey between two places in the city [cityId] that the user wants at hand. */
@Serializable
data class FavouriteJourney(
    val cityId: String,
    val from: JourneyEnd,
    val to: JourneyEnd,
) {
    fun sameAs(other: FavouriteJourney): Boolean = cityId == other.cityId && from.sameAs(other.from) && to.sameAs(other.to)
}

/**
 * A line of the city [cityId] that the user wants at hand. Known by its name and
 * kind of vehicle, as its id changes with the timetable.
 */
@Serializable
data class FavouriteLine(
    val cityId: String,
    val name: String,
    val type: VehicleType = VehicleType.OTHER,
)

/** The on-disk format of `dojazd-data.json`; also the export/import format. */
@Serializable
data class FavouritesDocument(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val places: List<Place> = emptyList(),
    val journeys: List<FavouriteJourney> = emptyList(),
    val lines: List<FavouriteLine> = emptyList(),
) {
    /** True when nothing is saved. */
    val isEmpty: Boolean get() = places.isEmpty() && journeys.isEmpty() && lines.isEmpty()

    companion object {
        const val CURRENT_SCHEMA_VERSION = 3
    }
}

/** Adds [journey] at the end, unless it is a favourite already. */
fun FavouritesDocument.with(journey: FavouriteJourney): FavouritesDocument =
    if (journeys.any { it.sameAs(journey) }) this else copy(journeys = journeys + journey)

fun FavouritesDocument.without(journey: FavouriteJourney): FavouritesDocument = copy(journeys = journeys.filterNot { it.sameAs(journey) })

/** Adds [line] at the end, unless it is a favourite already. */
fun FavouritesDocument.with(line: FavouriteLine): FavouritesDocument = if (line in lines) this else copy(lines = lines + line)

fun FavouritesDocument.without(line: FavouriteLine): FavouritesDocument = copy(lines = lines - line)

/** Adds [place], or replaces the saved place with the same id, which then keeps its position in the list. */
fun FavouritesDocument.with(place: Place): FavouritesDocument {
    val position = places.indexOfFirst { it.id == place.id }
    return copy(places = if (position < 0) places + place else places.take(position) + place + places.drop(position + 1))
}

fun FavouritesDocument.without(id: String): FavouritesDocument = copy(places = places.filter { it.id != id })

/**
 * Brings in what an imported file holds. Nothing saved is lost; a place with the
 * same id takes the imported values, and a journey or a line saved already is not added twice.
 */
fun FavouritesDocument.merge(imported: FavouritesDocument): FavouritesDocument {
    val withPlaces = imported.places.fold(this) { document, place -> document.with(place) }
    val withJourneys = imported.journeys.fold(withPlaces) { document, journey -> document.with(journey) }
    return imported.lines.fold(withJourneys) { document, line -> document.with(line) }
}

object FavouritesCodec {
    private val json =
        Json {
            prettyPrint = true
            encodeDefaults = true
            ignoreUnknownKeys = true
            // A kind of journey end or of vehicle that a later version adds reads as the plain one, not as a broken file.
            coerceInputValues = true
        }

    fun encode(document: FavouritesDocument): String = json.encodeToString(FavouritesDocument.serializer(), document)

    fun decode(text: String): FavouritesDocument {
        val document = json.decodeFromString(FavouritesDocument.serializer(), text)
        // An end of a kind this version does not know reads as a point, and one written without a position
        // would be a point nowhere: such a journey cannot be searched for, and is left out.
        return document.copy(journeys = document.journeys.filter { it.from.isFindable && it.to.isFindable })
    }
}
