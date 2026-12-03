package app.dojazd.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import app.dojazd.AppContainer
import app.dojazd.DojazdApplication
import app.dojazd.R
import app.dojazd.data.StopRef
import app.dojazd.data.stopRef
import app.dojazd.inAppLanguage
import app.dojazd.model.SearchText
import app.dojazd.provider.CityConfig
import app.dojazd.ui.KeyboardPrivacy
import app.dojazd.ui.LoadingBox
import app.dojazd.ui.MessageBox
import app.dojazd.ui.SearchField
import app.dojazd.ui.StopGroup
import app.dojazd.ui.StopIcon
import app.dojazd.ui.matching
import app.dojazd.ui.rememberStopGroups
import app.dojazd.ui.theme.DojazdTheme
import app.dojazd.ui.theme.Spacing
import kotlinx.coroutines.launch

/**
 * Where the stop of a widget is chosen: opened by the home screen when a widget
 * is put there by hand or its stop is to be changed, and by a widget that has
 * no stop or has lost it.
 */
class WidgetConfigActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(newBase.inAppLanguage())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val appWidgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val answer = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
        // Leaving without a choice tells the home screen not to keep the widget it was about to add.
        setResult(RESULT_CANCELED, answer)
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }
        val container = (application as DojazdApplication).container
        setContent {
            val theme by container.settings.theme.collectAsState()
            val privacy by container.settings.privacy.collectAsState()
            DojazdTheme(theme) {
                KeyboardPrivacy(learning = privacy.keyboardLearning) {
                    ChooseStop(
                        container = container,
                        onChoose = { stop ->
                            container.widgets.configure(appWidgetId, stop)
                            setResult(RESULT_OK, answer)
                            finish()
                        },
                        onClose = ::finish,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChooseStop(
    container: AppContainer,
    onChoose: (StopRef) -> Unit,
    onClose: () -> Unit,
) {
    val cityId by container.settings.cityId.collectAsState()
    val city = cityId?.let(container.registry::byId)
    // Null until it is known whether the city's timetable is on the phone.
    val ready by produceState<Boolean?>(initialValue = null, city?.id) { value = city != null && container.timetables.ensureOpen(city) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.widget_choose_stop_title)) },
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(painterResource(R.drawable.ic_close), contentDescription = stringResource(R.string.close))
                    }
                },
            )
        },
    ) { padding ->
        when {
            ready == null -> LoadingBox(Modifier.padding(padding))
            city == null || ready == false -> MessageBox(stringResource(R.string.widget_no_timetable), Modifier.padding(padding))
            else -> StopList(container, city, onChoose, Modifier.padding(padding))
        }
    }
}

/** Every stop of the city by name, narrowed down by what is typed. */
@Composable
private fun StopList(
    container: AppContainer,
    city: CityConfig,
    onChoose: (StopRef) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val stops by rememberStopGroups(container.timetables)
    var query by rememberSaveable { mutableStateOf("") }
    val shown =
        remember(stops, query) {
            val key = SearchText.fold(query.trim())
            if (key.isEmpty()) stops else stops?.matching(key)
        }

    fun choose(group: StopGroup) {
        scope.launch { container.timetables.stopRef(city, group.name, group.stopIds)?.let(onChoose) }
    }

    Column(modifier.fillMaxSize()) {
        SearchField(
            query = query,
            onQueryChange = { query = it },
            placeholder = stringResource(R.string.search_stops),
            modifier = Modifier.padding(horizontal = Spacing.large, vertical = Spacing.small),
        )
        val list = shown
        if (list == null) {
            LoadingBox()
        } else {
            LazyColumn(Modifier.fillMaxSize()) {
                items(list, key = { it.name }) { group ->
                    ListItem(
                        modifier = Modifier.clickable { choose(group) },
                        leadingContent = { StopIcon(group.types) },
                    ) {
                        Text(group.name)
                    }
                }
            }
        }
    }
}
