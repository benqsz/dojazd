package app.dojazd.widget

import android.content.Context
import androidx.core.content.edit
import app.dojazd.data.StopRef

/** Which stop each widget on the home screen shows, kept in SharedPreferences under the id the home screen gave the widget. */
internal class WidgetStore(
    context: Context,
) {
    private val prefs = context.getSharedPreferences("widgets", Context.MODE_PRIVATE)

    /** The stop of the widget [appWidgetId]; null when none was chosen for it yet, and the widget asks for one. */
    fun stop(appWidgetId: Int): StopRef? = prefs.getString(key(appWidgetId), null)?.let(StopRef::fromJson)

    fun set(
        appWidgetId: Int,
        stop: StopRef,
    ) = prefs.edit { putString(key(appWidgetId), stop.toJson()) }

    fun remove(appWidgetIds: IntArray) = prefs.edit { appWidgetIds.forEach { remove(key(it)) } }

    /** After the home screen was restored from another phone, its widgets have new ids: [old] at each place is now [new] there. */
    fun move(
        old: IntArray,
        new: IntArray,
    ) {
        val stops = old.map { prefs.getString(key(it), null) }
        prefs.edit {
            old.forEach { remove(key(it)) }
            new.zip(stops).forEach { (id, stop) -> if (stop != null) putString(key(id), stop) }
        }
    }

    private fun key(appWidgetId: Int) = "stop_$appWidgetId"
}
