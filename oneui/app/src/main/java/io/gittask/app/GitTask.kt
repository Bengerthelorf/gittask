package io.gittask.app

import android.annotation.SuppressLint
import android.app.Application
import android.content.Context
import android.os.Build
import android.util.TypedValue
import androidx.appcompat.app.AppCompatDelegate
import io.gittask.app.data.Catalog
import io.gittask.app.sync.SyncManager

class GitTask : Application() {
    val catalog by lazy { Catalog(this) }
    internal val cloud by lazy { SyncManager(this, catalog) }

    override fun onCreate() {
        super.onCreate()
        AppCompatDelegate.setDefaultNightMode(preferences.getInt("night", AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM))
    }
}

val Context.preferences get() = getSharedPreferences("appearance", Context.MODE_PRIVATE)
val Context.catalog get() = (applicationContext as GitTask).catalog
internal val Context.cloud get() = (applicationContext as GitTask).cloud

/** Samsung's resource overlay takes priority over a saved per-app tint.
 * Check the actual SESL resources, since a Samsung device can also opt out.
 * Adapted from PikPak-Droid's settings/Appearance.kt. */
@SuppressLint("PrivateResource")
internal fun Context.oneUiColorsEnabled(): Boolean {
    if (Build.VERSION.SDK_INT < 31 || !Build.MANUFACTURER.equals("samsung", true)) return false
    val track = TypedValue()
    resources.getValue(androidx.appcompat.R.color.sesl_switch_track_on_color_light, track, true)
    return track.type in TypedValue.TYPE_FIRST_COLOR_INT..TypedValue.TYPE_LAST_COLOR_INT ||
        getColor(androidx.appcompat.R.color.sesl_primary_dark_color_light) !=
        getColor(androidx.appcompat.R.color.sesl_blue_dark_color_light)
}

internal val Context.paletteName get() = if (oneUiColorsEnabled()) "system"
    else preferences.getString("accent", "blue") ?: "blue"

internal fun Context.applyAppTheme() {
    setTheme(when (paletteName) {
        "system" -> R.style.AppTheme_System
        "violet" -> R.style.AppTheme_Violet
        "teal" -> R.style.AppTheme_Teal
        "rose" -> R.style.AppTheme_Rose
        else -> R.style.AppTheme
    })
}
