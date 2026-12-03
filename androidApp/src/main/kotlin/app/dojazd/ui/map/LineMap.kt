package app.dojazd.ui.map

import android.graphics.RectF
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalResources
import app.dojazd.data.OfflineMap
import app.dojazd.model.GeoPoint
import app.dojazd.model.Stop
import app.dojazd.ui.ArgbColors
import app.dojazd.ui.Colors
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

/** One stop sequence of a line to draw, along the path its vehicles take when that is known. */
class LinePath(
    val stops: List<Stop>,
    /** Null or empty when the feed does not say; the stops are then joined by straight lines. */
    val shape: List<GeoPoint>?,
)

/**
 * One direction of a line on the map: its usual route in the line's colour and,
 * fainter and thinner under it, where its [variants] leave that route, with a
 * dot at every stop. Tapping a stop shows its name and tells [onStopClick]. A
 * [focus] handed over brings its place into view, when it is not in view already.
 *
 * A change of the route redraws it on the map as it is, without loading the
 * map again; the camera frames the route anew when the paths drawn change.
 */
@Composable
fun LineMap(
    map: OfflineMap,
    main: LinePath,
    variants: List<LinePath>,
    lineColor: Int,
    modifier: Modifier = Modifier,
    /** How much of the map's bottom a sheet over it hides, in pixels (see [OfflineMapView]). */
    bottomInset: () -> Int = { 0 },
    /** How much of the map's top the status bar and controls over it hide, in pixels. */
    topInset: Int = 0,
    /**
     * Called with the id of a tapped stop and, for a stop of the usual route, its
     * place in [main]'s stops, which tells apart the two calls of a loop line at one stop.
     */
    onStopClick: (stopId: Long, mainIndex: Int?) -> Unit = { _, _ -> },
    focus: MapFocus? = null,
) {
    val labelColors = Colors(MaterialTheme.colorScheme.surface, MaterialTheme.colorScheme.onSurface).toArgb()
    val resources = LocalResources.current
    val markers = remember(resources) { MapMarkers(resources) }
    val drawing = remember(main, variants, lineColor) { LineDrawing.of(main, variants, lineColor) }
    val currentLabelColors by rememberUpdatedState(labelColors)
    val currentOnStopClick by rememberUpdatedState(onStopClick)
    val currentBottomInset by rememberUpdatedState(bottomInset)
    val clickHandled = remember { arrayOfNulls<MapLibreMap>(1) }
    // The map as it is once its style has loaded: after the first load and after each change of theme.
    var ready by remember { mutableStateOf<ReadyMap?>(null) }

    OfflineMapView(
        map = map,
        modifier = modifier,
        bottomInset = bottomInset,
        topInset = topInset,
        onStyleReady = { libreMap, loaded, view ->
            loaded.addLayers()
            ready = ReadyMap(libreMap, loaded, view)
            if (clickHandled[0] !== libreMap) {
                clickHandled[0] = libreMap
                libreMap.addOnMapClickListener { point ->
                    val style = libreMap.style ?: return@addOnMapClickListener false
                    val screen = libreMap.projection.toScreenLocation(point)
                    val reach = TAP_REACH_DP * view.resources.displayMetrics.density
                    val stop =
                        libreMap
                            .queryRenderedFeatures(
                                RectF(screen.x - reach, screen.y - reach, screen.x + reach, screen.y + reach),
                                STOP_LAYER,
                            ).firstOrNull()
                    style.showName(stop, markers, currentLabelColors)
                    stop?.getStringProperty(STOP_ID)?.toLongOrNull()?.let { id ->
                        val index = if (stop.hasProperty(MAIN_INDEX)) stop.getNumberProperty(MAIN_INDEX).toInt() else null
                        currentOnStopClick(id, index)
                    }
                    stop != null
                }
            }
        },
    )

    // The route is put into the sources of the loaded style, so another direction or the variants do not load the map again.
    LaunchedEffect(ready, drawing) {
        val shown = ready ?: return@LaunchedEffect
        if (!shown.style.isFullyLoaded) return@LaunchedEffect
        shown.style.update(drawing)
        shown.style.markEnds(main.stops, lineColor, markers, currentLabelColors)
        shown.style.showName(null, markers, currentLabelColors)
    }
    // Framed anew whenever what is drawn reaches somewhere else: another direction, or variants that leave the usual path.
    LaunchedEffect(ready, drawing.focus) {
        val shown = ready ?: return@LaunchedEffect
        // The names of the two ends stand above them, and reach as far to either side as they are wide.
        val raise = markers.dp(END_DOT_RADIUS_DP + LABEL_SPACING_DP)
        val labels = listOfNotNull(main.stops.firstOrNull(), main.stops.lastOrNull()).map { markers.label(it.name, 0, 0, raise = raise) }
        val labelHeight = labels.maxOfOrNull { it.height } ?: 0
        val labelWidth = labels.maxOfOrNull { it.width } ?: 0
        // The camera can only frame the route once the view has a size.
        shown.view.post { shown.map.show(drawing.focus, shown.view, labelHeight, labelWidth) }
    }
    // Each focus handed over is looked at once: the camera moves to it only when it is near an edge or under the sheet.
    LaunchedEffect(ready, focus) {
        val shown = ready ?: return@LaunchedEffect
        val place = focus ?: return@LaunchedEffect
        val target = LatLng(place.point.lat, place.point.lon)
        val at = shown.map.projection.toScreenLocation(target)
        val margin = FOCUS_MARGIN_DP * shown.view.resources.displayMetrics.density
        val bottom = shown.view.height - currentBottomInset() - margin
        val inView = at.x in margin..(shown.view.width - margin) && at.y in margin..bottom
        if (!inView) shown.map.animateCamera(CameraUpdateFactory.newLatLng(target), FOCUS_MILLIS)
    }
}

