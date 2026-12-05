package app.dojazd.ui

import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import app.dojazd.R
import app.dojazd.data.RecentJourney
import app.dojazd.data.RecentPlace
import app.dojazd.model.Line
import app.dojazd.storage.FavouriteJourney
import app.dojazd.storage.FavouriteLine
import app.dojazd.storage.JourneyEnd

/** A star that is filled while [favourite], and that makes the thing a favourite or no longer one when tapped. */
@Composable
fun FavouriteButton(
    favourite: Boolean,
    onChange: (Boolean) -> Unit,
) {
    IconButton(onClick = { onChange(!favourite) }) {
        if (favourite) {
            Icon(
                painterResource(R.drawable.ic_star),
                contentDescription = stringResource(R.string.favourite_remove),
                tint = MaterialTheme.colorScheme.primary,
            )
        } else {
            Icon(painterResource(R.drawable.ic_star_border), contentDescription = stringResource(R.string.favourite_add))
        }
    }
}

/** The journey between the two ends of a search in the city [cityId], as it is kept among the favourites. */
fun favouriteJourney(
    cityId: String,
    from: PlanPoint,
    to: PlanPoint,
) = FavouriteJourney(cityId, from.toJourneyEnd(), to.toJourneyEnd())

/** How an end of a journey is kept: a stop by its name, the user's location as such, anything else by where it is. */
private fun PlanPoint.toJourneyEnd(): JourneyEnd =
    when {
        // Where the user was is not written down: searching again finds the position anew.
        myLocation -> JourneyEnd(name, kind = JourneyEnd.Kind.LOCATION)

        stopIds.isNotEmpty() -> JourneyEnd(name, lat, lon, JourneyEnd.Kind.STOP)

        else -> JourneyEnd(name, lat, lon, JourneyEnd.Kind.POINT)
    }

/** This favourite as a journey to search again, the way a recent one is. */
fun FavouriteJourney.toRecent() = RecentJourney(from.toRecent(), to.toRecent())

private fun JourneyEnd.toRecent() =
    RecentPlace(
        name = name,
        lat = lat,
        lon = lon,
        kind =
            when (kind) {
                JourneyEnd.Kind.STOP -> RecentPlace.Kind.STOP
                JourneyEnd.Kind.LOCATION -> RecentPlace.Kind.LOCATION
                JourneyEnd.Kind.POINT -> RecentPlace.Kind.POINT
            },
    )

/** A recent journey as it would be kept among the favourites of the city [cityId]. */
fun RecentJourney.toFavourite(cityId: String) = FavouriteJourney(cityId, from.toJourneyEnd(), to.toJourneyEnd())

private fun RecentPlace.toJourneyEnd() =
    when (kind) {
        RecentPlace.Kind.LOCATION -> JourneyEnd(name, kind = JourneyEnd.Kind.LOCATION)
        RecentPlace.Kind.STOP -> JourneyEnd(name, lat, lon, JourneyEnd.Kind.STOP)
        else -> JourneyEnd(name, lat, lon, JourneyEnd.Kind.POINT)
    }

/** This line as it is kept among the favourites of the city [cityId]. */
fun Line.toFavourite(cityId: String) = FavouriteLine(cityId, name, type)
