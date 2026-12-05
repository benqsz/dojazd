package app.dojazd.ui.sheet

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import app.dojazd.R
import app.dojazd.data.CityDataRepository
import app.dojazd.data.OfflineMap
import app.dojazd.provider.CityConfig
import app.dojazd.ui.theme.Spacing

/** The city's map once it has been looked for: null when the city has none or it could not be opened. */
internal class MapLookup(
    val map: OfflineMap?,
)

/** The city's map, looked for once per city; null until it has been. */
@Composable
internal fun rememberMapLookup(
    city: CityConfig,
    cityData: CityDataRepository,
): State<MapLookup?> = produceState<MapLookup?>(initialValue = null, city.id) { value = MapLookup(cityData.map(city)) }

/** How many pixels at the top of a map that takes the whole screen the status bar and the [MapBackButton] cover. */
@Composable
internal fun mapTopInset(): Int {
    val density = LocalDensity.current
    return WindowInsets.safeDrawing.getTop(density) + with(density) { MapSheetDefaults.topGap.roundToPx() }
}

/**
 * The way back of a screen whose map takes the whole of it, over the map where
 * the top bar would be. A [MapWithSheet] leaves room for it above the sheet.
 */
@Composable
internal fun MapBackButton(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    FilledTonalIconButton(
        onClick = onBack,
        modifier = modifier.mapCornerPadding(),
    ) {
        Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = stringResource(R.string.back))
    }
}

/**
 * The room a button in a top corner of a map keeps from the edges of the screen and what the system draws
 * there: the same for the way back and for whatever stands across from it.
 */
@Composable
internal fun Modifier.mapCornerPadding(): Modifier =
    windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)).padding(Spacing.small)
