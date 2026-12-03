package app.dojazd.widget

import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.res.Resources
import androidx.annotation.Keep
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.action.Action
import androidx.glance.action.ActionParameters
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.color.ColorProvider
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.state.GlanceStateDefinition
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextDecoration
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import app.dojazd.R
import app.dojazd.gtfs.GtfsTime
import app.dojazd.inAppLanguage
import app.dojazd.realtime.LiveDeparture
import app.dojazd.realtime.Prediction
import app.dojazd.ui.LIVE_ON_DARK
import app.dojazd.ui.LIVE_ON_LIGHT
import app.dojazd.ui.delayText
import app.dojazd.ui.ownColors
import app.dojazd.ui.timetableExpired

/** The widget for the home screen that lists the next departures from one stop (see [DepartureWidgets]). */
class DeparturesWidget : GlanceAppWidget() {
    /** What a widget shows is kept by [DepartureWidgets], so there is nothing for Glance to keep for it, or to read each time it is drawn. */
    override val stateDefinition: GlanceStateDefinition<*>? = null

    override suspend fun provideGlance(
        context: Context,
        id: GlanceId,
    ) {
        val widgets = context.widgets
        val appWidgetId = GlanceAppWidgetManager(context).getAppWidgetId(id)
        // An app started anew knows nothing of its widgets. They are worked out from the timetable, which takes
        // no network; live times follow with the next refresh. Once for all of them, whichever is drawn first.
        widgets.compute(fetchLive = false) { appWidgetId !in widgets.boards.value }
        provideContent {
            val boards by widgets.boards.collectAsState()
            val refreshing by widgets.refreshing.collectAsState()
            GlanceTheme { Content(boards[appWidgetId], refreshing, appWidgetId) }
        }
    }
}

/** Tells the widgets apart from the rest of the system's broadcasts, and keeps their schedule going. */
class DeparturesWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = DeparturesWidget()

    /** Also after the phone starts and after an update of the app, when whatever was scheduled before may be gone. */
    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        WidgetWork.start(context)
    }

    override fun onDeleted(
        context: Context,
        appWidgetIds: IntArray,
    ) {
        super.onDeleted(context, appWidgetIds)
        context.widgets.forget(appWidgetIds)
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        WidgetWork.stop(context)
    }

    override fun onRestored(
        context: Context,
        oldWidgetIds: IntArray,
        newWidgetIds: IntArray,
    ) {
        super.onRestored(context, oldWidgetIds, newWidgetIds)
        context.widgets.moved(oldWidgetIds, newWidgetIds)
    }
}

/** Told by the home screen that it took the widget [DepartureWidgets.pin] asked it for, and under which id. */
class WidgetPinReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        val appWidgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val stop = context.widgets.pinned(intent)
        if (appWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID && stop != null) context.widgets.configure(appWidgetId, stop)
    }
}

/**
 * The refresh button of a widget. Glance makes one from the name of the class when the button is tapped, which
 * the release build cannot see: left unmarked, it would lose the constructor and the button would do nothing.
 */
@Keep
internal class RefreshAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        context.widgets.announceRefresh()
        WidgetWork.refresh(context, fetchLive = true)
    }
}