/** The map with its style loaded, which a route can be drawn on. */
private class ReadyMap(
    val map: MapLibreMap,
    val style: Style,
    val view: MapView,
)

/** What is drawn for a line, worked out before the map is ready. */
private class LineDrawing(
    val lines: FeatureCollection,
    val stops: FeatureCollection,
    /** What the camera frames: everything drawn. */
    val focus: List<LatLng>,
) {
    companion object {
        fun of(
            main: LinePath,
            variants: List<LinePath>,
            lineColor: Int,
        ): LineDrawing {
            val color = hex(lineColor)

            fun path(of: LinePath) = of.shape?.takeIf { it.size >= 2 } ?: of.stops.map { it.location }

            fun line(
                of: LinePath,
                branch: Boolean,
            ) = Feature.fromGeometry(LineString.fromLngLats(path(of).map { Point.fromLngLat(it.lon, it.lat) })).apply {
                addStringProperty(COLOR, color)
                addBooleanProperty(BRANCH, branch)
            }

            fun dot(
                stop: Stop,
                mainIndex: Int?,
            ) = Feature.fromGeometry(Point.fromLngLat(stop.location.lon, stop.location.lat)).apply {
                addStringProperty(COLOR, color)
                addBooleanProperty(BRANCH, mainIndex == null)
                addStringProperty(NAME, stop.name)
                // As text: a number in GeoJSON is a double, which need not hold every id exactly.
                addStringProperty(STOP_ID, stop.id.toString())
                mainIndex?.let { addNumberProperty(MAIN_INDEX, it) }
            }

            // The variants go first, so the usual route covers them wherever they run along it.
            val branches = variants.filter { path(it).size >= 2 }
            val lines = branches.map { line(it, branch = true) } + line(main, branch = false)
            val mainIds = main.stops.mapTo(HashSet()) { it.id }
            val branchStops = variants.flatMap { it.stops }.filter { it.id !in mainIds }.distinctBy { it.id }
            val stops = branchStops.map { dot(it, mainIndex = null) } + main.stops.mapIndexed { index, stop -> dot(stop, index) }
            return LineDrawing(
                lines = FeatureCollection.fromFeatures(lines),
                stops = FeatureCollection.fromFeatures(stops),
                focus = (branches + main).flatMap { path(it) }.map { LatLng(it.lat, it.lon) },
            )
        }
    }
}

