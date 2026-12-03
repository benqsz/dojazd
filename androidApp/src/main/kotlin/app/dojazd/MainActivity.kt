package app.dojazd

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.dojazd.data.StopRef
import app.dojazd.ui.DojazdRoot

class MainActivity : ComponentActivity() {
    /** The stop of the widget the app was opened from, until its departures are on screen. */
    private var widgetStop by mutableStateOf<StopRef?>(null)

    /** Applies the language chosen in the app's settings; without a choice the system language is used. */
    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(newBase.inAppLanguage())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as DojazdApplication).container
        // An activity brought back by the system is where the user left it, not where the widget once led.
        if (savedInstanceState == null) widgetStop = container.widgets.stopOpenedBy(intent)
        setContent { DojazdRoot(container, widgetStop, onStopOpen = { widgetStop = null }) }
    }

    /** A widget tapped while the app is open leads to its stop from wherever the app is. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        (application as DojazdApplication)
            .container.widgets
            .stopOpenedBy(intent)
            ?.let { widgetStop = it }
    }
}
