package app.noctra.extensions

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.core.os.bundleOf
import androidx.preference.DialogPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceGroup
import app.noctra.NoctraApplication
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.Source

/**
 * An extension's own settings, such as which mirror or image quality to use. They are
 * Android preference screens the extension builds, so this is an AppCompat activity
 * rather than a Compose screen. With several sources that have settings, it lists them
 * first.
 */
class ExtensionSettingsActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val container = FrameLayout(this).apply { id = CONTAINER_ID }
        setContentView(container)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        title = intent.getStringExtra(EXTRA_NAME) ?: "Extension settings"
        if (savedInstanceState == null) {
            val packageName = intent.getStringExtra(EXTRA_PACKAGE).orEmpty()
            val sources = configurable(this, packageName)
            val fragment = when (sources.size) {
                1 -> SourceSettingsFragment.of(packageName, sources.first())
                else -> SourceListFragment().apply { arguments = bundleOf(EXTRA_PACKAGE to packageName) }
            }
            supportFragmentManager.beginTransaction().replace(CONTAINER_ID, fragment).commit()
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        if (!supportFragmentManager.popBackStackImmediate()) finish()
        return true
    }

    /** The sources of an extension that have settings. */
    class SourceListFragment : PreferenceFragmentCompat() {
        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            val context = requireContext()
            val packageName = requireArguments().getString(EXTRA_PACKAGE).orEmpty()
            val screen = preferenceManager.createPreferenceScreen(context)
            val sources = configurable(context, packageName)
            if (sources.isEmpty()) {
                screen.addPreference(
                    Preference(context).apply {
                        title = "No settings"
                        summary = "This extension has nothing to set, or it isn't installed."
                        isIconSpaceReserved = false
                    },
                )
            }
            sources.forEach { source ->
                screen.addPreference(
                    Preference(context).apply {
                        title = source.name
                        summary = (source as? CatalogueSource)?.lang?.uppercase()
                        isIconSpaceReserved = false
                        setOnPreferenceClickListener {
                            parentFragmentManager.beginTransaction()
                                .replace(CONTAINER_ID, SourceSettingsFragment.of(packageName, source))
                                .addToBackStack(null)
                                .commit()
                            true
                        }
                    },
                )
            }
            preferenceScreen = screen
        }
    }

    /** One source's settings, kept where the source reads them: preferences named `source_<id>`. */
    class SourceSettingsFragment : PreferenceFragmentCompat() {
        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            val args = requireArguments()
            val source = runner(requireContext())?.sourceFor(args.getString(EXTRA_PACKAGE).orEmpty(), args.getLong(EXTRA_SOURCE))
            preferenceManager.sharedPreferencesName = "source_${args.getLong(EXTRA_SOURCE)}"
            val screen = preferenceManager.createPreferenceScreen(requireContext())
            preferenceScreen = screen
            (source as? ConfigurableSource)?.setupPreferenceScreen(screen)
            tidy(screen)
        }

        private fun tidy(group: PreferenceGroup) {
            for (i in 0 until group.preferenceCount) {
                val pref = group.getPreference(i)
                pref.isIconSpaceReserved = false
                pref.isSingleLineTitle = false
                if (pref is DialogPreference && pref.dialogTitle.isNullOrEmpty()) pref.dialogTitle = pref.title
                if (pref is PreferenceGroup) tidy(pref)
            }
        }

        companion object {
            fun of(packageName: String, source: Source) = SourceSettingsFragment().apply {
                arguments = bundleOf(EXTRA_PACKAGE to packageName, EXTRA_SOURCE to source.id)
            }
        }
    }

    companion object {
        private const val CONTAINER_ID = 0x0e57
        private const val EXTRA_PACKAGE = "package"
        private const val EXTRA_NAME = "name"
        private const val EXTRA_SOURCE = "source"

        fun intent(context: Context, packageName: String, name: String): Intent =
            Intent(context, ExtensionSettingsActivity::class.java)
                .putExtra(EXTRA_PACKAGE, packageName)
                .putExtra(EXTRA_NAME, name)

        private fun runner(context: Context): ExtensionRunner? =
            (context.applicationContext as? NoctraApplication)?.container?.extensions

        private fun configurable(context: Context, packageName: String): List<Source> =
            runner(context)?.sources(packageName).orEmpty().filter { it is ConfigurableSource }
    }
}