/** Adds the sources and layers a line is drawn with, empty until [update] fills them. */
private fun Style.addLayers() {
    addSource(GeoJsonSource(LINES))
    addSource(GeoJsonSource(STOPS))
    addSource(GeoJsonSource(ENDS))
    addSource(GeoJsonSource(NAME_SOURCE))
    val color = Expression.toColor(Expression.get(COLOR))
    val isBranch = Expression.eq(Expression.get(BRANCH), true)
    val isMain = Expression.eq(Expression.get(BRANCH), false)
    val stopOpacity = Expression.switchCase(isBranch, Expression.literal(BRANCH_OPACITY), Expression.literal(1f))

    // Where the variants leave the usual route, they are drawn like it, but thinner and fainter: there to see, not to compete.
    addLayer(
        LineLayer("line-branch-edge", LINES)
            .withProperties(
                PropertyFactory.lineColor("#FFFFFF"),
                PropertyFactory.lineWidth(5.5f),
                PropertyFactory.lineOpacity(BRANCH_EDGE_OPACITY),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            ).apply { setFilter(isBranch) },
    )
    addLayer(
        LineLayer("line-branch", LINES)
            .withProperties(
                PropertyFactory.lineColor(color),
                PropertyFactory.lineWidth(3f),
                PropertyFactory.lineOpacity(BRANCH_OPACITY),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            ).apply { setFilter(isBranch) },
    )
    // A white edge keeps the route readable whatever is under it.
    addLayer(
        LineLayer("line-main-edge", LINES)
            .withProperties(
                PropertyFactory.lineColor("#FFFFFF"),
                PropertyFactory.lineWidth(8f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            ).apply { setFilter(isMain) },
    )
    addLayer(
        LineLayer("line-main", LINES)
            .withProperties(
                PropertyFactory.lineColor(color),
                PropertyFactory.lineWidth(5f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            ).apply { setFilter(isMain) },
    )
    addLayer(
        CircleLayer(STOP_LAYER, STOPS).withProperties(
            PropertyFactory.circleColor("#FFFFFF"),
            PropertyFactory.circleRadius(
                Expression.interpolate(
                    Expression.linear(),
                    Expression.zoom(),
                    Expression.stop(FAR_ZOOM, 3f),
                    Expression.stop(NEAR_ZOOM, 6f),
                ),
            ),
            PropertyFactory.circleStrokeColor(color),
            PropertyFactory.circleOpacity(stopOpacity),
            PropertyFactory.circleStrokeOpacity(stopOpacity),
            PropertyFactory.circleStrokeWidth(
                Expression.interpolate(
                    Expression.linear(),
                    Expression.zoom(),
                    Expression.stop(FAR_ZOOM, 1.5f),
                    Expression.stop(NEAR_ZOOM, 3f),
                ),
            ),
        ),
    )
    addLayer(
        SymbolLayer(STOP_NAME_LAYER, NAME_SOURCE).withProperties(
            PropertyFactory.iconImage(NAME_IMAGE),
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(true),
            PropertyFactory.iconAnchor(Property.ICON_ANCHOR_BOTTOM),
        ),
    )
    // Under the name of a tapped stop, over everything else.
    addLayerBelow(
        SymbolLayer("line-ends", ENDS).withProperties(
            PropertyFactory.iconImage(Expression.get(IMAGE)),
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(true),
            PropertyFactory.iconAnchor(Expression.get(ANCHOR)),
        ),
        STOP_NAME_LAYER,
    )
}

/** Draws [drawing] in the layers [addLayers] added, in place of what they showed. */
private fun Style.update(drawing: LineDrawing) {
    getSourceAs<GeoJsonSource>(LINES)?.setGeoJson(drawing.lines)
    getSourceAs<GeoJsonSource>(STOPS)?.setGeoJson(drawing.stops)
}

/**
 * The two ends of the route marked as the ends of a journey are, but with the
 * names of their stops written above them, always in view.
 */
private fun Style.markEnds(
    stops: List<Stop>,
    lineColor: Int,
    markers: MapMarkers,
    colors: ArgbColors,
) {
    val source = getSourceAs<GeoJsonSource>(ENDS) ?: return
    val first =
        stops.firstOrNull() ?: run {
            source.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
            return
        }
    val last = stops.last()
    addImage(END_DOT, markers.start(lineColor))
    val raise = markers.dp(END_DOT_RADIUS_DP + LABEL_SPACING_DP)
    addImage(FIRST_LABEL, markers.label(first.name, colors.background, colors.content, raise = raise))
    addImage(LAST_LABEL, markers.label(last.name, colors.background, colors.content, raise = raise))

    fun mark(
        stop: Stop,
        image: String,
        anchor: String,
    ) = Feature.fromGeometry(Point.fromLngLat(stop.location.lon, stop.location.lat)).apply {
        addStringProperty(IMAGE, image)
        addStringProperty(ANCHOR, anchor)
    }
    val features =
        listOf(
            mark(first, END_DOT, Property.ICON_ANCHOR_CENTER),
            mark(last, END_DOT, Property.ICON_ANCHOR_CENTER),
            mark(first, FIRST_LABEL, Property.ICON_ANCHOR_BOTTOM),
            mark(last, LAST_LABEL, Property.ICON_ANCHOR_BOTTOM),
        )
    source.setGeoJson(FeatureCollection.fromFeatures(features))
}

/** Writes the name of the tapped [stop] above it, or clears the name shown when [stop] is null. */
private fun Style.showName(
    stop: Feature?,
    markers: MapMarkers,
    colors: ArgbColors,
) {
    val source = getSourceAs<GeoJsonSource>(NAME_SOURCE) ?: return
    val name = stop?.getStringProperty(NAME)
    val point = stop?.geometry() as? Point
    if (name == null || point == null) {
        source.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
        return
    }
    addImage(NAME_IMAGE, markers.label(name, colors.background, colors.content, raise = markers.dp(NAME_RAISE_DP)))
    source.setGeoJson(Feature.fromGeometry(point))
}

private const val LINES = "line-lines"
private const val ENDS = "line-ends-source"
private const val END_DOT = "line-end-dot"
private const val FIRST_LABEL = "line-first-label"
private const val LAST_LABEL = "line-last-label"
private const val STOP_NAME_LAYER = "line-stop-name"
private const val IMAGE = "image"
private const val ANCHOR = "anchor"

/** The radius of the dots at the ends (see [MapMarkers.start]), and the room between them and their names. */
private const val END_DOT_RADIUS_DP = 10f
private const val LABEL_SPACING_DP = 4f
private const val STOPS = "line-stops-source"
private const val NAME_SOURCE = "line-stop-name-source"
private const val NAME_IMAGE = "line-stop-name"
private const val STOP_LAYER = "line-stops"
private const val COLOR = "color"
private const val BRANCH = "branch"
private const val NAME = "name"
private const val STOP_ID = "stop-id"
private const val MAIN_INDEX = "main-index"
private const val FAR_ZOOM = 11f
private const val NEAR_ZOOM = 15f

/** How strongly the variants and their stops are drawn next to the usual route, and the white edge under their lines. */
private const val BRANCH_OPACITY = 0.7f
private const val BRANCH_EDGE_OPACITY = 0.45f
private const val NAME_RAISE_DP = 10f
private const val TAP_REACH_DP = 14f

/** How far from the edges of what is in view a stop brought into view has to be, with room above it for its name. */
private const val FOCUS_MARGIN_DP = 72f
private const val FOCUS_MILLIS = 600
