package eu.kanade.tachiyomi

import app.noctra.BuildConfig

/** The app's version, for extensions. */
@Suppress("Unused")
object AppInfo {
    fun getVersionCode(): Int = BuildConfig.VERSION_CODE

    fun getVersionName(): String = BuildConfig.VERSION_NAME
}
