package app.dojazd.data

import android.content.Context
import androidx.core.content.edit
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * Remembers, per city, which service alerts the user has been shown, so that
 * only an alert that is new comes up on its own. Kept on the device only.
 */
class SeenAlertsRepository(
    context: Context,
) {
    private val prefs = context.getSharedPreferences("seen-alerts", Context.MODE_PRIVATE)

    /** The ids of the alerts already shown in the city with id [cityId]. */
    fun of(cityId: String): Set<String> = load(cityId).toSet()

    /** Adds [current], the alerts in effect now, to those that have been shown, and returns them all. */
    fun markSeen(
        cityId: String,
        current: Collection<String>,
    ): Set<String> {
        val kept = remembered(load(cityId), current)
        prefs.edit { putString(cityId, json.encodeToString(serializer, kept)) }
        return kept.toSet()
    }

    private fun load(cityId: String): List<String> =
        try {
            prefs.getString(cityId, null)?.let { json.decodeFromString(serializer, it) }.orEmpty()
        } catch (e: SerializationException) {
            emptyList()
        } catch (e: IllegalArgumentException) {
            emptyList()
        }

    internal companion object {
        /** How many alerts are remembered per city: far more than a city has in effect at once. */
        const val MAX_REMEMBERED = 500

        private val json = Json
        private val serializer = ListSerializer(String.serializer())

        /**
         * What is remembered once [current] has been shown after [seen], oldest
         * first. An alert that is gone from the feed stays: one in effect only at
         * certain hours, or missing from one answer of the operator's server,
         * must not come up as new each time it is back. Past [MAX_REMEMBERED] the
         * ones shown longest ago are forgotten, and those in effect now last of all.
         */
        fun remembered(
            seen: List<String>,
            current: Collection<String>,
        ): List<String> {
            val now = current.toSet()
            return (seen.filter { it !in now } + now).takeLast(MAX_REMEMBERED)
        }
    }
}
