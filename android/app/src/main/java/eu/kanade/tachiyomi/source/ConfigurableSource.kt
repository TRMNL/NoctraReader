package eu.kanade.tachiyomi.source

import androidx.preference.PreferenceScreen

/** A source with settings, shown on its settings screen. */
@Suppress("Unused")
interface ConfigurableSource {
    fun setupPreferenceScreen(screen: PreferenceScreen)
}
