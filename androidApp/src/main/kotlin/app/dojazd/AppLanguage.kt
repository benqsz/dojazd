package app.dojazd

import android.content.Context
import android.content.res.Configuration
import java.util.Locale

/**
 * This context with its texts in the language chosen in the app's settings,
 * or in the system's when none is chosen. Everything that shows text starts
 * from it: the activities, and the widget, which is drawn without one.
 */
internal fun Context.inAppLanguage(): Context {
    val tag =
        (applicationContext as DojazdApplication)
            .container.settings.language.value
    val locale = tag?.let(Locale::forLanguageTag) ?: resources.configuration.locales[0]
    // Dates and numbers are formatted with the default locale, so it has to follow the choice too.
    Locale.setDefault(locale)
    // Only the language is set here; everything else follows the system as it changes.
    return createConfigurationContext(Configuration().apply { setLocale(locale) })
}