@Composable
internal fun Content(
    board: WidgetBoard?,
    refreshing: Boolean,
    appWidgetId: Int,
) {
    val context = LocalContext.current
    // The app has its own language setting, which the widget follows as the app's screens do. Looked up each time
    // the widget is drawn: a change of language draws it again, with the same context as before.
    val words = context.inAppLanguage()
    val openApp = actionStartActivity(context.widgets.openApp(appWidgetId))
    val chooseStop =
        actionStartActivity(
            Intent(context, WidgetConfigActivity::class.java)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    val frame =
        GlanceModifier
            .fillMaxSize()
            .appWidgetBackground()
            .background(GlanceTheme.colors.widgetBackground)
            .cornerRadius(CORNER)
    when (board) {
        null -> {
            Box(frame) {}
        }

        WidgetBoard.Unset -> {
            Message(title = null, text = words.getString(R.string.widget_choose_stop), modifier = frame.clickable(chooseStop))
        }

        is WidgetBoard.Unavailable -> {
            val onClick = if (board.reason.chooseAgain) chooseStop else openApp
            Message(board.title, words.getString(board.reason.text), frame.clickable(onClick))
        }

        is WidgetBoard.Expired -> {
            Message(board.title, words.resources.timetableExpired(board.since), frame.clickable(openApp))
        }

        is WidgetBoard.Departures -> {
            Departures(board, refreshing, words.resources, openApp, frame)
        }
    }
}

/** The name of the stop over whether its times are live and as of when, the refresh button beside them, and the departures below. */
@Composable
private fun Departures(
    board: WidgetBoard.Departures,
    refreshing: Boolean,
    words: Resources,
    onOpen: Action,
    modifier: GlanceModifier = GlanceModifier,
) {
    val asOf = GtfsTime.format(board.board.now.secondsOfDay)
    val status =
        when {
            refreshing -> words.getString(R.string.widget_refreshing)
            board.live -> words.getString(R.string.widget_status_live, asOf)
            else -> words.getString(R.string.widget_status_scheduled, asOf)
        }
    val statusColor = if (board.live && !refreshing) LIVE else GlanceTheme.colors.onSurfaceVariant
    Column(modifier) {
        Row(
            modifier = GlanceModifier.fillMaxWidth().padding(start = EDGE, top = 8.dp, end = 4.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(GlanceModifier.defaultWeight().clickable(onOpen)) {
                Text(
                    board.title,
                    style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 16.sp, fontWeight = FontWeight.Medium),
                    maxLines = 1,
                )
                Text(status, style = TextStyle(color = statusColor, fontSize = 12.sp), maxLines = 1)
            }
            Image(
                provider = ImageProvider(R.drawable.ic_refresh),
                contentDescription = words.getString(R.string.widget_refresh),
                modifier = GlanceModifier.size(TOUCH).padding(10.dp).clickable(actionRunCallback<RefreshAction>()),
                colorFilter = ColorFilter.tint(GlanceTheme.colors.onSurfaceVariant),
            )
        }
        if (board.board.departures.isEmpty()) {
            Box(GlanceModifier.fillMaxSize().padding(EDGE).clickable(onOpen), contentAlignment = Alignment.Center) {
                Text(
                    words.getString(R.string.no_departures),
                    style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 14.sp),
                )
            }
        } else {
            LazyColumn(GlanceModifier.fillMaxSize()) {
                items(board.board.departures) { departure -> DepartureRow(departure, words, onOpen) }
            }
        }
    }
}

/** One departure: the line, where it goes and, when live data says more than the time, what it says; then the time. */
@Composable
private fun DepartureRow(
    item: LiveDeparture,
    words: Resources,
    onClick: Action,
) {
    val departure = item.departure
    val own = departure.line.ownColors()
    val lineBackground = own?.let { ColorProvider(Color(it.background)) } ?: GlanceTheme.colors.primaryContainer
    val lineText = own?.let { ColorProvider(Color(it.content)) } ?: GlanceTheme.colors.onPrimaryContainer
    // A vehicle on time needs no words: its time in the colour of live data says it.
    val note =
        when (item.prediction) {
            Prediction.Cancelled -> words.getString(R.string.live_cancelled)
            Prediction.Skipped -> words.getString(R.string.live_skipped)
            else -> item.delayMinutes?.takeIf { it != 0 }?.let(words::delayText)
        }
    Row(
        modifier = GlanceModifier.fillMaxWidth().padding(horizontal = EDGE, vertical = 5.dp).clickable(onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier =
                GlanceModifier
                    .width(BADGE_WIDTH)
                    .background(lineBackground)
                    .cornerRadius(6.dp)
                    .padding(vertical = 2.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                departure.line.name,
                style = TextStyle(color = lineText, fontSize = 13.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center),
                maxLines = 1,
            )
        }
        Spacer(GlanceModifier.width(10.dp))
        Column(GlanceModifier.defaultWeight()) {
            Text(departure.headsign, style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 14.sp), maxLines = 1)
            if (note != null) {
                Text(note, style = TextStyle(color = if (item.runs) LIVE else GlanceTheme.colors.error, fontSize = 12.sp), maxLines = 1)
            }
        }
        Spacer(GlanceModifier.width(8.dp))
        Text(
            GtfsTime.format(item.time),
            style =
                TextStyle(
                    color =
                        when {
                            !item.runs -> GlanceTheme.colors.onSurfaceVariant
                            item.prediction is Prediction.Delay -> LIVE
                            else -> GlanceTheme.colors.onSurface
                        },
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    textDecoration = if (item.runs) null else TextDecoration.LineThrough,
                ),
            maxLines = 1,
        )
    }
}

/** A widget with nothing to list: what it is of, when known, and why it lists nothing. */
@Composable
private fun Message(
    title: String?,
    text: String,
    modifier: GlanceModifier = GlanceModifier,
) {
    Column(modifier.padding(EDGE), verticalAlignment = Alignment.CenterVertically, horizontalAlignment = Alignment.CenterHorizontally) {
        if (title != null) {
            Text(
                title,
                style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 16.sp, fontWeight = FontWeight.Medium),
                maxLines = 1,
            )
        }
        Text(text, style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 14.sp, textAlign = TextAlign.Center))
    }
}

/** The colour of live data, as in the app: red, whatever the theme, in the tone that reads on a light and on a dark background. */
private val LIVE = ColorProvider(day = LIVE_ON_LIGHT, night = LIVE_ON_DARK)

private val CORNER = 24.dp
private val EDGE = 14.dp
private val TOUCH = 44.dp
private val BADGE_WIDTH = 44.dp
